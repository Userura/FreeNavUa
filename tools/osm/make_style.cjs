// Generates the offline map style for FreeNavUa from @protomaps/basemaps.
// Usage: node make_style.cjs <path-to-@protomaps/basemaps package> <output.json>
const fs = require("fs");
const path = require("path");

const pkg = process.argv[2];
const out = process.argv[3];
const { layers, namedFlavor } = require(path.join(pkg, "dist/cjs/index.cjs"));

const style = {
  version: 8,
  sources: {
    protomaps: {
      type: "vector",
      attribution: "© OpenStreetMap, Protomaps",
      url: "pmtiles://asset://offline/ukraine.pmtiles",
    },
  },
  glyphs: "asset://offline/fonts/{fontstack}/{range}.pbf",
  sprite: "asset://offline/sprites/light",
  layers: layers("protomaps", namedFlavor("light"), { lang: "uk" }),
};
fs.writeFileSync(out, JSON.stringify(style));
console.log("layers:", style.layers.length, "->", out);
