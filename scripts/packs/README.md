# Offline packs

A pack is what a rider downloads for one region: a map to look at and routing tiles to find a way with, both cut from
OpenStreetMap. The app reads a list of them, `catalog.json`, from one host. Without a host, which is how this repository
comes, it offers none and shows nothing about them.

Everything here runs on a Mac or Linux with Docker, Node.js 22 or later, and `curl`. Anybody can make the same packs from
the same public data.

## Try it with Malta

```sh
scripts/packs/build.sh test
node scripts/packs/serve.mjs ~/clusternav-pack-work/test/out
curl -s http://127.0.0.1:8788/v1/catalog.json
```

That takes a minute or two and 20 MB. The server is for this machine only and slows down with `--kbps 500`, to watch a
download or stop it half way. The app takes a list from `127.0.0.1` when it is started with
`-packCatalogueURL http://127.0.0.1:8788/v1/catalog.json`, which works in the simulator.

## What is in a pack

| File | What it is |
| --- | --- |
| `<region>-<date>.pmtiles` | The map, zoom 0 to 14, cut from a daily build of [Protomaps](https://docs.protomaps.com/basemaps/downloads). The build is read once; the app never asks Protomaps for anything |
| `<region>-r<date>.tar` | Routing tiles for Valhalla 3.9.2, in a plain archive. All of a catalogue's come from one build and can be used together |
| `LICENCE.txt` | What the files are made from and the licence they are under, for whoever finds them |
| `catalog.json` | The list, with sizes and checksums. `lib/catalogue.mjs` has its rules |

A region is a list of quarter-degree cells, `regions/<id>.json`, made with `make-cells.mjs` from the outlines of Natural
Earth. No outline is in the app or drawn anywhere. A region reaches past its border, because cells do, and its routing tiles
reach one cell further. How large all this gets is in [What offline routes cost](../../docs/offline-measurements.md).

A set in `sets/` names the map data and the regions. `main` is India with a pack for each state and union territory. It has
**never been built** in full: the routing tiles of India alone take 28 GB of memory, more than the 16 GB Mac this was written on
has.
`ncr-ut` is the first set for riders: Delhi NCR, and Uttarakhand with the plains between them, cut from the data of all India. It is online in [clusternav-maps](https://github.com/Dakuaisu/clusternav-maps); a build uses it with
`N250_PACK_HOST = dakuaisu.github.io/clusternav-maps`.

Neighbouring countries would have to come from the same build (`pbf` takes several addresses); nobody has tried that.

`build.sh main` does all of it. `PARTS=map` leaves out the routing tiles, which take by far the longest.

## Where to put them

| | Cloudflare R2 with a custom domain | GitHub Releases |
| --- | --- | --- |
| `N250_PACK_HOST` | A host name on a domain that is a zone in the same Cloudflare account as the bucket | A host that can serve `/v1/catalog.json`, with a folder if it is in one: the GitHub Pages of that repository, `<owner>.github.io/<repository>`, or the R2 option. Build with `--base https://github.com/<owner>/<repository>/releases/download/<tag>/` |
| Limits | Free: 10 GB stored, 1 million writes and 10 million reads a month, no charge for downloads. `r2.dev` addresses are rate-limited and only for trying out. `wrangler r2 object put` takes files up to 315 MB; larger ones need rclone or another S3 tool | Each file under 2 GiB, 1,000 files a release. A download is redirected to a signed address that lasts about an hour |
| To set up | The domain as a zone, a bucket, the custom domain on it, an upload tool with its key | A public repository, a release for each build, and the place for the catalogue |
| Not established | Whether the custom domain answers a range with `206` and an `ETag` | - |
| A download stopped for long | Goes on | Begins again after that hour: the phone asks the old signed address, is refused, and the app starts the file anew |
| Who sees what | Cloudflare: the internet address and the file | GitHub: the same |

Check either with `curl -sI -H 'Range: bytes=0-126' https://<host>/v1/<a pack file>`: it has to show `206`,
`content-range` and `etag`, and the same `etag` a day later.

## Publish a build

1. Build with `--previous <the catalogue that is online now>`. It refuses a name that was used before with other bytes: a
   phone may be half way through that file.
2. Upload every pack file and `LICENCE.txt`, then `catalog.json` last, with a short cache life.
3. Leave the files of the build before it for two weeks, so that downloads which have begun can finish.

How often, and on which machine, is up to whoever runs it. No job does it by itself. For one on a server:

```sh
0 3 1 */3 * cd /srv/clusternav && git pull --ff-only && scripts/packs/build.sh main --previous /srv/packs/v1/catalog.json
```

## Turn it on in the app

- [ ] Choose a host and set it up as above.
- [ ] Build `test`, upload it, and check it with `curl`.
- [ ] Put `N250_PACK_HOST = <host name>` into `Config/Local.xcconfig`, never into a tracked file, and build the app.
- [ ] Download Malta on a phone, over Wi-Fi and once stopped half way. Then remove it.
- [ ] Build `main` on a machine that is large enough and look at the sizes before uploading.
- [ ] Name the company that hosts the packs in `docs/privacy.html`, with a link to its policy.
- [ ] Keep the host's request logs off, or unread. Otherwise "Data Not Collected" in `docs/app-store/README.md` is no longer
      true.
- [ ] Add to the notes for App Review, which have to stay under 4,000 bytes: "OFFLINE MAPS / Optional. Ride settings > Maps and road alerts > Offline
      maps lists regions with their sizes; nothing is downloaded until the user taps Download. The files are map and road
      data, no code."
- [ ] On a phone, with a pack of 100 MB or more:
  1. Start a download on Wi-Fi, lock the phone and wait. The region is there when the app is next opened.
  2. Start one and use another app for all of it. The same.
  3. With **Use mobile data** off, turn Wi-Fi off before starting: "Waiting for Wi-Fi", and none is used (Settings → Mobile
     Data). With Low Data Mode and the switch on: still waiting.
  4. Start one, restart the phone before it ends, leave it locked for longer than it needs, unlock it and open the app. The
     download ends or goes on, and Settings → Privacy → Analytics names no crash.
  5. On GitHub Releases only: stop one, wait for more than an hour, tap **Download**. It begins again from nothing and ends.
  6. On a ride, lock the phone for ten minutes and leave the route in flight mode. A new route has to come: the tiles have to
     be readable with the phone locked. The simulator can't show that.

## Licence of the data

The packs are made from OpenStreetMap data, © OpenStreetMap contributors, and offered under the
[Open Database License 1.0](https://opendatacommons.org/licenses/odbl/1-0/). Whoever hosts packs passes that data on, and this
is how the licence is kept:

- the catalogue and `LICENCE.txt` beside it say what the files are and under which licence;
- the scripts here are the method by which anybody can make them again;
- the app names OpenStreetMap where it offers the packs and where it draws the map.

This follows the guidelines of the OpenStreetMap Foundation. It is no legal advice.

With thanks to Geofabrik GmbH for the extracts, to Protomaps for the daily map build, and to Natural Earth, which is in the
public domain, for the outlines that choose the cells. Speeds for roads without a sign of their own come from
[OpenStreetMapSpeeds](https://github.com/OpenStreetMapSpeeds/schema) (MIT, © 2021 OpenStreetMapSpeeds).
