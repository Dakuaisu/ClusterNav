#!/usr/bin/env bash
# Cuts the small routing region that the app's tests use out of a build of Malta, and asks the engine for the answers
# that go with it. Gozo is small, drives on the left and has roundabouts.
#
#   scripts/packs/build-routing-tiles.sh malta https://download.geofabrik.de/europe/malta-latest.osm.pbf
#   scripts/packs/make-routing-fixture.sh
#
# Env: PACK_WORK (default ~/clusternav-pack-work)
set -euo pipefail

IMAGE=ghcr.io/valhalla/valhalla:3.9.2
ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
WORK="${PACK_WORK:-$HOME/clusternav-pack-work}/malta"
OUT="$ROOT/ClusterNavTests/Fixtures/routing"
LIMIT_KB=4096
# The two finest tiles that hold Gozo, a quarter of a degree each. The coarser two levels are taken whole.
GOZO="2/000/726/536 2/000/726/537"

[[ -s "$WORK/summary.txt" ]] || { echo "BLOCKED: build Malta first (see the top of this script)" >&2; exit 2; }
command -v docker > /dev/null && docker info > /dev/null 2>&1 || { echo "BLOCKED: Docker is not running" >&2; exit 2; }

rm -rf "$WORK/fixture" "$WORK/requests" "$WORK/answers"
mkdir -p "$WORK/fixture/2" "$WORK/requests" "$WORK/answers"
cp -R "$WORK/tiles/0" "$WORK/tiles/1" "$WORK/fixture/"
for tile in $GOZO; do mkdir -p "$WORK/fixture/$(dirname "$tile")"; cp "$WORK/tiles/$tile.gph" "$WORK/fixture/$tile.gph"; done
SIZE_KB="$(find "$WORK/fixture" -name '*.gph' -exec cat {} + | wc -c | awk '{print int($1 / 1024)}')"
(( SIZE_KB <= LIMIT_KB )) || { echo "the region takes $SIZE_KB KB, more than $LIMIT_KB" >&2; exit 1; }

python3 - "$WORK/requests" <<'PY'
import json, sys
PLACES = {"victoria": (36.0440, 14.2395), "xaghra": (36.0505, 14.2645), "nadur": (36.0378, 14.2945), "mgarr": (36.0252, 14.2990)}
def ask(places, alternates):
    # As OnDeviceRouteRequest in the app writes it.
    return {"locations": [{"lat": PLACES[p][0], "lon": PLACES[p][1], "type": "break"} for p in places], "costing": "motorcycle",
            "costing_options": {"motorcycle": {"use_highways": 0.5, "use_tolls": 0.5}}, "alternates": alternates,
            "directions_type": "maneuvers", "units": "kilometers", "roundabout_exits": True}
requests = {"turns": ask(["victoria", "nadur"], 0), "alternates": ask(["victoria", "mgarr"], 2), "two-legs": ask(["victoria", "xaghra", "nadur"], 0),
            # On the road from the harbour, about a kilometre of it.
            "probe": {"locations": [{"lat": 36.0282, "lon": 14.2905}, {"lat": 36.0300, "lon": 14.2795}], "costing": "motorcycle", "directions_type": "none"}}
for name, request in requests.items():
    json.dump(request, open(f"{sys.argv[1]}/{name}.json", "w"), sort_keys=True)
PY

# There is no archive at that address, so that the engine reads the loose tiles, as it does in the app.
docker run --rm -v "$WORK:/work" "$IMAGE" bash -euo pipefail -c '
  valhalla_build_config --mjolnir-tile-dir /work/fixture --mjolnir-tile-extract /work/none.tar > /work/run.json
  for name in turns alternates two-legs probe; do
    valhalla_service /work/run.json route "/work/requests/$name.json" > "/work/answers/$name.json" 2> "/work/answers/$name.log"
  done'

rm -rf "$OUT/routing-tiles"
mkdir -p "$OUT"
cp -R "$WORK/fixture" "$OUT/routing-tiles"
python3 - "$WORK" "$OUT" "$(docker image inspect --format '{{index .RepoDigests 0}}' "$IMAGE")" <<'PY'
import glob, json, os, sys
work, out, image = sys.argv[1:]
summary = dict(line.split(": ", 1) for line in open(f"{work}/summary.txt").read().splitlines() if ": " in line)
answers = {name: json.load(open(f"{work}/answers/{name}.json")) for name in ["turns", "alternates", "two-legs", "probe"]}
for name, answer in answers.items():
    assert "trip" in answer, f"{name}: {answer}"
kinds = [m["type"] for leg in answers["turns"]["trip"]["legs"] for m in leg["maneuvers"]]
assert (26, 27) in zip(kinds, kinds[1:]) and {10, 15} & set(kinds), f"no roundabout or no turn: {kinds}"
assert answers["alternates"].get("alternates"), "no alternative"
assert len(answers["two-legs"]["trip"]["legs"]) == 2
for name in ["turns", "alternates", "two-legs"]:
    json.dump(answers[name], open(f"{out}/{name}.json", "w"), ensure_ascii=False, separators=(",", ":"))
    open(f"{out}/{name}.json", "a").write("\n")
requests = {name: json.load(open(f"{work}/requests/{name}.json")) for name in answers}
probe = [[place["lat"], place["lon"]] for place in requests["probe"]["locations"]]
fixture = {"valhalla": "3.9.2", "image": image, "osm": summary["map data"].split(",")[0], "ways": summary["region"],
           "bounds": [14.0, 36.0, 14.5, 36.25], "probe": {"from": probe[0], "to": probe[1]},
           "largestTileBytes": max(os.path.getsize(p) for p in glob.glob(f"{out}/routing-tiles/**/*.gph", recursive=True)), "requests": requests}
json.dump(fixture, open(f"{out}/fixture.json", "w"), indent=2, sort_keys=True)
open(f"{out}/fixture.json", "a").write("\n")
print(f"turns: {kinds}")
print(f"probe: {answers['probe']['trip']['summary']['length']} km; alternates: {len(answers['alternates']['alternates'])}")
PY
du -sk "$OUT"
