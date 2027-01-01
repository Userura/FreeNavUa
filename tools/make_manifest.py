#!/usr/bin/env python3
"""Builds manifest.json for the offline data server.

Put the data files and, optionally, the app APK into one folder and run:
    python3 tools/make_manifest.py data-pack

The folder then contains everything to upload to a static file host:
    manifest.json, ukraine.pmtiles, roads.fnuag, places.fnuai, pois.fnuap,
    addresses.fnuah, FreeNavUa.apk

manifest.json describes the files and the optional app update. The app checks
`versionCode` in the app section against its own version and offers an update
when the server version is newer.
"""
import hashlib
import json
import os
import re
import sys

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
APK = "FreeNavUa.apk"
VERSION = 6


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

    # Date of the map data: the day the map file was last written (UTC).
    map_path = os.path.join(folder, FILES[0]["file"])
    updated = None
    if os.path.isfile(map_path):
        import datetime
        updated = datetime.datetime.fromtimestamp(
            os.path.getmtime(map_path), datetime.timezone.utc
        ).strftime("%Y-%m-%d")
    manifest = {"version": VERSION, "files": files}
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
    print(f"wrote {out}: {len(files)} files, app update: {manifest.get('app', {}).get('versionName', 'none')}")


if __name__ == "__main__":
    main()
