# Offline road hazard pack, version 1

A hazard pack is one SQLite database containing OpenStreetMap nodes for a
region. It is imported from Files and is read on the phone without a network
connection. The producer and the reader use this contract.

## Database

The database has `application_id` `0x434E4856` ("CNHV") and `user_version`
`1`. It uses rollback-journal mode (`DELETE`), not WAL, so the finished file
has no journal or other side files. The schema is:

```sql
PRAGMA application_id = 0x434E4856;
PRAGMA user_version = 1;
CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT) WITHOUT ROWID;
CREATE VIRTUAL TABLE hazard USING rtree_i32(
  id, min_lat, max_lat, min_lon, max_lon,
  +kind INTEGER, +bearing INTEGER, +oneway INTEGER
);
```

The R-Tree coordinates are signed integers: degrees multiplied by 10,000,000
and rounded to the nearest integer. Each row is a point, so `min_lat` equals
`max_lat` and `min_lon` equals `max_lon`. The ID is the 64-bit OSM node ID.
`rtree_i32` preserves these coordinates exactly; the ordinary floating-point
R-Tree does not.

| `kind` | Node |
| --- | --- |
| 1 | Speed camera (`highway=speed_camera`) |
| 2 | Speed bump (`traffic_calming=bump`) |
| 3 | Speed hump (`traffic_calming=hump`) |
| 4 | Rumble strip (`traffic_calming=rumble_strip`) |

`bearing` is a whole number of degrees clockwise from north, from 0 to 359,
or NULL when the road direction is not known. `oneway` is 1 for a one-way
road and 0 otherwise. A reversed one-way road's bearing follows its permitted
direction. A camera without a road bearing may use its numeric OSM
`direction`; a camera without either has a NULL bearing.

## Metadata

All metadata values are UTF-8 text. These keys are required:

| Key | Value |
| --- | --- |
| `format` | `clusternav-hazards` |
| `region` | Human-readable region name |
| `bbox` | `south,west,north,east`, decimal degrees; west greater than east means the box crosses the 180th meridian |
| `source` | Name of the OSM extract or its provider |
| `source_date` | Date of that extract, `YYYY-MM-DD` |
| `built_at` | UTC build time in ISO 8601 |
| `count` | Number of hazard rows, in decimal |
| `attribution` | `© OpenStreetMap contributors` |
| `licence` | `ODbL-1.0` |

The bounding box describes the extract's intended coverage, not just the
outermost hazard nodes. A region can contain no mapped hazards.

## Reading

Open the completed file read-only with `immutable=1`; reject a file with a
different application ID, version or `format`, or when SQLite lacks R-Tree
support. Do not create or modify side files. For a box, bind its integer
south, north, west and east to this statement:

```sql
SELECT id, min_lat, min_lon, kind, bearing, oneway FROM hazard
WHERE max_lat >= ?1 AND min_lat <= ?2 AND max_lon >= ?3 AND min_lon <= ?4
LIMIT 200;
```

A box crossing the 180th meridian is queried in two parts. The reader ignores
unknown hazard kinds rather than treating them as a known warning. The pack is
a snapshot: it cannot guarantee that every camera or speed breaker is mapped,
or that any mapped feature is still present.
