#!/usr/bin/env python3
"""Builds manifest.json for the offline data server.

Put the data files and, optionally, the app APK into one folder and run:
    python3 tools/make_manifest.py data-pack

The folder then contains everything to upload to a static file host:
    manifest.json, ukraine.pmtiles, roads.fnuag, places.fnuai, pois.fnuap,
    addresses.fnuah, FreeNavUa.apk, and per-region files:
    <region>.pmtiles, <region>.fnuag, <region>.fnuai, <region>.fnuap,
    <region>.fnuah

manifest.json describes the files, the regions and the optional app update.
The top-level `files` list keeps the whole-country set for older app versions.
The app checks `versionCode` in the app section against its own version and
offers an update when the server version is newer.
"""
import hashlib
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
REGIONS_FILE = os.path.join(HERE, "regions.json")

FILES = [
    {
        "id": "map",
        "name": "Карта України",
        "description": "Україна без сусідніх країн: вулиці, будинки, вода та підписи (масштаб 0–13).",
        "file": "ukraine.pmtiles",
    },
    {
        "id": "roads",
        "name": "Дороги для маршрутів",
        "description": "Граф доріг України для офлайн-маршрутизації, включно з вантажівками.",
        "file": "roads.fnuag",
    },
    {
        "id": "places",
        "name": "Пошук адрес",
        "description": "Міста, села та вулиці для офлайн-пошуку.",
        "file": "places.fnuai",
    },
    {
        "id": "pois",
        "name": "Заклади",
        "description": "Магазини, аптеки, АЗС, кафе та інші місця для пошуку.",
        "file": "pois.fnuap",
    },
    {
        "id": "addresses",
        "name": "Адреси будинків",
        "description": "Точні адреси будинків з усіх областей України та номери будинків на карті.",
        "file": "addresses.fnuah",
    },
]

# (id suffix, file extension, title, description template with {name})
REGION_PARTS = [
    ("map", "pmtiles", "Карта України",
     "{name}: вулиці, будинки, вода та підписи (масштаб 0–13)."),
    ("roads", "fnuag", "Дороги для маршрутів",
     "{name}: граф доріг для офлайн-маршрутизації, включно з вантажівками."),
    ("places", "fnuai", "Пошук адрес",
     "{name}: міста, села та вулиці для офлайн-пошуку."),
    ("pois", "fnuap", "Заклади",
     "{name}: магазини, аптеки, АЗС, кафе та інші місця для пошуку."),
    ("addresses", "fnuah", "Адреси будинків",
     "{name}: точні адреси будинків та номери будинків на карті."),
]
APK = "FreeNavUa.apk"
VERSION = 7


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def apk_version(path):
    """Reads versionCode and versionName from a debug/release APK with aapt2 if available."""
    # Fall back to numbers supplied in the apk_version.txt file next to the APK.
    meta = os.path.join(os.path.dirname(path), "apk_version.txt")
    if os.path.isfile(meta):
        code, name = open(meta, encoding="utf-8").read().split()
        return int(code), name
    return None, None


def file_entry(folder, item):
    path = os.path.join(folder, item["file"])
    if not os.path.isfile(path):
        return None
    entry = dict(item)
    entry["size"] = os.path.getsize(path)
    entry["sha256"] = sha256(path)
    return entry


def main():
    folder = sys.argv[1] if len(sys.argv) > 1 else "data-pack"
    files = []
    for item in FILES:
        path = os.path.join(folder, item["file"])
        if not os.path.isfile(path):
            sys.exit(f"missing file: {path}")
        entry = dict(item)
        entry["size"] = os.path.getsize(path)
        entry["sha256"] = sha256(path)
        files.append(entry)

    # Regions: each region is a separate downloadable set of the same five files.
    regions_meta = json.load(open(REGIONS_FILE, encoding="utf-8"))
    regions = []
    for meta in regions_meta:
        rid = meta["id"]
        rname = meta["name"]
        rfiles = []
        complete = True
        for suffix, ext, title, desc in REGION_PARTS:
            item = {
                "id": f"{rid}.{suffix}",
                "name": title,
                "description": desc.format(name=rname),
                "file": f"{rid}.{ext}",
            }
            entry = file_entry(folder, item)
            if entry is None:
                print(f"warning: region {rid} is missing {rid}.{ext}, skipped")
                complete = False
                break
            rfiles.append(entry)
        if not complete:
            continue
        regions.append({
            "id": rid,
            "name": rname,
            "latMin": meta["latMin"],
            "latMax": meta["latMax"],
            "lonMin": meta["lonMin"],
            "lonMax": meta["lonMax"],
            "files": rfiles,
        })

    # Date of the map data: the day the original map file was last written (UTC).
    map_path = os.path.join(folder, FILES[0]["file"])
    updated = None
    if os.path.isfile(map_path):
        import datetime
        updated = datetime.datetime.fromtimestamp(
            os.path.getmtime(map_path), datetime.timezone.utc
        ).strftime("%Y-%m-%d")
    manifest = {"version": VERSION, "files": files, "regions": regions}
    if updated:
        manifest["updated"] = updated

    apk_path = os.path.join(folder, APK)
    if os.path.isfile(apk_path):
        code, name = apk_version(apk_path)
        if code is None:
            sys.exit("FreeNavUa.apk needs apk_version.txt with: <versionCode> <versionName>")
        manifest["app"] = {
            "versionCode": code,
            "versionName": name,
            "file": APK,
            "size": os.path.getsize(apk_path),
            "sha256": sha256(apk_path),
        }

    out = os.path.join(folder, "manifest.json")
    with open(out, "w", encoding="utf-8") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=2)
        f.write("\n")
    print(f"wrote {out}: {len(files)} global files, {len(regions)} regions, app: {manifest.get('app', {}).get('versionName', 'none')}")


if __name__ == "__main__":
    main()
