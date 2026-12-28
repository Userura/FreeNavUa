#!/usr/bin/env python3
"""Builds style_dark.json from style_light.json: same layers and expressions,
dark colors for the dark app theme. Run from the repo root."""
import colorsys
import json
import re
import sys

SRC = "app/src/main/assets/offline/style_light.json"
DST = "app/src/main/assets/offline/style_dark.json"

BG = (27, 29, 28)          # dark background
WATER_HALO = (24, 46, 55)  # dark halo over water


def parse_color(text):
    m = re.fullmatch(r"#([0-9a-fA-F]{6})", text)
    if m:
        v = int(m.group(1), 16)
        return (v >> 16) & 255, (v >> 8) & 255, v & 255
    m = re.fullmatch(r"rgba?\(\s*([\d.]+)\s*,\s*([\d.]+)\s*,\s*([\d.]+)(?:\s*,\s*([\d.]+))?\s*\)", text)
    if m:
        return tuple(int(float(m.group(i))) for i in (1, 2, 3))
    return None


def to_hex(rgb):
    return "#%02x%02x%02x" % tuple(max(0, min(255, int(round(c)))) for c in rgb)


def darken(text, role):
    """Maps a light-map color to a dark-map color. role: fill, line, text, halo."""
    rgb = parse_color(text)
    if rgb is None:
        return text
    r, g, b = (c / 255.0 for c in rgb)
    h, l, s = colorsys.rgb_to_hls(r, g, b)
    if role == "text":
        nl = 0.82 if l < 0.5 else 0.70
        ns = min(1.0, s * 1.15)
        out = colorsys.hls_to_rgb(h, nl, ns)
    elif role == "halo":
        if s > 0.35 and 0.45 < h < 0.65:
            out = tuple(c / 255.0 for c in WATER_HALO)
        else:
            out = tuple(c / 255.0 for c in BG)
    else:  # fill / line
        # Light things become dark, but stay ordered: roads stay lighter than land.
        nl = 0.10 + l * 0.22 if role == "line" else 0.06 + l * 0.16
        # Strong colors (water, parks) keep some hue, weak grays become neutral.
        ns = min(1.0, s * 0.55) if s > 0.15 else s * 0.30
        out = colorsys.hls_to_rgb(h, nl, ns)
    return to_hex(tuple(c * 255 for c in out))


COLOR_RE = re.compile(r"#[0-9a-fA-F]{6}|rgba?\([^)]*\)")


def transform_value(value, role):
    if isinstance(value, str):
        return COLOR_RE.sub(lambda m: darken(m.group(0), role), value)
    if isinstance(value, list):
        return [transform_value(v, role) for v in value]
    if isinstance(value, dict):
        return {k: transform_value(v, role) for k, v in value.items()}
    return value


def main():
    style = json.load(open(SRC, encoding="utf-8"))
    for layer in style["layers"]:
        kind = layer.get("type")
        if kind == "background":
            layer.setdefault("paint", {})["background-color"] = to_hex(BG)
            continue
        for key, value in list(layer.get("paint", {}).items()):
            if "color" not in key:
                continue
            if kind == "symbol":
                role = "halo" if "halo" in key else "text"
            elif kind == "line":
                role = "line"
            else:
                role = "fill"
            layer["paint"][key] = transform_value(value, role)
    with open(DST, "w", encoding="utf-8") as f:
        json.dump(style, f, ensure_ascii=False, separators=(",", ":"))
    print("wrote", DST)


if __name__ == "__main__":
    sys.exit(main())
