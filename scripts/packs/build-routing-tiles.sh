#!/usr/bin/env bash
# Builds the routing tiles of one region from OpenStreetMap extracts, in Docker, and prints what they cost.
#
#   scripts/packs/build-routing-tiles.sh <name> <pbf-url>[,<pbf-url>…] [--motor-only]
#
# The tiles end up in $PACK_WORK/<name>/tiles. With --motor-only, ways that no motor vehicle may use are left out, and they
# end up in $PACK_WORK/<name>-motor-only/tiles. That saves 2 % for southern India (docs/offline-measurements.md), so the
# app's packs are built without it.
#
# Env: PACK_WORK (default ~/clusternav-pack-work; a country the size of India needs about 25 GB there)
#      THREADS (default: all that Docker has)
set -euo pipefail

# The same version as the engine in the app: tiles of a newer one may not open in it.
IMAGE=ghcr.io/valhalla/valhalla:3.9.2
SPEEDS=https://raw.githubusercontent.com/OpenStreetMapSpeeds/schema/master/default_speeds.json
PACK_WORK="${PACK_WORK:-$HOME/clusternav-pack-work}"

usage() { sed -n '2,12s/^# \{0,1\}//p' "$0" >&2; exit 2; }
[[ $# -eq 2 || ( $# -eq 3 && "$3" == --motor-only ) ]] || usage
[[ "$1" =~ ^[a-z0-9-]+$ && "$2" =~ ^https://[^,]+\.osm\.pbf(,https://[^,]+\.osm\.pbf)*$ ]] || usage
NAME="$1" WAYS="all ways" FLAGS=""
if [[ $# -eq 3 ]]; then
  NAME="$1-motor-only" WAYS="motor vehicles only" FLAGS="--mjolnir-include-pedestrian False --mjolnir-include-bicycle False"
fi

command -v docker > /dev/null && docker info > /dev/null 2>&1 || { echo "BLOCKED: Docker is not running" >&2; exit 2; }
THREADS="${THREADS:-$(docker info --format '{{.NCPU}}')}"

DOWNLOADS="$PACK_WORK/downloads" WORK="$PACK_WORK/$NAME"
mkdir -p "$DOWNLOADS" "$WORK"
fetch() { [[ -s "$2" ]] || { curl -fsSL --retry 3 -o "$2.part" "$1" && mv "$2.part" "$2"; }; }
FILES=()
for URL in ${2//,/ }; do
  # "latest" is an address that leads to a file with the date in its name, and the date belongs in the record.
  DATED="$(curl -fsSIL -o /dev/null -w '%{url_effective}' "$URL")"
  fetch "$DATED" "$DOWNLOADS/$(basename "$DATED")"
  FILES+=("$(basename "$DATED")")
done
fetch "$SPEEDS" "$DOWNLOADS/default_speeds.json"

# Only what an earlier run of this script left there.
rm -rf "$WORK/tiles" "$WORK/tiles.tar" "$WORK/admins.sqlite" "$WORK/input"
mkdir "$WORK/input"
for FILE in "${FILES[@]}"; do ln -f "$DOWNLOADS/$FILE" "$WORK/input/$FILE"; done
cp "$DOWNLOADS/default_speeds.json" "$WORK/default_speeds.json"
# The time zones are those of the whole world and the same for every region.
if [[ -s "$DOWNLOADS/timezones.sqlite" ]]; then cp "$DOWNLOADS/timezones.sqlite" "$WORK/timezones.sqlite"; fi

docker run --rm --cpus "$THREADS" -v "$WORK:/work" -w /work -e THREADS="$THREADS" -e FLAGS="$FLAGS" "$IMAGE" bash -euo pipefail -c '
  valhalla_build_config --mjolnir-tile-dir /work/tiles --mjolnir-tile-extract /work/tiles.tar \
    --mjolnir-admin /work/admins.sqlite --mjolnir-timezone /work/timezones.sqlite \
    --mjolnir-default-speeds-config /work/default_speeds.json $FLAGS --mjolnir-concurrency "$THREADS" > valhalla.json
  [ -s timezones.sqlite ] || { valhalla_build_timezones > timezones.sqlite.part 2> timezones.log; mv timezones.sqlite.part timezones.sqlite; }
  valhalla_build_admins --config valhalla.json input/*.osm.pbf > build.log 2>&1
  started=$SECONDS
  valhalla_build_tiles -c valhalla.json input/*.osm.pbf >> build.log 2>&1 || { tail -20 build.log >&2; exit 1; }
  took=$((SECONDS - started))
  valhalla_build_extract -c valhalla.json -v >> build.log 2>&1
  {
    for part in tiles tiles/0 tiles/1 tiles/2; do echo "$part: $(du -sb "$part" | cut -f1) bytes"; done
    echo "tiles: $(find tiles -name "*.gph" | wc -l) files"
    echo "largest tile: $(find tiles -name "*.gph" -printf "%s bytes %p\n" | sort -n | tail -1)"
    echo "tar: $(stat -c %s tiles.tar) bytes"
    echo "tiles built in: $took s with $THREADS threads"
    if [ -r /sys/fs/cgroup/memory.peak ]; then echo "peak memory: $(cat /sys/fs/cgroup/memory.peak) bytes"; else echo "peak memory: not measured"; fi
  } > result.txt
'
[[ -s "$DOWNLOADS/timezones.sqlite" ]] || cp "$WORK/timezones.sqlite" "$DOWNLOADS/timezones.sqlite"

{
  echo "region: $NAME ($WAYS)"
  for FILE in "${FILES[@]}"; do echo "map data: $FILE, $(wc -c < "$DOWNLOADS/$FILE" | tr -d ' ') bytes"; done
  echo "image: $(docker image inspect --format '{{index .RepoDigests 0}}' "$IMAGE")"
  echo "default_speeds.json: sha256 $(shasum -a 256 "$DOWNLOADS/default_speeds.json" | cut -d' ' -f1)"
  cat "$WORK/result.txt"
} | tee "$WORK/summary.txt"
