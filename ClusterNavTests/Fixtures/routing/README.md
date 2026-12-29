# A small routing region for the tests

`routing-tiles/` holds Gozo, Malta, as the Valhalla routing engine reads it: loose tiles, the way the app keeps them. The
three JSON files beside it are the engine's own answers to the requests in `fixture.json`, which also names the versions,
the map data and a short route that is known to exist.

To build it again, with Docker:

```sh
scripts/packs/build-routing-tiles.sh malta https://download.geofabrik.de/europe/malta-latest.osm.pbf
scripts/packs/make-routing-fixture.sh
```

The map changes every day, so the numbers in the tests may have to follow.

Contains information from OpenStreetMap, © OpenStreetMap contributors, made available under the
[Open Database License 1.0](https://opendatacommons.org/licenses/odbl/1-0/). Extract by Geofabrik GmbH.
