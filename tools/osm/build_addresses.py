#!/usr/bin/env python3
"""Builds addresses.fnuah: exact house addresses of all Ukraine from OpenStreetMap.

Every address has a house number, a street name, a settlement and exact coordinates.
The settlement is taken from the addr:city/town/village/hamlet tag, or found as the
nearest place when the tag is missing (most Ukrainian buildings lack addr:city).

File layout (little endian):
  magic "FNUAH01\\0"
  u32 streetCount, then for each street: u16 len, UTF-8 display name   (sorted by norm name)
  u32 settlementCount, then for each settlement: f32 lat, f32 lon, u16 len, UTF-8 name (sorted by norm)
  u32 groupCount, then for each group: u32 streetId, u32 settlementId, u32 recordStart, u32 recordCount
        (sorted by streetId, then recordCount desc)
  u32 recordCount
  records: 20 bytes each: f32 lat, f32 lon, 12 bytes UTF-8 house number padded with zero bytes

Usage: python build_addresses.py ukraine.osm.pbf out_dir
"""
import math
import os
import re
import struct
import sys
import time

import osmium

HOUSE_FIELD = 12
RECORD_BYTES = 20
CELL = 0.05
NEAREST_MAX_M = 20000.0
APOSTROPHES = "'\u2019\u02bc`"


def norm_name(s):
    s = s.lower().replace("\u0451", "\u0435")
    for ch in APOSTROPHES:
        s = s.replace(ch, " ")
    s = re.sub(r"[^\w]+", " ", s, flags=re.UNICODE)
    return re.sub(r"\s+", " ", s).strip()


def haversine(lat1, lon1, lat2, lon2):
    r = 6371000.0
    p1 = math.radians(lat1)
    p2 = math.radians(lat2)
    dp = p2 - p1
    dl = math.radians(lon2 - lon1)
    a = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * r * math.asin(math.sqrt(a))


class PlacePass(osmium.SimpleHandler):
    """Settlement points: cities, towns, villages and hamlets."""

    RANKS = ("city", "town", "village", "hamlet")

    def __init__(self):
        super().__init__()
        self.places = []  # (name, lat, lon)

    def node(self, n):
        tags = n.tags
        if tags.get("place") not in self.RANKS:
            return
        name = (tags.get("name:uk") or tags.get("name") or "").strip()
        if len(name) < 2:
            return
        loc = n.location
        if not loc.valid():
            return
        self.places.append((name, loc.lat, loc.lon))


class AddressPass(osmium.SimpleHandler):
    """Collects raw addresses from nodes and building ways."""

    def __init__(self):
        super().__init__()
        self.items = []  # (street, city, house, lat, lon)
        self.skipped_long_house = 0
        self.skipped_no_street = 0

    def handle(self, tags, lat, lon):
        house = (tags.get("addr:housenumber") or "").strip()
        if not house:
            return
        street = (tags.get("addr:street:uk") or tags.get("addr:street") or "").strip()
        place = (tags.get("addr:place") or "").strip()
        if not street and not place:
            self.skipped_no_street += 1
            return
        if not street:
            # In villages a house can be addressed by the settlement name only.
            street = place
        if len(street) < 2 or len(street) > 120:
            return
        if len(house.encode("utf-8")) > HOUSE_FIELD:
            self.skipped_long_house += 1
            return
        city = ""
        for key in ("addr:city:uk", "addr:city", "addr:town", "addr:village", "addr:hamlet"):
            v = (tags.get(key) or "").strip()
            if v:
                city = v
                break
        self.items.append((street, city, house, lat, lon))

    def node(self, n):
        if "addr:housenumber" not in n.tags:
            return
        loc = n.location
        if not loc.valid():
            return
        self.handle(n.tags, loc.lat, loc.lon)

    def way(self, w):
        if "addr:housenumber" not in w.tags:
            return
        lat_sum = lon_sum = 0.0
        count = 0
        for nd in w.nodes:
            loc = nd.location
            if loc.valid():
                lat_sum += loc.lat
                lon_sum += loc.lon
                count += 1
        if count == 0:
            return
        self.handle(w.tags, lat_sum / count, lon_sum / count)


class NearestPlaces:
    """Finds the nearest settlement point with a small geographic grid."""

    def __init__(self, places):
        # places: list of (name, lat, lon)
        self.places = places
        self.grid = {}
        for i, (_, lat, lon) in enumerate(places):
            key = (int(math.floor(lat / CELL)), int(math.floor(lon / CELL)))
            self.grid.setdefault(key, []).append(i)

    def nearest(self, lat, lon, max_m=NEAREST_MAX_M, candidates=None):
        """Returns (index, distance_m) or (None, None)."""
        if candidates is not None:
            best = None
            best_d = None
            for i in candidates:
                _, plat, plon = self.places[i]
                d = haversine(lat, lon, plat, plon)
                if best_d is None or d < best_d:
                    best, best_d = i, d
            return best, best_d
        cx = int(math.floor(lat / CELL))
        cy = int(math.floor(lon / CELL))
        max_cells = int(math.ceil(max_m / (CELL * 111000.0))) + 1
        best = None
        best_d = None
        for ring in range(0, max_cells + 1):
            for dx in range(-ring, ring + 1):
                for dy in range(-ring, ring + 1):
                    if max(abs(dx), abs(dy)) != ring:
                        continue
                    for i in self.grid.get((cx + dx, cy + dy), ()):
                        _, plat, plon = self.places[i]
                        d = haversine(lat, lon, plat, plon)
                        if d > max_m:
                            continue
                        if best_d is None or d < best_d:
                            best, best_d = i, d
            # A found point is final only when the next ring cannot be closer in latitude.
            if best is not None and ring >= 1:
                return best, best_d
        return best, best_d


def main():
    if len(sys.argv) < 3:
        sys.exit("usage: build_addresses.py ukraine.osm.pbf out_dir")
    pbf = sys.argv[1]
    out_dir = sys.argv[2]
    os.makedirs(out_dir, exist_ok=True)
    t0 = time.time()

    print("pass 1: settlements ...", flush=True)
    pp = PlacePass()
    pp.apply_file(pbf)
    seen_places = set()
    places = []
    for name, lat, lon in pp.places:
        key = (norm_name(name), int(round(lat * 1000)), int(round(lon * 1000)))
        if key in seen_places:
            continue
        seen_places.add(key)
        places.append((name, lat, lon))
    print(f"places={len(places)} time={time.time() - t0:.0f}s", flush=True)

    places_by_norm = {}
    for i, (name, _, _) in enumerate(places):
        places_by_norm.setdefault(norm_name(name), []).append(i)
    nearest = NearestPlaces(places)

    print("pass 2: addresses (nodes and ways) ...", flush=True)
    t1 = time.time()
    ap = AddressPass()
    ap.apply_file(pbf, locations=True)
    print(
        f"raw addresses={len(ap.items)} skipped_no_street={ap.skipped_no_street} "
        f"skipped_long_house={ap.skipped_long_house} time={time.time() - t1:.0f}s",
        flush=True,
    )

    # Canonical settlements start with the place points from OSM.
    settlements = []  # [name, norm, lat, lon]
    settlement_index = {}
    for name, lat, lon in places:
        n = norm_name(name)
        if not n or n in settlement_index:
            continue
        settlement_index[n] = len(settlements)
        settlements.append([name, n, lat, lon])

    street_display = {}  # norm -> first display spelling
    raw_records = []  # (street_norm, old_settlement_id, house, lat_e7, lon_e7)
    seen_addr = set()
    skipped_far = 0
    custom_index = {}

    for street, city, house, lat, lon in ap.items:
        sid = None
        if city:
            cn = norm_name(city)
            cands = places_by_norm.get(cn)
            if cands:
                pi, _ = nearest.nearest(lat, lon, candidates=cands)
                sid = settlement_index[norm_name(places[pi][0])]
            elif cn:
                pi, _ = nearest.nearest(lat, lon, NEAREST_MAX_M)
                if pi is None:
                    # No known place point near: remember this named settlement.
                    if cn not in custom_index:
                        custom_index[cn] = len(settlements)
                        settlements.append([city, cn, lat, lon])
                    sid = custom_index[cn]
        if sid is None:
            pi, _ = nearest.nearest(lat, lon, NEAREST_MAX_M)
            if pi is not None:
                sid = settlement_index[norm_name(places[pi][0])]
        if sid is None:
            skipped_far += 1
            continue

        sn = norm_name(street)
        if not sn:
            continue
        lat_e7 = int(round(lat * 1e7))
        lon_e7 = int(round(lon * 1e7))
        hkey = house.lower().replace(" ", "")
        key = (sn, sid, hkey, lat_e7 // 2000, lon_e7 // 2000)
        if key in seen_addr:
            continue
        seen_addr.add(key)
        if sn not in street_display:
            street_display[sn] = street.strip()
        raw_records.append((sn, sid, house, lat_e7, lon_e7))

    del ap, seen_addr
    print(
        f"usable addresses={len(raw_records)} skipped_far={skipped_far} "
        f"settlements={len(settlements)} time={time.time() - t0:.0f}s",
        flush=True,
    )

    street_norms = sorted(street_display)
    street_index = {n: i for i, n in enumerate(street_norms)}
    street_names = [street_display[n] for n in street_norms]

    # Settlements sorted by normalized name; groups refer to the new ids.
    order = sorted(range(len(settlements)), key=lambda i: settlements[i][1])
    old_to_new = {old: new for new, old in enumerate(order)}
    settlement_rows = [settlements[old] for old in order]

    groups = {}
    for sn, sid, house, lat_e7, lon_e7 in raw_records:
        street_id = street_index[sn]
        groups.setdefault((street_id, sid), []).append((lat_e7, lon_e7, house))
    del raw_records
    print(f"streets={len(street_norms)} groups={len(groups)}", flush=True)

    # Groups sorted by street id, biggest settlement first within a street.
    group_rows = sorted(groups.items(), key=lambda kv: (kv[0][0], -len(kv[1])))
    group_meta = []
    record_count = 0
    for (street_id, old_sid), recs in group_rows:
        group_meta.append((street_id, old_to_new[old_sid], record_count, len(recs)))
        record_count += len(recs)
    print(f"records={record_count}", flush=True)

    out = os.path.join(out_dir, "addresses.fnuah")
    with open(out, "wb") as f:
        f.write(b"FNUAH01\0")
        f.write(struct.pack("<I", len(street_names)))
        for name in street_names:
            nb = name.encode("utf-8")
            f.write(struct.pack("<H", len(nb)))
            f.write(nb)
        f.write(struct.pack("<I", len(settlement_rows)))
        for name, _, lat, lon in settlement_rows:
            nb = name.encode("utf-8")
            f.write(struct.pack("<ffH", lat, lon, len(nb)))
            f.write(nb)
        f.write(struct.pack("<I", len(group_meta)))
        for street_id, new_sid, start, count in group_meta:
            f.write(struct.pack("<IIII", street_id, new_sid, start, count))
        f.write(struct.pack("<I", record_count))
        buf = bytearray()
        for _, recs in group_rows:
            for lat_e7, lon_e7, house in recs:
                hb = house.encode("utf-8")[:HOUSE_FIELD]
                buf += struct.pack("<ff", lat_e7 * 1e-7, lon_e7 * 1e-7)
                buf += hb + b"\0" * (HOUSE_FIELD - len(hb))
        f.write(buf)
    print(f"written {out} size={os.path.getsize(out)} time={time.time() - t0:.0f}s", flush=True)


if __name__ == "__main__":
    main()
