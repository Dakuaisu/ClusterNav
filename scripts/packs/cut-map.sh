#!/usr/bin/env bash
# Cuts the map of one region out of the newest daily build of Protomaps, in Docker. It fetches only the parts it needs.
#
#   scripts/packs/cut-map.sh <region.json> <out folder> [max zoom]
#
# Env: MAP_BUILD (default: the newest; a build is kept there for a week only)
set -euo pipefail

IMAGE=protomaps/go-pmtiles:v1.31.2
[[ $# -ge 2 && -s "$1" ]] || { sed -n '2,6s/^# \{0,1\}//p' "$0" >&2; exit 2; }
REGION="$1" OUT="$2" ZOOM="${3:-14}"
command -v docker > /dev/null && docker info > /dev/null 2>&1 || { echo "BLOCKED: Docker is not running" >&2; exit 2; }
MAP_BUILD="${MAP_BUILD:-$(curl -fsSL https://build-metadata.protomaps.dev/builds.json \
  | node -e 'const b = JSON.parse(require("fs").readFileSync(0)); console.log(b.map((x) => x.key).filter((k) => /^\d{8}\.pmtiles$/.test(k)).sort().at(-1).slice(0, 8))')}"

ID="$(node -p 'JSON.parse(require("fs").readFileSync(process.argv[1])).id' "$REGION")"
TMP="$(mktemp -d)"; trap 'rm -rf "$TMP"' EXIT
mkdir -p "$OUT"; OUT="$(cd "$OUT" && pwd)"
# One rectangle for each run of cells.
node --input-type=module -e '
  import { readFileSync, writeFileSync } from "node:fs";
  const [region, out, grid] = process.argv.slice(1);
  const { cellBox } = await import(grid);
  const coordinates = JSON.parse(readFileSync(region)).cells.map(([row, first, last]) => {
    const { south, north, west } = cellBox([row, first]), { east } = cellBox([row, last]);
    return [[[west, south], [east, south], [east, north], [west, north], [west, south]]];
  });
  writeFileSync(out, JSON.stringify({ type: "MultiPolygon", coordinates }));
' "$REGION" "$TMP/$ID.geojson" "file://$(cd "$(dirname "$0")" && pwd)/lib/grid.mjs"

FILE="$ID-$MAP_BUILD.pmtiles"
rm -f "$OUT/$FILE"
docker run --rm -v "$OUT:/out" -v "$TMP:/in:ro" "$IMAGE" extract "https://build.protomaps.com/$MAP_BUILD.pmtiles" "/out/$FILE" \
  --region="/in/$ID.geojson" --maxzoom="$ZOOM"
docker run --rm -v "$OUT:/out:ro" "$IMAGE" verify "/out/$FILE"
echo "$OUT/$FILE: $(wc -c < "$OUT/$FILE" | tr -d ' ') bytes"
