#!/usr/bin/env python3
"""Adds a mask to the offline map style so only Ukraine is visible.

Usage: add_ukraine_mask.py <ukraine_adm0.geojson> <style.json>

The mask is a world rectangle with Ukraine cut out as holes (standard GeoJSON
winding: outer ring counterclockwise, holes clockwise) plus a thin border line.
"""
import json
import math
import sys

MASK_COLOR = "#e2e5e8"
BORDER_COLOR = "#8d949c"


def ring_area(ring):
    s = 0.0
    for i in range(len(ring)):
        x1, y1 = ring[i]
        x2, y2 = ring[(i + 1) % len(ring)]
        s += x1 * y2 - x2 * y1
    return s / 2.0


def simplify(points, tol):
    """Douglas-Peucker for a closed ring given without the closing point."""
    if len(points) < 5:
        return points

    def dp(pts):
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
            left = dp(pts[: idx + 1])
            right = dp(pts[idx:])
            return left[:-1] + right
        return [pts[0], pts[-1]]

    a = dp(points + [points[0]])
    return a[:-1]


def main():
    geojson_path, style_path = sys.argv[1:3]
    gj = json.load(open(geojson_path, encoding="utf-8"))
    rings = []
    for f in gj["features"]:
        g = f["geometry"]
        polys = g["coordinates"] if g["type"] == "MultiPolygon" else [g["coordinates"]]
        for poly in polys:
            for r in poly:
                pts = [(round(p[0], 4), round(p[1], 4)) for p in r]
                if pts and pts[0] == pts[-1]:
                    pts = pts[:-1]
                pts = simplify(pts, 0.004)
                if len(pts) >= 3:
                    rings.append(pts)

    world = [(-180.0, -85.0), (180.0, -85.0), (180.0, 85.0), (-180.0, 85.0)]
    if ring_area(world) < 0:
        world.reverse()
    holes = []
    border = []
    for r in rings:
        rr = list(r)
        if ring_area(rr) > 0:  # a hole must be clockwise in RFC 7946
            rr.reverse()
        holes.append(rr)
        border.append(rr + [rr[0]])

    mask = {
        "type": "FeatureCollection",
        "features": [{
            "type": "Feature",
            "properties": {},
            "geometry": {
                "type": "Polygon",
                "coordinates": [[list(p) for p in world]] + [[list(p) for p in h] for h in holes],
            },
        }],
    }
    line = {
        "type": "FeatureCollection",
        "features": [{
            "type": "Feature",
            "properties": {},
            "geometry": {
                "type": "MultiLineString",
                "coordinates": [[list(p) for p in b] for b in border],
            },
        }],
    }

    style = json.load(open(style_path, encoding="utf-8"))
    style["sources"]["freenav_ukraine_mask"] = {"type": "geojson", "data": mask}
    style["sources"]["freenav_ukraine_border"] = {"type": "geojson", "data": line}
    style["layers"] = [l for l in style["layers"] if l.get("id") not in ("freenav-ukraine-mask", "freenav-ukraine-border")]
    style["layers"].append({
        "id": "freenav-ukraine-mask",
        "type": "fill",
        "source": "freenav_ukraine_mask",
        "paint": {"fill-color": MASK_COLOR, "fill-opacity": 1},
    })
    style["layers"].append({
        "id": "freenav-ukraine-border",
        "type": "line",
        "source": "freenav_ukraine_border",
        "paint": {"line-color": BORDER_COLOR, "line-width": 1.4, "line-opacity": 0.9},
    })
    with open(style_path, "w", encoding="utf-8") as f:
        json.dump(style, f, ensure_ascii=False, separators=(",", ":"))
    print("rings", len(rings), "hole points", sum(len(h) for h in holes), "style bytes", __import__("os").path.getsize(style_path))


if __name__ == "__main__":
    main()
