#!/usr/bin/env python3
"""Builds assets/alerts/districts.json for the route air-alert check.

Inputs:
  raions_osm.json    Overpass output: relations admin_level=6 in Ukraine
                     (out body; >; out skel qt)
  hromadas_osm.json  Overpass output: relations admin_level=7 in Ukraine
                     (out center tags) - used only to add hromada names as aliases
  ukr_adm1.geojson   geoBoundaries UKR ADM1 (to find the oblast of each raion)

Output: JSON with raions (Ukrainian name, oblast, bbox, simplified rings)
and name aliases (raion + hromada stems) for matching alerts.in.ua areas.
"""
import json
import math
import re
import struct
import sys


def load_json(path):
    with open(path, encoding="utf-8") as f:
        return json.load(f)


def ring_area(ring):
    s = 0.0
    for i in range(len(ring)):
        x1, y1 = ring[i]
        x2, y2 = ring[(i + 1) % len(ring)]
        s += x1 * y2 - x2 * y1
    return s / 2.0


def dp(points, tol):
    """Douglas-Peucker simplification for a closed ring."""
    if len(points) < 4:
        return points

    def simplify(pts):
        if len(pts) < 3:
            return pts
        ax, ay = pts[0]
        bx, by = pts[-1]
        dx, dy = bx - ax, by - ay
        den = dx * dx + dy * dy
        best, idx = -1.0, -1
        for i in range(1, len(pts) - 1):
            px, py = pts[i]
            if den == 0:
                d = math.hypot(px - ax, py - ay)
            else:
                t = max(0.0, min(1.0, ((px - ax) * dx + (py - ay) * dy) / den))
                d = math.hypot(px - (ax + t * dx), py - (ay + t * dy))
            if d > best:
                best, idx = d, i
        if best > tol:
            left = simplify(pts[: idx + 1])
            right = simplify(pts[idx:])
            return left[:-1] + right
        return [pts[0], pts[-1]]

    # Split the closed ring at its farthest point from the start.
    first = points[0]
    far = max(range(len(points)), key=lambda i: math.hypot(points[i][0] - first[0], points[i][1] - first[1]))
    a = simplify(points[: far + 1])
    b = simplify(points[far:] + [points[0]])
    out = a[:-1] + b[:-1]
    return out if len(out) >= 4 else points


def stitch_rings(way_coords):
    """Joins open way coordinate lists into closed rings."""
    ways = [list(w) for w in way_coords if len(w) >= 2]
    rings = []
    while ways:
        cur = ways.pop()
        changed = True
        while changed:
            changed = False
            if len(cur) >= 4 and cur[0] == cur[-1]:
                break
            for i, w in enumerate(ways):
                if w[0] == cur[-1]:
                    cur += w[1:]
                    ways.pop(i)
                    changed = True
                    break
                if w[-1] == cur[-1]:
                    cur += list(reversed(w))[1:]
                    ways.pop(i)
                    changed = True
                    break
                if w[-1] == cur[0]:
                    cur = w[:-1] + cur
                    ways.pop(i)
                    changed = True
                    break
                if w[0] == cur[0]:
                    cur = list(reversed(w))[:-1] + cur
                    ways.pop(i)
                    changed = True
                    break
        if len(cur) >= 4 and cur[0] == cur[-1]:
            rings.append(cur)
        elif len(cur) >= 3:
            cur.append(cur[0])
            rings.append(cur)
    return rings


def point_in_ring(lon, lat, ring):
    inside = False
    j = len(ring) - 1
    for i in range(len(ring)):
        xi, yi = ring[i]
        xj, yj = ring[j]
        if (yi > lat) != (yj > lat):
            x = (xj - xi) * (lat - yi) / (yj - yi) + xi
            if lon < x:
                inside = not inside
        j = i
    return inside


def point_in_polygon(lon, lat, rings):
    c = 0
    for r in rings:
        if point_in_ring(lon, lat, r):
            c += 1
    return c % 2 == 1


def point_in_feature(lon, lat, feature):
    g = feature["geometry"]
    polys = g["coordinates"] if g["type"] == "MultiPolygon" else [g["coordinates"]]
    return any(point_in_polygon(lon, lat, p) for p in polys)


def centroid(rings):
    """Area-weighted centroid of the largest ring."""
    ring = max(rings, key=lambda r: abs(ring_area(r)))
    a = 0.0
    cx = 0.0
    cy = 0.0
    for i in range(len(ring) - 1):
        x1, y1 = ring[i]
        x2, y2 = ring[i + 1]
        f = x1 * y2 - x2 * y1
        a += f
        cx += (x1 + x2) * f
        cy += (y1 + y2) * f
    if abs(a) < 1e-12:
        return sum(p[0] for p in ring) / len(ring), sum(p[1] for p in ring) / len(ring)
    return cx / (3 * a), cy / (3 * a)


OBLAST_UK = {
    "Cherkasy Oblast": "Черкаська область",
    "Chernihiv Oblast": "Чернігівська область",
    "Chernivtsi Oblast": "Чернівецька область",
    "Dnipropetrovsk Oblast": "Дніпропетровська область",
    "Donetsk Oblast": "Донецька область",
    "Ivano-Frankivsk Oblast": "Івано-Франківська область",
    "Kharkiv Oblast": "Харківська область",
    "Kherson Oblast": "Херсонська область",
    "Khmelnytskyi Oblast": "Хмельницька область",
    "Kirovohrad Oblast": "Кіровоградська область",
    "Kyiv Oblast": "Київська область",
    "Luhansk Oblast": "Луганська область",
    "Lviv Oblast": "Львівська область",
    "Mykolaiv Oblast": "Миколаївська область",
    "Odessa Oblast": "Одеська область",
    "Poltava Oblast": "Полтавська область",
    "Rivne Oblast": "Рівненська область",
    "Sumy Oblast": "Сумська область",
    "Ternopil Oblast": "Тернопільська область",
    "Vinnytsia Oblast": "Вінницька область",
    "Volyn Oblast": "Волинська область",
    "Zakarpattia Oblast": "Закарпатська область",
    "Zaporizhia Oblast": "Запорізька область",
    "Zhytomyr Oblast": "Житомирська область",
    "Kyiv": "Київ",
    "Autonomous Republic of Crimea": "Автономна Республіка Крим",
    "Sevastopol": "Севастополь",
}

ENDINGS = ("ський", "ська", "ське", "цький", "цька", "цьке", "зький", "зька", "зьке",
           "ого", "ої", "ий", "ій", "а", "я", "е", "у", "ю")


def stem(name):
    """Normalized stem for matching alert area names with raion and hromada names."""
    s = name.lower().replace("’", "").replace("'", "").replace("`", "")
    s = re.sub(r"^(м\.|смт|с\.|село|селище|місто)\s*", "", s)
    s = re.sub(r"\s+район$", "", s)
    s = re.sub(r"\s+(міська|сільська|селищна)\s+громада$", "", s)
    s = s.strip()
    for e in ENDINGS:
        if s.endswith(e) and len(s) - len(e) >= 4:
            s = s[: -len(e)]
            break
    if s.endswith(("ськ", "цьк", "зьк")):
        s = s[:-3]
    return s.strip()


def write_utf(f, s):
    b = s.encode("utf-8")
    f.write(struct.pack("<H", len(b)))
    f.write(b)


def write_binary(path, raions):
    """Compact binary read by DistrictIndex (alerts.fnuad)."""
    with open(path, "wb") as f:
        f.write(b"FNUAD01\x00")
        f.write(struct.pack("<I", len(raions)))
        for r in raions:
            b = r["bbox"]
            f.write(struct.pack("<4i", *(int(round(v * 1e7)) for v in b)))
            write_utf(f, r["oblast"])
            write_utf(f, r["name"])
            aliases = list(dict.fromkeys(r["aliases"]))
            f.write(struct.pack("<H", len(aliases)))
            for a in aliases:
                write_utf(f, a)
            f.write(struct.pack("<H", len(r["rings"])))
            for ring in r["rings"]:
                f.write(struct.pack("<I", len(ring)))
                for lon, lat in ring:
                    f.write(struct.pack("<2i", int(round(lon * 1e7)), int(round(lat * 1e7))))


def main():
    raions_path, hromadas_path, adm1_path, out_path = sys.argv[1:5]
    raion_data = load_json(raions_path)
    hromada_data = load_json(hromadas_path)
    adm1 = load_json(adm1_path)

    nodes = {}
    ways = {}
    relations = []
    for el in raion_data["elements"]:
        if el["type"] == "node":
            nodes[el["id"]] = (el["lon"], el["lat"])
        elif el["type"] == "way":
            ways[el["id"]] = el.get("nodes", [])
        elif el["type"] == "relation":
            relations.append(el)

    # Oblast polygons with Ukrainian names.
    oblasts = []
    for f in adm1["features"]:
        uk = OBLAST_UK.get(f["properties"]["shapeName"])
        if uk:
            oblasts.append((uk, f))

    def find_oblast(lon, lat):
        for uk, f in oblasts:
            if point_in_feature(lon, lat, f):
                return uk
        return ""

    raions = []
    used_names = set()
    for rel in relations:
        tags = rel.get("tags", {})
        name = (tags.get("name:uk") or tags.get("name") or "").strip()
        if not name:
            continue
        if not (name.endswith("район") or name.endswith("округ")):
            continue
        # Crimea relations use Russian names in OSM; add the Ukrainian name.
        name_en = (tags.get("name:en") or "").strip()
        rings = stitch_rings(
            [[nodes[n] for n in ways[m["ref"]] if n in nodes]
             for m in rel.get("members", [])
             if m["type"] == "way" and m["ref"] in ways]
        )
        rings = [r for r in rings if len(r) >= 4]
        if not rings:
            continue
        clon, clat = centroid(rings)
        oblast = find_oblast(clon, clat)
        if not oblast:
            continue
        key = (name, oblast)
        if key in used_names:
            continue
        used_names.add(key)
        simp = []
        for r in rings:
            r2 = dp(r, 0.0015)
            if len(r2) >= 4:
                simp.append([[round(x, 4), round(y, 4)] for x, y in r2])
        xs = [p[0] for r in simp for p in r]
        ys = [p[1] for r in simp for p in r]
        raions.append({
            "name": name,
            "oblast": oblast,
            "bbox": [round(min(xs), 4), round(min(ys), 4), round(max(xs), 4), round(max(ys), 4)],
            "rings": simp,
            "aliases": [stem(name)],
        })

    # City regions that are not raions (Kyiv, Sevastopol) come from ADM1.
    for uk in ("Київ", "Севастополь"):
        for f in adm1["features"]:
            if OBLAST_UK.get(f["properties"]["shapeName"]) != uk:
                continue
            geom = f["geometry"]
            polys = geom["coordinates"] if geom["type"] == "MultiPolygon" else [geom["coordinates"]]
            rings = []
            for poly in polys:
                for r in poly:
                    r2 = dp([tuple(p) for p in r], 0.0015)
                    rings.append([[round(x, 4), round(y, 4)] for x, y in r2])
            xs = [p[0] for r in rings for p in r]
            ys = [p[1] for r in rings for p in r]
            raions.append({
                "name": uk,
                "oblast": uk,
                "bbox": [round(min(xs), 4), round(min(ys), 4), round(max(xs), 4), round(max(ys), 4)],
                "rings": rings,
                "aliases": [stem(uk)],
            })

    # Hromada names as aliases of the raion that contains their center.
    for el in hromada_data["elements"]:
        c = el.get("center")
        t = el.get("tags", {})
        name = (t.get("name:uk") or t.get("name") or "").strip()
        if not c or not name:
            continue
        lon, lat = c["lon"], c["lat"]
        st = stem(name)
        for r in raions:
            b = r["bbox"]
            if not (b[0] <= lon <= b[2] and b[1] <= lat <= b[3]):
                continue
            if point_in_polygon(lon, lat, r["rings"]):
                if st and st not in r["aliases"]:
                    r["aliases"].append(st)
                break

    # Ukrainian names for Crimea raions (OSM has Russian names there).
    crimea_uk = {
        "Бахчисарайский район": "Бахчисарайський район",
        "Белогорский район": "Білогірський район",
        "Джанкойский район": "Джанкойський район",
        "Кировский район": "Кіровський район",
        "Красногвардейский район": "Красногвардійський район",
        "Красноперекопский район": "Красноперекопський район",
        "Ленинский район": "Ленінський район",
        "Нижнегорский район": "Нижньогірський район",
        "Первомайский район": "Первомайський район",
        "Раздольненский район": "Роздольненський район",
        "Сакский район": "Сакський район",
        "Симферопольский район": "Сімферопольський район",
        "Советский район": "Совітський район",
        "Черноморский район": "Чорноморський район",
    }
    for r in raions:
        uk = crimea_uk.get(r["name"])
        if uk:
            r["aliases"].append(stem(uk))

    if out_path.endswith(".json"):
        with open(out_path, "w", encoding="utf-8") as f:
            json.dump({"raions": raions}, f, ensure_ascii=False, separators=(",", ":"))
    else:
        write_binary(out_path, raions)
    print(f"raions={len(raions)} size={__import__('os').path.getsize(out_path)}")
    print("oblasts:", sorted(set(r['oblast'] for r in raions)))
    # Sanity checks for the areas seen in alerts.in.ua reports.
    for probe in [("Чернігівський", "Чернігівська область"), ("Нікопольська", "Дніпропетровська область"),
                  ("Нікопольський", "Дніпропетровська область"), ("м. Нікополь", "Дніпропетровська область"),
                  ("Кам'янець-Подільський", "Хмельницька область"), ("м. Київ", "Київ"),
                  ("Броварська", "Київська область")]:
        st = stem(probe[0])
        hit = [r["name"] for r in raions if r["oblast"] == probe[1] and st in r["aliases"]]
        print(probe[0], "->", hit[:3])


if __name__ == "__main__":
    main()
