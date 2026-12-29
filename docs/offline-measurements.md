# What offline routes cost

Measured before any of it was built into the app, to decide how offline maps are made and what the app may hold in memory.

## Routing tiles

Built with `scripts/packs/build-routing-tiles.sh` on 2026-12-29, on an Apple silicon Mac with 10 cores and 16 GB, of which
Docker had 14.6 GB. Image `ghcr.io/valhalla/valhalla@sha256:1c68a8c0f870a018b3b04dddee4b21ef2f41d24bbda68fa7b48e2bee053d5eef`
(Valhalla 3.9.2, the version inside the app's routing library). Speeds from OpenStreetMapSpeeds, `default_speeds.json` with
SHA-256 `9953f78c2407b8d2e3701fce6cc93c6a91b207a365a5d2f5564a6d1c231e5ba7`. No heights and no public transport.

"Motor" leaves out ways that no motor vehicle may use (`--motor-only`).

| Region | Map data | Ways | Loose tiles | Level 0 / 1 / 2 | Files | Largest tile | Tar | Time | Peak memory |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| malta | malta-261228.osm.pbf, 9.1 MB | all | 13.3 MB | 0.8 / 1.6 / 10.9 MB | 13 | 6.9 MB | 13.3 MB | 9 s, 2 threads | 0.6 GB |
| malta | the same | motor | 10.5 MB | 0.7 / 1.5 / 8.4 MB | 13 | 5.5 MB | 10.6 MB | 8 s, 2 threads | 0.6 GB |
| southern-zone (India) | southern-zone-261228.osm.pbf, 562.6 MB | all | 1,428.7 MB | 82.3 / 237.4 / 1,108.9 MB | 1,427 | 36.1 MB | 1,431.2 MB | 411 s, 6 threads | 9.2 GB |
| southern-zone (India) | the same | motor | 1,400.4 MB | 81.6 / 235.7 / 1,083.0 MB | 1,423 | 31.4 MB | 1,402.9 MB | 494 s, 6 threads | 10.0 GB |

**India: not measured here.** Docker had 14.6 GB of memory, but only 18 GB of disk were free, and the south alone took 9 to
10 GB of memory. The south is about a third of India's data, so all of it may come to something over 4 GB of loose tiles.
That is a guess from one region, not a measurement.

In Gozo and in the south of India the tiles say `"drive_on_right": false`, as they should: the side of a U-turn comes
from there.

What follows from it:

- **All ways.** Leaving out the others saves 2 % in India. That is under the 10 % for which it would have been worth
  differing from Valhalla's own settings.
- **The engine's cache is 200 MB.** Four times the largest tile is 144 MB, less than the least the app asks for.
- **Loose tiles, no archive.** Nothing measured here speaks against them; see "App size and build time" for the simulator.
- **Where packs can be built.** The south of India takes a Mac with 16 GB seven minutes. All of India needs more memory and
  about 25 GB of free disk.

## App size and build time

The routing library is `valhalla-mobile` 0.6.6. Built on 2026-12-29 with Xcode 27.2 on the same Mac, with the command that
GitHub's build uses, from an empty folder. The release build here is not stripped, as it is for the App Store.

| | Without the library | With it | Difference |
| --- | --- | --- | --- |
| Debug app, installed | 36,432 KB | 53,480 KB | + 17,048 KB |
| Debug executable | 25,952,880 bytes | 41,927,808 bytes | + 15,974,928 bytes |
| Debug app, zipped | 13,498,748 bytes | 17,851,528 bytes | + 4,352,780 bytes |
| Release app, installed | 24,820 KB | 38,476 KB | + 13,656 KB |
| Release app, zipped | 10,405,412 bytes | 13,744,262 bytes | + 3,338,850 bytes |
| Debug build | 31 s | 98 s, of which about 66 s fetch packages | + 67 s |

- The library's package is fetched with the source of Valhalla and sixteen more repositories, 550 MB, though only a 22 MB
  binary of it is used.
- On the simulators of iOS 26.0 and 27.2 the engine finds a route from loose tiles. From an empty folder it opens without
  complaint and then answers every request with code 171, which is why the app checks it with a known route first.
- It brings time zone data of 1.4 MB, `ValhallaMobile_Valhalla.bundle`.

To be measured on a phone, with a pack installed and in flight mode:

| Trip | Seconds until the routes show | Phone, iOS |
| --- | --- | --- |
| about 50 km | | |
| about 300 km | | |
| about 1,000 km | | |
| a new route after leaving one, phone locked | | |
