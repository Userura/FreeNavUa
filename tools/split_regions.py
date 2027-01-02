#!/usr/bin/env python3
"""Splits the all-Ukraine offline data pack into region files.

Inputs (in --src, default data-pack):
  ukraine.pmtiles, roads.fnuag, places.fnuai, pois.fnuap, addresses.fnuah

Outputs (in --out, default data-pack):
  <region>.pmtiles, <region>.fnuag, <region>.fnuai, <region>.fnuap, <region>.fnuah

The region borders come from tools/osm/ukraine_adm1.geojson (geoBoundaries
UKR ADM1). A region map keeps the map tiles that touch its polygon; the tiles
stay byte-identical to the source map, so the region edge can show a small
strip of the neighbour region at low zooms. The road graph and search files keep
only objects inside the region; the road graph has a small border buffer so
routes can reach the edge of the region.

Usage:
  python3 tools/split_regions.py [--src data-pack] [--out data-pack]
                                 [--region kyiv] [--map-only|--data-only]
                                 [--parts map,roads,places,pois,addresses]

Needs: pmtiles, mapbox-vector-tile, shapely, numpy, mercantile
  python3 -m pip install pmtiles mapbox-vector-tile shapely numpy mercantile
"""
import argparse
import gzip
import json
import math
import os
import struct
import sys
import time

import numpy as np
import mapbox_vector_tile as mvt
from pmtiles.reader import MmapSource, all_tiles
from pmtiles.tile import Compression, TileType, zxy_to_tileid
from pmtiles.writer import Writer
from shapely import contains_xy
from shapely.geometry import Point, box, mapping, shape
from shapely.prepared import prep

HERE = os.path.dirname(os.path.abspath(__file__))
REGIONS_GEOJSON = os.path.join(HERE, "osm", "ukraine_adm1.geojson")

# (id, Ukrainian name, geoBoundaries shapeName)
REGIONS = [
    ("volyn", "Волинська область", "Volyn Oblast"),
    ("rivne", "Рівненська область", "Rivne Oblast"),
    ("zhytomyr", "Житомирська область", "Zhytomyr Oblast"),
    ("kyiv-oblast", "Київська область", "Kyiv Oblast"),
    ("chernihiv", "Чернігівська область", "Chernihiv Oblast"),
    ("sumy", "Сумська область", "Sumy Oblast"),
    ("kharkiv", "Харківська область", "Kharkiv Oblast"),
    ("luhansk", "Луганська область", "Luhansk Oblast"),
    ("donetsk", "Донецька область", "Donetsk Oblast"),
    ("zaporizhzhia", "Запорізька область", "Zaporizhia Oblast"),
    ("kherson", "Херсонська область", "Kherson Oblast"),
    ("mykolaiv", "Миколаївська область", "Mykolaiv Oblast"),
    ("odesa", "Одеська область", "Odessa Oblast"),
    ("vinnytsia", "Вінницька область", "Vinnytsia Oblast"),
    ("khmelnytskyi", "Хмельницька область", "Khmelnytskyi Oblast"),
    ("ternopil", "Тернопільська область", "Ternopil Oblast"),
    ("lviv", "Львівська область", "Lviv Oblast"),
    ("ivano-frankivsk", "Івано-Франківська область", "Ivano-Frankivsk Oblast"),
    ("zakarpattia", "Закарпатська область", "Zakarpattia Oblast"),
    ("chernivtsi", "Чернівецька область", "Chernivtsi Oblast"),
    ("cherkasy", "Черкаська область", "Cherkasy Oblast"),
    ("poltava", "Полтавська область", "Poltava Oblast"),
    ("dnipropetrovsk", "Дніпропетровська область", "Dnipropetrovsk Oblast"),
    ("kirovohrad", "Кіровоградська область", "Kirovohrad Oblast"),
    ("crimea", "Автономна Республіка Крим", "Autonomous Republic of Crimea"),
    ("kyiv", "місто Київ", "Kyiv"),
    ("sevastopol", "місто Севастополь", "Sevastopol"),
]

GRAPH_CELL_DEG = 0.02
GRAPH_BUFFER_DEG = 0.12  # about 13 km around the region for the road graph


def load_region_shapes():
    gj = json.load(open(REGIONS_GEOJSON, encoding="utf-8"))
    by_name = {}
    for f in gj["features"]:
        by_name[f["properties"]["shapeName"]] = shape(f["geometry"])
    out = []
    for rid, name, shape_name in REGIONS:
        geom = by_name[shape_name]
        if not geom.is_valid:
            geom = geom.buffer(0)
        out.append({"id": rid, "name": name, "geom": geom, "bounds": geom.bounds})
    return out


# ---------------- Map (PMTiles) ----------------

def tile_bounds(z, x, y):
    n = 1 << z
    west = x / n * 360.0 - 180.0
    east = (x + 1) / n * 360.0 - 180.0
    north = math.degrees(math.atan(math.sinh(math.pi * (1 - 2 * y / n))))
    south = math.degrees(math.atan(math.sinh(math.pi * (1 - 2 * (y + 1) / n))))
    return west, south, east, north


def lonlat_to_tile(lon, lat, z, x, y, extent):
    n = 2 ** z
    px = ((lon + 180.0) / 360.0 * n - x) * extent
    west, south, east, north = tile_bounds(z, x, y)
    py = (lat - south) / (north - south) * extent
    return px, py


def listify(value):
    if isinstance(value, (list, tuple)):
        return [listify(v) for v in value]
    return value


def extract_parts(geom, kind):
    """Keeps only parts of the wanted kind: point, line or polygon."""
    if geom is None or geom.is_empty:
        return []
    t = geom.geom_type
    if kind == "polygon":
        if t in ("Polygon", "MultiPolygon"):
            return [geom]
    elif kind == "line":
        if t in ("LineString", "MultiLineString"):
            return [geom]
    else:
        if t in ("Point", "MultiPoint"):
            return [geom]
    if t == "GeometryCollection":
        out = []
        for g in geom.geoms:
            out.extend(extract_parts(g, kind))
        return out
    return []


def join_parts(parts, kind):
    from shapely.ops import unary_union
    if not parts:
        return None
    if len(parts) == 1:
        return parts[0]
    return unary_union(parts)


def clip_geometry(geom_dict, clip_poly):
    geom = shape(geom_dict)
    if geom.is_empty:
        return None
    if geom_dict["type"] in ("Point", "MultiPoint"):
        if not geom.intersects(clip_poly):
            return None
        return geom_dict
    kind = "polygon" if geom_dict["type"] in ("Polygon", "MultiPolygon") else "line"
    try:
        clipped = geom.intersection(clip_poly)
    except Exception:
        try:
            clipped = geom.buffer(0).intersection(clip_poly)
        except Exception:
            return None
    parts = extract_parts(clipped, kind)
    joined = join_parts(parts, kind)
    if joined is None or joined.is_empty:
        return None
    if kind == "polygon" and joined.area < 0.01:
        return None
    if kind == "line" and joined.length < 0.01:
        return None
    result = mapping(joined)
    return {"type": result["type"], "coordinates": listify(result["coordinates"])}


def clip_tile(raw, region, z, x, y):
    decoded = mvt.decode(raw)
    extent = 4096
    west, south, east, north = tile_bounds(z, x, y)
    # Region polygon in the decoded tile coordinate system (x right, y up).
    coords = []
    geoms = region["geom"].geoms if region["geom"].geom_type == "MultiPolygon" else [region["geom"]]
    for g in geoms:
        polygons = g.geoms if g.geom_type == "MultiPolygon" else [g]
        for poly in polygons:
            rings = []
            for ring in [poly.exterior] + list(poly.interiors):
                pts = [lonlat_to_tile(lon, lat, z, x, y, extent) for lon, lat in ring.coords]
                rings.append(pts)
            coords.append(rings)
    clip_poly = shape({"type": "MultiPolygon", "coordinates": coords})
    if not clip_poly.is_valid:
        clip_poly = clip_poly.buffer(0)

    layers = []
    for name, layer in decoded.items():
        feats = []
        for feat in layer.get("features", []):
            g = feat.get("geometry")
            if not g:
                continue
            cg = clip_geometry(g, clip_poly)
            if cg is None:
                continue
            nf = {"geometry": cg, "properties": feat.get("properties", {})}
            if "id" in feat:
                nf["id"] = feat["id"]
            feats.append(nf)
        if feats:
            layers.append({
                "name": name,
                "features": feats,
                "extent": layer.get("extent", 4096),
                "version": layer.get("version", 2),
            })
    if not layers:
        return None
    encoded = mvt.encode(layers, default_options={"y_coord_down": False})
    return gzip.compress(encoded, mtime=0)


def split_map(src, out, regions, ids):
    """Writes one PMTiles file per region with the tiles that touch the region.

    A tile is a small square at high zooms (about 3 km at zoom 13). Keeping whole
    tiles avoids re-encoding MVT data, so the split is fast and the tiles stay
    byte-identical to the source map. The border of a region can show a small
    strip of the neighbour region at its edge.
    """
    print("map: opening", os.path.join(src, "ukraine.pmtiles"), flush=True)
    f = open(os.path.join(src, "ukraine.pmtiles"), "rb")
    src_bytes = MmapSource(f)
    from pmtiles.reader import Reader
    reader = Reader(src_bytes)
    header0 = reader.header()
    metadata = reader.metadata()
    writers = {}
    files = {}
    for r in regions:
        if r["id"] not in ids:
            continue
        path = os.path.join(out, r["id"] + ".pmtiles")
        fout = open(path, "wb")
        writers[r["id"]] = (Writer(fout), fout, r)
        files[r["id"]] = path
    prepared = {r["id"]: (r, prep(r["geom"])) for r in regions if r["id"] in ids}
    t0 = time.time()
    total = 0
    selected = 0
    # Cache of the tile bbox against region checks is cheap: 27 regions per tile.
    for (z, x, y), data in all_tiles(src_bytes):
        total += 1
        west, south, east, north = tile_bounds(z, x, y)
        tb = box(west, south, east, north)
        for rid, (r, pp) in prepared.items():
            b = r["bounds"]
            if east < b[0] or west > b[2] or north < b[1] or south > b[3]:
                continue
            if not pp.intersects(tb):
                continue
            writers[rid][0].write_tile(zxy_to_tileid(z, x, y), data)
            selected += 1
        if total % 20000 == 0:
            print(f"  map tiles {total} time {time.time() - t0:.0f}s", flush=True)
    for rid, (w, fout, r) in writers.items():
        min_lon, min_lat, max_lon, max_lat = r["bounds"]
        cx = (min_lon + max_lon) / 2
        cy = (min_lat + max_lat) / 2
        h = {
            "version": 3,
            "tile_type": TileType.MVT,
            "tile_compression": Compression.GZIP,
            "internal_compression": Compression.GZIP,
            "min_zoom": header0.get("min_zoom", 0),
            "max_zoom": header0.get("max_zoom", 13),
            "min_lon_e7": int(min_lon * 1e7),
            "min_lat_e7": int(min_lat * 1e7),
            "max_lon_e7": int(max_lon * 1e7),
            "max_lat_e7": int(max_lat * 1e7),
            "center_zoom": 7,
            "center_lon_e7": int(cx * 1e7),
            "center_lat_e7": int(cy * 1e7),
        }
        md = dict(metadata)
        md["name"] = "FreeNavUa " + r["name"]
        w.finalize(h, md)
        fout.close()
        print(f"  wrote {rid}.pmtiles {os.path.getsize(files[rid]) / 1048576:.1f} MB", flush=True)
    f.close()
    print(f"map done: tiles={total} selected_parts={selected} time={time.time() - t0:.0f}s", flush=True)


# ---------------- Places / POIs ----------------

def read_places(path):
    b = open(path, "rb").read()
    pos = 8
    def u32():
        nonlocal pos
        v = struct.unpack_from("<I", b, pos)[0]; pos += 4; return v
    def u16():
        nonlocal pos
        v = struct.unpack_from("<H", b, pos)[0]; pos += 2; return v
    def f32():
        nonlocal pos
        v = struct.unpack_from("<f", b, pos)[0]; pos += 4; return v
    def u8():
        nonlocal pos
        v = b[pos]; pos += 1; return v
    def text(n):
        nonlocal pos
        s = b[pos:pos + n]; pos += n; return s
    pc = u32()
    places = []
    for _ in range(pc):
        lat, lon, rank = f32(), f32(), u8()
        name = text(u16())
        places.append((lat, lon, rank, name))
    sc = u32()
    streets = []
    for _ in range(sc):
        lat, lon = f32(), f32()
        name = text(u16())
        streets.append((lat, lon, name))
    return places, streets


def write_places(path, places, streets):
    with open(path, "wb") as f:
        f.write(b"FNUAI01\0")
        f.write(struct.pack("<I", len(places)))
        for lat, lon, rank, name in places:
            f.write(struct.pack("<ffBH", lat, lon, rank, len(name)))
            f.write(name)
        f.write(struct.pack("<I", len(streets)))
        for lat, lon, name in streets:
            f.write(struct.pack("<ffH", lat, lon, len(name)))
            f.write(name)


def read_pois(path):
    b = open(path, "rb").read()
    pos = 8
    count = struct.unpack_from("<I", b, pos)[0]; pos += 4
    out = []
    for _ in range(count):
        lat, lon, cat, ln = struct.unpack_from("<ffBH", b, pos); pos += 11
        name = b[pos:pos + ln]; pos += ln
        out.append((lat, lon, cat, name))
    return out


def write_pois(path, items):
    with open(path, "wb") as f:
        f.write(b"FNUAP01\0")
        f.write(struct.pack("<I", len(items)))
        for lat, lon, cat, name in items:
            f.write(struct.pack("<ffBH", lat, lon, cat, len(name)))
            f.write(name)


def mask_points(geom, lats, lons):
    lats = np.asarray(lats, dtype=np.float64)
    lons = np.asarray(lons, dtype=np.float64)
    return contains_xy(geom, lons, lats)


def split_places(src, out, regions, ids):
    places, streets = read_places(os.path.join(src, "places.fnuai"))
    plat = [p[0] for p in places]; plon = [p[1] for p in places]
    slat = [s[0] for s in streets]; slon = [s[1] for s in streets]
    for r in regions:
        if r["id"] not in ids:
            continue
        pm = mask_points(r["geom"], plat, plon)
        sm = mask_points(r["geom"], slat, slon)
        write_places(os.path.join(out, r["id"] + ".fnuai"),
                     [p for p, ok in zip(places, pm) if ok],
                     [s for s, ok in zip(streets, sm) if ok])
    print(f"places: {len(places)} places, {len(streets)} streets -> {len(ids)} regions", flush=True)


def split_pois(src, out, regions, ids):
    pois = read_pois(os.path.join(src, "pois.fnuap"))
    lat = [p[0] for p in pois]; lon = [p[1] for p in pois]
    for r in regions:
        if r["id"] not in ids:
            continue
        m = mask_points(r["geom"], lat, lon)
        write_pois(os.path.join(out, r["id"] + ".fnuap"), [p for p, ok in zip(pois, m) if ok])
    print(f"pois: {len(pois)} -> {len(ids)} regions", flush=True)


# ---------------- Addresses ----------------

def split_addresses(src, out, regions, ids):
    b = open(os.path.join(src, "addresses.fnuah"), "rb").read()
    pos = 8
    def u32():
        nonlocal pos
        v = struct.unpack_from("<I", b, pos)[0]; pos += 4; return v
    def u16():
        nonlocal pos
        v = struct.unpack_from("<H", b, pos)[0]; pos += 2; return v
    def f32():
        nonlocal pos
        v = struct.unpack_from("<f", b, pos)[0]; pos += 4; return v
    street_count = u32()
    street_names = []
    for _ in range(street_count):
        ln = u16(); street_names.append(b[pos:pos + ln]); pos += ln
    settlement_count = u32()
    settlements = []
    for _ in range(settlement_count):
        lat, lon = f32(), f32(); ln = u16()
        settlements.append((lat, lon, b[pos:pos + ln])); pos += ln
    group_count = u32()
    groups = []
    for _ in range(group_count):
        groups.append(struct.unpack_from("<IIII", b, pos)); pos += 16
    rec_count = u32()
    rec_off = pos
    # Read coordinates of every record.
    all_lat = np.empty(rec_count, dtype=np.float32)
    all_lon = np.empty(rec_count, dtype=np.float32)
    for i in range(rec_count):
        all_lat[i], all_lon[i] = struct.unpack_from("<ff", b, rec_off + i * 20)
    print(f"addresses: {street_count} streets, {settlement_count} settlements, {group_count} groups, {rec_count} records", flush=True)
    for r in regions:
        if r["id"] not in ids:
            continue
        rec_mask = mask_points(r["geom"], all_lat, all_lon)
        used_st = set()
        used_se = set()
        new_groups = []
        new_records = bytearray()
        for st, se, start, cnt in groups:
            # All records of this group are contiguous.
            sub = rec_mask[start:start + cnt]
            if not sub.any():
                continue
            idxs = np.nonzero(sub)[0]
            used_st.add(st); used_se.add(se)
            new_groups.append((st, se, len(new_records) // 20, len(idxs)))
            for j in idxs:
                off = rec_off + (start + int(j)) * 20
                new_records += b[off:off + 20]
        st_ids = sorted(used_st)
        se_ids = sorted(used_se)
        st_remap = {old: i for i, old in enumerate(st_ids)}
        se_remap = {old: i for i, old in enumerate(se_ids)}
        with open(os.path.join(out, r["id"] + ".fnuah"), "wb") as f:
            f.write(b"FNUAH01\0")
            f.write(struct.pack("<I", len(st_ids)))
            for old in st_ids:
                nm = street_names[old]
                f.write(struct.pack("<H", len(nm))); f.write(nm)
            f.write(struct.pack("<I", len(se_ids)))
            for old in se_ids:
                lat, lon, nm = settlements[old]
                f.write(struct.pack("<ffH", lat, lon, len(nm))); f.write(nm)
            f.write(struct.pack("<I", len(new_groups)))
            for st, se, start, cnt in new_groups:
                f.write(struct.pack("<IIII", st_remap[st], se_remap[se], start, cnt))
            f.write(struct.pack("<I", len(new_records) // 20))
            f.write(new_records)
    print(f"addresses done -> {len(ids)} regions", flush=True)


# ---------------- Road graph ----------------

def split_roads(src, out, regions, ids):
    path = os.path.join(src, "roads.fnuag")
    data = np.memmap(path, dtype=np.uint8, mode="r")
    magic = bytes(data[:8])
    if magic != b"FNUAG02\0":
        raise SystemExit("bad roads.fnuag magic")
    node_count, edge_count = struct.unpack_from("<II", data, 8)
    min_lat0, min_lon0, max_lat0, max_lon0 = struct.unpack_from("<dddd", data, 16)
    cell_deg, gx0, gy0 = struct.unpack_from("<fII", data, 48)
    lat_off = 60
    lon_off = lat_off + node_count * 4
    off_off = lon_off + node_count * 4
    to_off = off_off + (node_count + 1) * 4
    dist_off = to_off + edge_count * 4
    meta_off = dist_off + edge_count * 4
    w_off = meta_off + edge_count * 2
    h_off = w_off + edge_count
    cell_off = h_off + edge_count
    grid_off = cell_off + (gx0 * gy0 + 1) * 4
    print(f"roads: nodes={node_count} edges={edge_count}", flush=True)
    lats = np.frombuffer(data, dtype="<i4", count=node_count, offset=lat_off)
    lons = np.frombuffer(data, dtype="<i4", count=node_count, offset=lon_off)
    offsets = np.frombuffer(data, dtype="<u4", count=node_count + 1, offset=off_off)
    edge_to = np.frombuffer(data, dtype="<u4", count=edge_count, offset=to_off)
    edge_dist = np.frombuffer(data, dtype="<u4", count=edge_count, offset=dist_off)
    edge_meta = np.frombuffer(data, dtype="<u2", count=edge_count, offset=meta_off)
    edge_w = np.frombuffer(data, dtype=np.uint8, count=edge_count, offset=w_off)
    edge_h = np.frombuffer(data, dtype=np.uint8, count=edge_count, offset=h_off)
    # Build edge source array from offsets.
    counts = np.diff(offsets.astype(np.int64))
    edge_u = np.repeat(np.arange(node_count, dtype=np.int64), counts)
    lat_f = lats.astype(np.float64) * 1e-7
    lon_f = lons.astype(np.float64) * 1e-7
    for r in regions:
        if r["id"] not in ids:
            continue
        geom = r["geom"].buffer(GRAPH_BUFFER_DEG)
        bmin_lon, bmin_lat, bmax_lon, bmax_lat = geom.bounds
        cand = np.nonzero((lat_f >= bmin_lat) & (lat_f <= bmax_lat) &
                          (lon_f >= bmin_lon) & (lon_f <= bmax_lon))[0]
        node_mask = np.zeros(node_count, dtype=bool)
        if len(cand):
            node_mask[cand] = contains_xy(geom, lon_f[cand], lat_f[cand])
        keep = node_mask[edge_u] & node_mask[edge_to]
        e_idx = np.nonzero(keep)[0]
        if len(e_idx) == 0:
            print(f"  {r['id']}: empty road graph")
            continue
        u = edge_u[e_idx]
        v = edge_to[e_idx].astype(np.int64)
        used_nodes = np.unique(np.concatenate([u, v]))
        remap = np.full(node_count, -1, dtype=np.int64)
        remap[used_nodes] = np.arange(len(used_nodes), dtype=np.int64)
        nu = remap[u].astype(np.uint32)
        nv = remap[v].astype(np.uint32)
        n_count = len(used_nodes)
        e_count = len(e_idx)
        nlats = lats[used_nodes].astype("<i4")
        nlons = lons[used_nodes].astype("<i4")
        # Edges remain sorted by source node because old order and remap are ascending.
        ncounts = np.bincount(nu, minlength=n_count).astype(np.int64)
        noffsets = np.zeros(n_count + 1, dtype="<u4")
        noffsets[1:] = np.cumsum(ncounts).astype("<u4")
        nmin_lat = float(nlats.min()) * 1e-7
        nmax_lat = float(nlats.max()) * 1e-7
        nmin_lon = float(nlons.min()) * 1e-7
        nmax_lon = float(nlons.max()) * 1e-7
        gx = int((nmax_lon - nmin_lon) / GRAPH_CELL_DEG) + 1
        gy = int((nmax_lat - nmin_lat) / GRAPH_CELL_DEG) + 1
        cells = gx * gy
        cx = np.minimum(gx - 1, ((nlons.astype(np.float64) * 1e-7 - nmin_lon) / GRAPH_CELL_DEG).astype(np.int64))
        cy = np.minimum(gy - 1, ((nlats.astype(np.float64) * 1e-7 - nmin_lat) / GRAPH_CELL_DEG).astype(np.int64))
        cell_ids = cy * gx + cx
        ccounts = np.bincount(cell_ids, minlength=cells).astype(np.int64)
        ncell_counts = np.zeros(cells + 1, dtype="<u4")
        ncell_counts[1:] = np.cumsum(ccounts).astype("<u4")
        grid_nodes = np.argsort(cell_ids, kind="stable").astype("<u4")
        with open(os.path.join(out, r["id"] + ".fnuag"), "wb") as f:
            f.write(b"FNUAG02\0")
            f.write(struct.pack("<II", n_count, e_count))
            f.write(struct.pack("<dddd", nmin_lat, nmin_lon, nmax_lat, nmax_lon))
            f.write(struct.pack("<fII", GRAPH_CELL_DEG, gx, gy))
            f.write(nlats.tobytes())
            f.write(nlons.tobytes())
            f.write(noffsets.tobytes())
            f.write(nv.astype("<u4").tobytes())
            f.write(edge_dist[e_idx].astype("<u4").tobytes())
            f.write(edge_meta[e_idx].astype("<u2").tobytes())
            f.write(edge_w[e_idx].astype(np.uint8).tobytes())
            f.write(edge_h[e_idx].astype(np.uint8).tobytes())
            f.write(ncell_counts.tobytes())
            f.write(grid_nodes.tobytes())
        print(f"  {r['id']}: nodes={n_count} edges={e_count} size={os.path.getsize(os.path.join(out, r['id'] + '.fnuag')) / 1048576:.1f} MB", flush=True)
    print("roads done", flush=True)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--src", default="data-pack")
    ap.add_argument("--out", default="data-pack")
    ap.add_argument("--region", action="append", default=[], help="region id (repeatable)")
    ap.add_argument("--map-only", action="store_true")
    ap.add_argument("--data-only", action="store_true")
    ap.add_argument("--parts", default="map,roads,places,pois,addresses")
    args = ap.parse_args()
    os.makedirs(args.out, exist_ok=True)
    regions_all = load_region_shapes()
    valid_ids = {r["id"] for r in regions_all}
    ids = set(args.region) if args.region else valid_ids
    bad = ids - valid_ids
    if bad:
        raise SystemExit(f"unknown regions: {sorted(bad)}")
    parts = set(args.parts.split(","))
    if args.map_only:
        parts = {"map"}
    if args.data_only:
        parts.discard("map")
    if "map" in parts:
        split_map(args.src, args.out, regions_all, ids)
    if "places" in parts:
        split_places(args.src, args.out, regions_all, ids)
    if "pois" in parts:
        split_pois(args.src, args.out, regions_all, ids)
    if "addresses" in parts:
        split_addresses(args.src, args.out, regions_all, ids)
    if "roads" in parts:
        split_roads(args.src, args.out, regions_all, ids)


if __name__ == "__main__":
    main()
