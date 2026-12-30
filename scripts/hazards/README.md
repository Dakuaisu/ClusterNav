# Offline road hazard packs

These scripts make the SQLite pack described in
[`docs/protocol/hazard-pack.md`](../../docs/protocol/hazard-pack.md) from an
OpenStreetMap extract already on this machine. They do not download data.
Install `uv` and use Python 3.12 or later. The script pins pyosmium 4.4.0.

```sh
sh scripts/hazards/build.sh region.osm.pbf region.sqlite \
  --region "Example region" --bbox="12.0,76.0,14.0,78.0" \
  --source "Geofabrik extract" --source-date 2026-01-01
sh scripts/hazards/build.sh --self-test
```

The bounding box describes the extract's coverage, not the outermost mapped
nodes. `SOURCE_DATE_EPOCH` can set a reproducible build timestamp. The output
replaces an existing file only after a successful build. A full India extract
is about 1.6 GB and has not been built here.

The data is © OpenStreetMap contributors and available under the
[Open Database License 1.0](https://opendatacommons.org/licenses/odbl/1-0/).
These scripts and their pinned dependency describe how to make the derived
database again from the source extract. Not every camera or speed breaker is
mapped, and a mapped feature may no longer exist.
