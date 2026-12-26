#!/usr/bin/env python3
"""Builds the FreeNavUa offline data pack from an OpenStreetMap PBF extract.

Outputs:
  roads.fnuag   - road graph for the offline router (nodes, edges, spatial grid,
                  truck limits by weight and height)
  places.fnuai  - settlements and named streets for the offline address search
  hazards.fnuao - traffic lights and speed cameras for map markers and voice warnings

Usage: python build_offline_data.py ukraine.osm.pbf out_dir [--hazards-only]
"""
import array
import math
import os
import re
import struct
import sys

import osmium

# class index -> (display name, default speed km/h, is urban)
CLASSES = {
    "motorway": 0, "motorway_link": 0,
    "trunk": 1, "trunk_link": 1,
    "primary": 2, "primary_link": 2,
    "secondary": 3, "secondary_link": 3,
    "tertiary": 4, "tertiary_link": 4,
    "unclassified": 5, "road": 5,
    "residential": 6, "living_street": 6,
}
DEFAULT_SPEED = {0: 110, 1: 90, 2: 80, 3: 70, 4: 60, 5: 50, 6: 50}
LINK_SPEED = {0: 70, 1: 60, 2: 55, 3: 50, 4: 45, 5: 40, 6: 30}
DIRT_SURFACES = {
    "unpaved", "gravel", "dirt", "ground", "sand", "grass", "earth", "mud", "compacted", "fine_gravel",
}
PLACE_RANK = {"city": 0, "town": 1, "village": 2, "hamlet": 3}
ACCESS_BAD = {"no", "private", "agricultural", "forestry", "delivery"}
SPEED_RE = re.compile(r"^\s*(\d+)")
CELL_DEG = 0.02

FLAG_DIRT = 1 << 3

HAZARD_LIGHT = 0
HAZARD_CAMERA = 1

# POI categories, the app uses the same order for Ukrainian labels.
POI_SHOP = 0
POI_PHARMACY = 1
POI_FUEL = 2
POI_MEDICAL = 3
POI_FOOD = 4
POI_BANK = 5
POI_POST = 6
POI_PARKING = 7
POI_HOTEL = 8
POI_TRANSPORT = 9
POI_CAR_SERVICE = 10
POI_EDUCATION = 11
POI_SPORT = 12
POI_CULTURE = 13
POI_MARKET = 14

POI_AMENITY = {
    "pharmacy": POI_PHARMACY,
    "fuel": POI_FUEL,
    "hospital": POI_MEDICAL, "clinic": POI_MEDICAL, "doctors": POI_MEDICAL, "dentist": POI_MEDICAL,
    "cafe": POI_FOOD, "restaurant": POI_FOOD, "fast_food": POI_FOOD, "bar": POI_FOOD, "pub": POI_FOOD,
    "ice_cream": POI_FOOD,
    "bank": POI_BANK, "atm": POI_BANK, "bureau_de_change": POI_BANK,
    "post_office": POI_POST,
    "parking": POI_PARKING,
    "bus_station": POI_TRANSPORT,
    "car_wash": POI_CAR_SERVICE,
    "school": POI_EDUCATION, "university": POI_EDUCATION, "college": POI_EDUCATION, "kindergarten": POI_EDUCATION,
    "theatre": POI_CULTURE, "cinema": POI_CULTURE, "library": POI_CULTURE,
    "marketplace": POI_MARKET,
}
POI_TOURISM = {
    "hotel": POI_HOTEL, "motel": POI_HOTEL, "guest_house": POI_HOTEL, "hostel": POI_HOTEL,
    "apartment": POI_HOTEL, "camp_site": POI_HOTEL,
    "museum": POI_CULTURE, "gallery": POI_CULTURE,
}
POI_LEISURE = {
    "fitness_centre": POI_SPORT, "sports_centre": POI_SPORT, "swimming_pool": POI_SPORT, "stadium": POI_SPORT,
}
POI_SHOP_CAR = {"car_repair", "car_parts", "tyres", "motorcycle_repair"}


def speed_kmh(tags, highway, cls):
    raw = tags.get("maxspeed")
    if raw and raw.strip().lower() not in ("none", "signals", "walk"):
        m = SPEED_RE.match(raw)
        if m:
            v = int(m.group(1))
            if 5 <= v <= 150:
                return min(v, 130)
    if tags.get("maxspeed:forward"):
        m = SPEED_RE.match(tags.get("maxspeed:forward"))
        if m and 5 <= int(m.group(1)) <= 150:
            return min(int(m.group(1)), 130)
    if highway.endswith("_link"):
        return LINK_SPEED[cls]
    return DEFAULT_SPEED[cls]


def is_dirt(tags):
    surface = tags.get("surface", "").lower()
    if surface in DIRT_SURFACES:
        return True
    return tags.get("tracktype", "") in ("grade2", "grade3", "grade4", "grade5")


def parse_measure(raw):
    """Parses a short OSM measure like '3.5', '3,5 m', '20 t', '3000 kg'. Returns (value, unit) or None."""
    if not raw:
        return None
    s = raw.strip().lower().replace(",", ".")
    m = re.match(r"^(\d+(?:\.\d+)?)", s)
    if not m:
        return None
    try:
        v = float(m.group(1))
    except ValueError:
        return None
    if v <= 0:
        return None
    return v, s[m.end():].strip()


def parse_weight_tonnes(raw):
    parsed = parse_measure(raw)
    if parsed is None:
        return None
    v, unit = parsed
    if unit.startswith("kg"):
        v /= 1000.0
    elif unit.startswith("lb"):
        v = v * 0.45359237 / 1000.0
    return v


def parse_height_m(raw):
    parsed = parse_measure(raw)
    if parsed is None:
        return None
    v, unit = parsed
    if unit.startswith("ft") or unit.startswith("'"):
        v *= 0.3048
    elif unit.startswith("cm"):
        v /= 100.0
    return v


def truck_limits(tags):
    """(weight_limit_t, height_limit_dm) for a way; 0 means no limit in OSM."""
    w = parse_weight_tonnes(tags.get("maxweight:hgv"))
    if w is None:
        w = parse_weight_tonnes(tags.get("maxweight"))
    h = parse_height_m(tags.get("maxheight"))
    if h is None:
        h = parse_height_m(tags.get("maxheight:physical"))
    wl = 0 if w is None else max(1, min(255, int(math.ceil(w - 1e-6))))
    hl = 0 if h is None else max(1, min(255, int(round(h * 10))))
    return wl, hl


class WayPass(osmium.SimpleHandler):
    """Collects road edges, named streets and the set of needed nodes."""

    def __init__(self):
        super().__init__()
        self.needed = set()
        self.eu = array.array("Q")
        self.ev = array.array("Q")
        self.emeta = array.array("I")  # speed << 8 | flags
        self.ew = array.array("B")  # maxweight limit in tonnes, 0 = none
        self.eh = array.array("B")  # maxheight limit in decimetres, 0 = none
        self.street_names = []
        self.street_refs = array.array("Q")
        self.ways = 0

    def way(self, w):
        tags = w.tags
        highway = tags.get("highway")
        if highway is None or tags.get("area") == "yes":
            return
        for key in ("access", "vehicle", "motor_vehicle", "motorcar"):
            if tags.get(key, "yes").lower() in ACCESS_BAD:
                return
        if highway == "living_street":
            cls = 6
        else:
            cls = CLASSES.get(highway)
            if cls is None:
                return
        nodes = [n.ref for n in w.nodes]
        if len(nodes) < 2:
            return
        speed = speed_kmh(tags, highway, cls)
        flags = cls | (FLAG_DIRT if is_dirt(tags) else 0)
        meta = (speed << 8) | flags
        wlim, hlim = truck_limits(tags)
        oneway = tags.get("oneway", "").lower()
        forward = reverse = True
        if oneway in ("yes", "true", "1"):
            reverse = False
        elif oneway in ("-1", "reverse"):
            forward = False
        elif oneway in ("no", "false", "0"):
            pass
        elif highway in ("motorway", "motorway_link") or tags.get("junction") == "roundabout":
            reverse = False
        if forward:
            for a, b in zip(nodes, nodes[1:]):
                self.eu.append(a)
                self.ev.append(b)
                self.emeta.append(meta)
                self.ew.append(wlim)
                self.eh.append(hlim)
        if reverse:
            for a, b in zip(nodes[1:], nodes[:-1]):
                self.eu.append(a)
                self.ev.append(b)
                self.emeta.append(meta)
                self.ew.append(wlim)
                self.eh.append(hlim)
        self.needed.update(nodes)
        self.ways += 1

        name = (tags.get("name:uk") or tags.get("name") or "").strip()
        if len(name) >= 2:
            mid = nodes[len(nodes) // 2]
            self.street_names.append(name)
            self.street_refs.append(mid)
            self.needed.add(mid)


class PlacePass(osmium.SimpleHandler):
    def __init__(self):
        super().__init__()
        self.places = []  # (name, osm_id, rank)

    def node(self, n):
        place = n.tags.get("place")
        rank = PLACE_RANK.get(place)
        if rank is None:
            return
        name = (n.tags.get("name:uk") or n.tags.get("name") or "").strip()
        if len(name) >= 2:
            self.places.append((name, n.id, rank))


class HazardPass(osmium.SimpleHandler):
    """Collects traffic lights and speed cameras."""

    def __init__(self):
        super().__init__()
        self.items = []  # (lat_e7, lon_e7, kind, speed_kmh)

    def node(self, n):
        tags = n.tags
        hw = tags.get("highway")
        if hw == "traffic_signals":
            kind = HAZARD_LIGHT
        elif hw == "speed_camera" or tags.get("enforcement") == "speed_camera":
            kind = HAZARD_CAMERA
        else:
            return
        loc = n.location
        if not loc.valid():
            return
        speed = 0
        raw = tags.get("maxspeed")
        if raw:
            m = SPEED_RE.match(raw)
            if m:
                v = int(m.group(1))
                if 5 <= v <= 150:
                    speed = v
        self.items.append((int(round(loc.lat * 1e7)), int(round(loc.lon * 1e7)), kind, speed))


def poi_category(tags):
    """Category index for a place (shop, pharmacy, fuel station ...) or None."""
    # Amenity first: a pharmacy often has both amenity=pharmacy and a shop tag.
    amenity = tags.get("amenity")
    if amenity in POI_AMENITY:
        return POI_AMENITY[amenity]
    shop = tags.get("shop")
    if shop:
        if shop in ("chemist", "pharmacy"):
            return POI_PHARMACY
        if shop in POI_SHOP_CAR:
            return POI_CAR_SERVICE
        return POI_SHOP
    tourism = tags.get("tourism")
    if tourism in POI_TOURISM:
        return POI_TOURISM[tourism]
    leisure = tags.get("leisure")
    if leisure in POI_LEISURE:
        return POI_LEISURE[leisure]
    if tags.get("railway") == "station" or tags.get("aeroway") == "aerodrome":
        return POI_TRANSPORT
    return None


class PoiPass(osmium.SimpleHandler):
    """Collects named places of interest: shops, pharmacies, fuel stations, cafes and so on."""

    def __init__(self):
        super().__init__()
        self.items = []  # (name, lat, lon, category)

    def node(self, n):
        tags = n.tags
        cat = poi_category(tags)
        if cat is None:
            return
        name = (tags.get("name:uk") or tags.get("name") or "").strip()
        if len(name) < 2 or len(name) > 80:
            return
        loc = n.location
        if not loc.valid():
            return
        self.items.append((name, loc.lat, loc.lon, cat))


class NodePass(osmium.SimpleHandler):
    """Reads coordinates of needed nodes, places and street reference nodes."""

    def __init__(self, needed, place_ids, street_ids):
        super().__init__()
        self.needed = needed
        self.place_ids = place_ids
        self.street_ids = street_ids
        self.node_index = {}
        self.lat = array.array("i")
        self.lon = array.array("i")
        self.place_coords = {}
        self.street_coords = {}

    def node(self, n):
        nid = n.id
        is_needed = nid in self.needed
        is_place = nid in self.place_ids
        is_street = nid in self.street_ids
        if not (is_needed or is_place or is_street):
            return
        loc = n.location
        if not loc.valid():
            return
        lat_e7 = int(round(loc.lat * 1e7))
        lon_e7 = int(round(loc.lon * 1e7))
        if is_needed:
            self.node_index[nid] = len(self.lat)
            self.lat.append(lat_e7)
            self.lon.append(lon_e7)
        if is_place:
            self.place_coords[nid] = (lat_e7, lon_e7)
        if is_street:
            self.street_coords[nid] = (lat_e7, lon_e7)


def haversine_m(lat1, lon1, lat2, lon2):
    r = 6371000.0
    p1 = math.radians(lat1)
    p2 = math.radians(lat2)
    dp = p2 - p1
    dl = math.radians(lon2 - lon1)
    a = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * r * math.asin(math.sqrt(a))


def write_graph(path, p2, eu, ev, emeta, ew, eh):
    node_count = len(p2.lat)
    idx = p2.node_index
    edge_count = len(eu)
    lats = p2.lat
    lons = p2.lon
    print(f"nodes={node_count} raw_edges={edge_count}")

    # Counting sort edges by source node.
    counts = array.array("I", [0]) * (node_count + 1)
    froms = array.array("I")
    tos = array.array("I")
    dists = array.array("I")
    metas = array.array("I")
    ws = array.array("B")
    hs = array.array("B")
    for k in range(edge_count):
        u = idx.get(eu[k])
        v = idx.get(ev[k])
        if u is None or v is None or u == v:
            continue
        d = haversine_m(lats[u] * 1e-7, lons[u] * 1e-7, lats[v] * 1e-7, lons[v] * 1e-7)
        if d > 20000:
            continue
        froms.append(u)
        tos.append(v)
        dists.append(max(1, int(round(d))))
        metas.append(emeta[k])
        ws.append(ew[k])
        hs.append(eh[k])
        counts[u + 1] += 1
    del eu, ev, emeta, ew, eh
    for i in range(node_count):
        counts[i + 1] += counts[i]
    m = len(tos)
    offsets = array.array("I", counts)
    pos = array.array("I", counts[:-1])
    adj_to = array.array("I", [0]) * m
    adj_dist = array.array("I", [0]) * m
    adj_meta = array.array("I", [0]) * m
    adj_w = array.array("B", [0]) * m
    adj_h = array.array("B", [0]) * m
    for e in range(m):
        u = froms[e]
        p = pos[u]
        pos[u] = p + 1
        adj_to[p] = tos[e]
        adj_dist[p] = dists[e]
        adj_meta[p] = metas[e]
        adj_w[p] = ws[e]
        adj_h[p] = hs[e]
    weight_limited = sum(1 for x in adj_w if x)
    height_limited = sum(1 for x in adj_h if x)
    print(f"truck limits: edges_with_weight_limit={weight_limited} edges_with_height_limit={height_limited}")
    del froms, tos, dists, metas, ws, hs, pos, counts

    # Spatial grid over nodes.
    min_lat = min(lats) * 1e-7
    max_lat = max(lats) * 1e-7
    min_lon = min(lons) * 1e-7
    max_lon = max(lons) * 1e-7
    gx = int((max_lon - min_lon) / CELL_DEG) + 1
    gy = int((max_lat - min_lat) / CELL_DEG) + 1
    cells = gx * gy
    print(f"grid={gx}x{gy}={cells}")
    cell_ids = array.array("I", [0]) * node_count
    cell_counts = array.array("I", [0]) * (cells + 1)
    for i in range(node_count):
        cx = min(gx - 1, int((lons[i] * 1e-7 - min_lon) / CELL_DEG))
        cy = min(gy - 1, int((lats[i] * 1e-7 - min_lat) / CELL_DEG))
        c = cy * gx + cx
        cell_ids[i] = c
        cell_counts[c + 1] += 1
    for c in range(cells):
        cell_counts[c + 1] += cell_counts[c]
    cell_pos = array.array("I", cell_counts[:-1])
    grid_nodes = array.array("I", [0]) * node_count
    for i in range(node_count):
        c = cell_ids[i]
        p = cell_pos[c]
        cell_pos[c] = p + 1
        grid_nodes[p] = i
    del cell_ids, cell_pos

    with open(path, "wb") as f:
        f.write(b"FNUAG02\0")
        f.write(struct.pack("<II", node_count, m))
        f.write(struct.pack("<dddd", min_lat, min_lon, max_lat, max_lon))
        f.write(struct.pack("<fII", CELL_DEG, gx, gy))
        f.write(lats.tobytes())
        f.write(lons.tobytes())
        f.write(offsets.tobytes())
        f.write(adj_to.tobytes())
        f.write(adj_dist.tobytes())
        f.write((array.array("H", [m & 0xFFFF for m in adj_meta])).tobytes())
        f.write(adj_w.tobytes())
        f.write(adj_h.tobytes())
        f.write(cell_counts.tobytes())
        f.write(grid_nodes.tobytes())
    print(f"graph written: {path} nodes={node_count} edges={m} size={os.path.getsize(path)}")


def write_search_index(path, places, streets):
    with open(path, "wb") as f:
        f.write(b"FNUAI01\0")
        f.write(struct.pack("<I", len(places)))
        for name, lat, lon, rank in places:
            nb = name.encode("utf-8")
            f.write(struct.pack("<ffBH", lat, lon, rank, len(nb)))
            f.write(nb)
        f.write(struct.pack("<I", len(streets)))
        for name, lat, lon in streets:
            nb = name.encode("utf-8")
            f.write(struct.pack("<ffH", lat, lon, len(nb)))
            f.write(nb)
    print(f"search index written: {path} places={len(places)} streets={len(streets)} size={os.path.getsize(path)}")


def write_hazards(path, items):
    with open(path, "wb") as f:
        f.write(b"FNUAO01\0")
        f.write(struct.pack("<I", len(items)))
        for lat, lon, kind, speed in items:
            f.write(struct.pack("<iiBBH", lat, lon, kind, speed, 0))
    lights = sum(1 for i in items if i[2] == HAZARD_LIGHT)
    cameras = len(items) - lights
    print(f"hazards written: {path} traffic_lights={lights} cameras={cameras} size={os.path.getsize(path)}")


def write_pois(path, items):
    with open(path, "wb") as f:
        f.write(b"FNUAP01\0")
        f.write(struct.pack("<I", len(items)))
        for name, lat, lon, cat in items:
            nb = name.encode("utf-8")
            f.write(struct.pack("<ffBH", lat, lon, cat, len(nb)))
            f.write(nb)
    print(f"pois written: {path} count={len(items)} size={os.path.getsize(path)}")


def build_pois(pbf, out_dir):
    pp = PoiPass()
    pp.apply_file(pbf)
    # The same name and category in a ~500 m cell is one place.
    seen = set()
    items = []
    for name, lat, lon, cat in pp.items:
        key = (name.lower(), cat, int(lat * 200), int(lon * 200))
        if key in seen:
            continue
        seen.add(key)
        items.append((name, lat, lon, cat))
    items.sort(key=lambda x: (x[3], x[0].lower()))
    write_pois(os.path.join(out_dir, "pois.fnuap"), items)


def build_hazards(pbf, out_dir):
    hp = HazardPass()
    hp.apply_file(pbf)
    write_hazards(os.path.join(out_dir, "hazards.fnuao"), hp.items)


def main():
    pbf = sys.argv[1]
    out_dir = sys.argv[2]
    os.makedirs(out_dir, exist_ok=True)

    if len(sys.argv) > 3 and sys.argv[3] == "--hazards-only":
        build_hazards(pbf, out_dir)
        return
    if len(sys.argv) > 3 and sys.argv[3] == "--pois-only":
        build_pois(pbf, out_dir)
        return

    build_hazards(pbf, out_dir)
    build_pois(pbf, out_dir)

    wp = WayPass()
    wp.apply_file(pbf)
    pp = PlacePass()
    pp.apply_file(pbf)
    print(f"ways={wp.ways} needed_nodes={len(wp.needed)} edges={len(wp.eu)} streets_raw={len(wp.street_refs)} places={len(pp.places)}")

    place_ids = {pid for _, pid, _ in pp.places}
    street_ids = set(wp.street_refs)
    np = NodePass(wp.needed, place_ids, street_ids)
    np.apply_file(pbf, locations=True)
    print(f"coords: road_nodes={len(np.lat)} places={len(np.place_coords)} streets={len(np.street_coords)}")

    write_graph(os.path.join(out_dir, "roads.fnuag"), np, wp.eu, wp.ev, wp.emeta, wp.ew, wp.eh)

    places = []
    for name, pid, rank in pp.places:
        c = np.place_coords.get(pid)
        if c:
            places.append((name, c[0] * 1e-7, c[1] * 1e-7, rank))
    places.sort(key=lambda x: (x[3], x[0]))

    # Deduplicate streets by name and ~2 km cell.
    seen = set()
    streets = []
    for i, ref in enumerate(wp.street_refs):
        c = np.street_coords.get(ref)
        if c is None:
            continue
        name = wp.street_names[i]
        lat = c[0] * 1e-7
        lon = c[1] * 1e-7
        key = (name.lower(), int(lat * 50), int(lon * 50))
        if key in seen:
            continue
        seen.add(key)
        streets.append((name, lat, lon))
    streets.sort(key=lambda x: x[0].lower())
    write_search_index(os.path.join(out_dir, "places.fnuai"), places, streets)


if __name__ == "__main__":
    main()
