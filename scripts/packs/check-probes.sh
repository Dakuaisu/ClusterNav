#!/usr/bin/env bash
# Finds, for one region's routing archive, a short route that its own tiles can answer. The app asks for it before it
# trusts them, and this shows that the archive works without its neighbours.
#
#   scripts/packs/check-probes.sh <region.json> <archive.tar> <out.probe.json>
set -euo pipefail

IMAGE=ghcr.io/valhalla/valhalla:3.9.2
[[ $# -eq 3 && -s "$1" && -s "$2" ]] || { sed -n '2,6s/^# \{0,1\}//p' "$0" >&2; exit 2; }
HERE="$(cd "$(dirname "$0")" && pwd)"
TMP="$(mktemp -d)"; trap 'rm -rf "$TMP"' EXIT
mkdir "$TMP/tiles"
tar -xf "$2" -C "$TMP/tiles"

# The region's own choice first, and then the middle of its largest fine tiles: where the most roads are.
node --input-type=module -e '
  import { existsSync, readFileSync, statSync, writeFileSync } from "node:fs";
  const [regionFile, tiles, out, grid] = process.argv.slice(1);
  const { cellBox, cellsOf, CELL, tileFile } = await import(grid);
  const region = JSON.parse(readFileSync(regionFile)), middle = (cell) => { const { south, west } = cellBox(cell); return { lat: south + CELL / 2, lon: west + CELL / 2 }; };
  const largest = cellsOf(region.cells).map(middle).map((at) => ({ at, file: `${tiles}/${tileFile(2, at.lat, at.lon)}` })).filter(({ file }) => existsSync(file))
    .sort((a, b) => statSync(b.file).size - statSync(a.file).size).slice(0, 5).map(({ at }) => ({ from: at, to: { lat: Number((at.lat + 0.01).toFixed(6)), lon: at.lon } }));
  [region.probe, ...largest].filter(Boolean).forEach((probe, i) => {
    writeFileSync(`${out}/probe-${i}.json`, JSON.stringify(probe));
    writeFileSync(`${out}/ask-${i}.json`, JSON.stringify({ locations: [probe.from, probe.to], costing: "motorcycle", directions_type: "none" }));
  });
' "$1" "$TMP/tiles" "$TMP" "file://$HERE/lib/grid.mjs"

docker run --rm -v "$TMP:/work" "$IMAGE" bash -euo pipefail -c '
  valhalla_build_config --mjolnir-tile-dir /work/tiles --mjolnir-tile-extract /work/none.tar > /work/run.json
  for ask in /work/ask-*.json; do
    if valhalla_service /work/run.json route "$ask" 2> /dev/null | grep -q "\"trip\""; then basename "$ask" | tr -dc 0-9 > /work/found; exit 0; fi
  done
  exit 1' || { echo "no route was found in $2" >&2; exit 1; }
cp "$TMP/probe-$(cat "$TMP/found").json" "$3"
