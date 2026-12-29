#!/usr/bin/env bash
# Builds every pack of a set and the list of them, from public data, in Docker.
#
#   scripts/packs/build.sh <set> [--map-build YYYYMMDD] [--base https://…/] [--previous <catalog.json>]
#
# <set> is a file in scripts/packs/sets. What has to be uploaded under /v1/ ends up in $PACK_WORK/<set>/out/v1.
#
# Env: PACK_WORK (default ~/clusternav-pack-work), THREADS (see build-routing-tiles.sh)
#      PARTS=map leaves out the routing tiles, which take by far the longest; PARTS=routing leaves out the maps
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
usage() { sed -n '2,10s/^# \{0,1\}//p' "$0" >&2; exit 2; }
SET="${1:-}"; [[ "$SET" =~ ^[a-z0-9-]+$ && -s "$HERE/sets/$SET.json" ]] || usage
shift
CATALOGUE=()
while [[ $# -ge 2 ]]; do
  case "$1" in
    --map-build) export MAP_BUILD="$2" ;;
    --base | --previous) CATALOGUE+=("$1" "$2") ;;
    *) usage ;;
  esac
  shift 2
done
[[ $# -eq 0 ]] || usage

export PACK_WORK="${PACK_WORK:-$HOME/clusternav-pack-work}"
PARTS="${PARTS:-map routing}"
field() { node -p 'const s = JSON.parse(require("fs").readFileSync(process.argv[1])), v = eval("s." + process.argv[2]); Array.isArray(v) ? v.join(process.argv[3]) : v' "$HERE/sets/$SET.json" "$1" "${2:- }"; }
BUILD="$PACK_WORK/$SET"; OUT="$BUILD/out/v1"
rm -rf "$BUILD/out" "$BUILD/parts"
mkdir -p "$OUT" "$BUILD/parts"

ROUTING_BUILD=""
if [[ "$PARTS" == *routing* ]]; then
  "$HERE/build-routing-tiles.sh" "$(field name)" "$(field pbf ,)"
  # The date in the name of the map data, 261227 in malta-261227.osm.pbf.
  ROUTING_BUILD="20$(sed -n 's/^map data: .*-\([0-9]\{6\}\)\.osm\.pbf.*/\1/p' "$BUILD/summary.txt" | head -1)"
  [[ "$ROUTING_BUILD" =~ ^[0-9]{8}$ ]] || { echo "no date in the name of the map data" >&2; exit 1; }
fi
if [[ "$PARTS" == *map* && -z "${MAP_BUILD:-}" ]]; then
  MAP_BUILD="$(curl -fsSL https://build-metadata.protomaps.dev/builds.json \
    | node -e 'const b = JSON.parse(require("fs").readFileSync(0)); console.log(b.map((x) => x.key).filter((k) => /^\d{8}\.pmtiles$/.test(k)).sort().at(-1).slice(0, 8))')"
  export MAP_BUILD
fi

for ID in $(field regions); do
  REGION="$HERE/regions/$ID.json"
  if [[ -n "$ROUTING_BUILD" ]]; then
    node "$HERE/cut-routing.mjs" "$REGION" "$BUILD/tiles" "$OUT/$ID-r$ROUTING_BUILD.tar" "$(field ring)" > "$BUILD/parts/$ID.routing.json"
    "$HERE/check-probes.sh" "$REGION" "$OUT/$ID-r$ROUTING_BUILD.tar" "$BUILD/parts/$ID.probe.json"
  fi
  [[ "$PARTS" != *map* ]] || "$HERE/cut-map.sh" "$REGION" "$OUT" "$(field maxZoom)"
done

node -e '
  const { readFileSync, existsSync, writeFileSync } = require("fs");
  const [here, set, build, routingBuild, mapBuild] = process.argv.slice(1), json = (path) => JSON.parse(readFileSync(path));
  const regions = json(`${here}/sets/${set}.json`).regions.map((id) => {
    const { name, group, cells } = json(`${here}/regions/${id}.json`), parts = `${build}/parts/${id}`;
    return {
      id, name, group, cells,
      ...(mapBuild && { map: { build: mapBuild, tiles: "protomaps-4", file: `${id}-${mapBuild}.pmtiles` } }),
      ...(existsSync(`${parts}.routing.json`) && { routing: { file: `${id}-r${routingBuild}.tar`, tiles: json(`${parts}.routing.json`).tiles, probe: json(`${parts}.probe.json`) } }),
    };
  });
  const day = routingBuild.replace(/(\d{4})(\d\d)(\d\d)/, "$1-$2-$3");
  writeFileSync(`${build}/parts/build.json`, JSON.stringify({ ...(routingBuild && { routing: { build: routingBuild, valhalla: "3.9.2", data: day } }), regions }));
' "$HERE" "$SET" "$BUILD" "$ROUTING_BUILD" "$([[ "$PARTS" == *map* ]] && echo "$MAP_BUILD")"
cat > "$OUT/LICENCE.txt" <<'TEXT'
Map and routing data © OpenStreetMap contributors, Open Database License 1.0, https://www.openstreetmap.org/copyright
The files in this folder are made from OpenStreetMap data and are offered under that licence:
https://opendatacommons.org/licenses/odbl/1-0/
The scripts that make them: https://github.com/Dakuaisu/ClusterNav/tree/main/scripts/packs
TEXT
node "$HERE/make-catalogue.mjs" "$BUILD/parts/build.json" "$OUT" ${CATALOGUE[@]+"${CATALOGUE[@]}"}
ls -l "$OUT"
