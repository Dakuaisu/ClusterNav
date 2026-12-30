#!/usr/bin/env -S uv run --script
# /// script
# requires-python = ">=3.12"
# dependencies = ["osmium==4.4.0"]
# ///
# Run: uv run --script scripts/hazards/build_hazard_pack.py --help

from __future__ import annotations

import argparse
import math
import os
import sqlite3
import tempfile
import unittest
from contextlib import closing
from dataclasses import dataclass
from datetime import UTC, date, datetime
from pathlib import Path
from typing import Final

import osmium

KINDS: Final = {"bump": 2, "hump": 3, "rumble_strip": 4}
MOTOR_ROADS: Final = frozenset({
    "motorway", "motorway_link", "trunk", "trunk_link", "primary", "primary_link",
    "secondary", "secondary_link", "tertiary", "tertiary_link", "unclassified",
    "residential", "living_street", "service", "road", "track",
})
SCALE: Final = 10_000_000


@dataclass(frozen=True, slots=True)
class PackDetails:
    region: str
    bbox: str
    source: str
    source_date: str

    def validate(self) -> None:
        south, west, north, east = (float(value) for value in self.bbox.split(","))
        if not (-90 <= south <= north <= 90 and -180 <= west <= 180 and -180 <= east <= 180):
            raise ValueError("Bounding box must be south,west,north,east in degrees")
        if not self.region.strip() or not self.source.strip():
            raise ValueError("Region and source must not be empty")
        date.fromisoformat(self.source_date)


@dataclass(slots=True)
class Hazard:
    latitude: int
    longitude: int
    kind: int
    bearing: int | None
    oneway: int = 0
    on_road: bool = False


def numeric_direction(value: str | None) -> int | None:
    if value is None:
        return None
    try:
        direction = float(value)
    except ValueError:
        return None
    if not math.isfinite(direction) or not 0 <= direction <= 360:
        return None
    return round(direction) % 360


def direction_between(start: tuple[float, float], end: tuple[float, float]) -> int | None:
    lat1, lon1 = map(math.radians, start)
    lat2, lon2 = map(math.radians, end)
    delta = lon2 - lon1
    y = math.sin(delta) * math.cos(lat2)
    x = math.cos(lat1) * math.sin(lat2) - math.sin(lat1) * math.cos(lat2) * math.cos(delta)
    if math.hypot(x, y) < 1e-12:
        return None
    return round(math.degrees(math.atan2(y, x))) % 360


class HazardNodes(osmium.SimpleHandler):
    def __init__(self) -> None:
        super().__init__()
        self.hazards: dict[int, Hazard] = {}

    def node(self, node: osmium.osm.Node) -> None:
        if not node.location.valid():
            return
        kind = 1 if node.tags.get("highway") == "speed_camera" else KINDS.get(node.tags.get("traffic_calming", ""))
        if kind is None:
            return
        bearing = numeric_direction(node.tags.get("direction")) if kind == 1 else None
        self.hazards[node.id] = Hazard(round(node.location.lat * SCALE), round(node.location.lon * SCALE), kind, bearing)


class HazardRoads(osmium.SimpleHandler):
    def __init__(self, hazards: dict[int, Hazard]) -> None:
        super().__init__()
        self.hazards = hazards

    def way(self, way: osmium.osm.Way) -> None:
        highway = way.tags.get("highway", "")
        if highway not in MOTOR_ROADS:
            return
        tag = way.tags.get("oneway", "").lower()
        reverse = tag == "-1"
        oneway = tag in {"yes", "1", "true", "-1"} or (
            tag not in {"no", "0", "false"}
            and (highway == "motorway" or way.tags.get("junction") == "roundabout")
        )
        nodes = [(node.ref, (node.lat, node.lon) if node.location.valid() else None) for node in way.nodes]
        for index, (ref, point) in enumerate(nodes):
            hazard = self.hazards.get(ref)
            if hazard is None or hazard.on_road or point is None:
                continue
            previous = nodes[index - 1][1] if index else None
            following = nodes[index + 1][1] if index + 1 < len(nodes) else None
            start, end = previous or point, following or point
            bearing = direction_between(start, end)
            if bearing is None:
                continue
            hazard.bearing = (bearing + 180) % 360 if reverse else bearing
            hazard.oneway = int(oneway)
            hazard.on_road = True


def build_pack(extract: Path, output: Path, details: PackDetails) -> None:
    details.validate()
    nodes = HazardNodes()
    nodes.apply_file(extract)
    HazardRoads(nodes.hazards).apply_file(extract, locations=True)
    timestamp = os.environ.get("SOURCE_DATE_EPOCH")
    built = datetime.fromtimestamp(int(timestamp), UTC) if timestamp is not None else datetime.now(UTC)
    metadata = {
        "format": "clusternav-hazards", "region": details.region, "bbox": details.bbox,
        "source": details.source, "source_date": details.source_date,
        "built_at": built.isoformat().replace("+00:00", "Z"), "count": str(len(nodes.hazards)),
        "attribution": "© OpenStreetMap contributors", "licence": "ODbL-1.0",
    }
    handle, name = tempfile.mkstemp(prefix=".hazards-", suffix=".sqlite", dir=output.parent)
    os.close(handle)
    temporary = Path(name)
    try:
        with closing(sqlite3.connect(temporary)) as database, database:
            database.executescript("""
                PRAGMA journal_mode=DELETE;
                PRAGMA application_id=0x434E4856;
                PRAGMA user_version=1;
                CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT) WITHOUT ROWID;
                CREATE VIRTUAL TABLE hazard USING rtree_i32(
                    id, min_lat, max_lat, min_lon, max_lon, +kind INTEGER, +bearing INTEGER, +oneway INTEGER);
            """)
            database.executemany("INSERT INTO meta VALUES (?,?)", metadata.items())
            database.executemany(
                "INSERT INTO hazard VALUES (?,?,?,?,?,?,?,?)",
                ((identifier, item.latitude, item.latitude, item.longitude, item.longitude,
                  item.kind, item.bearing, item.oneway) for identifier, item in nodes.hazards.items()),
            )
        temporary.replace(output)
    finally:
        temporary.unlink(missing_ok=True)
    for kind in range(1, 5):
        print(f"kind {kind}: {sum(item.kind == kind for item in nodes.hazards.values())}")
    print(f"total: {len(nodes.hazards)}; size: {output.stat().st_size} bytes")


def main() -> int:
    parser = argparse.ArgumentParser(description="Build an offline road hazard pack from an OSM extract")
    parser.add_argument("extract", type=Path, nargs="?")
    parser.add_argument("output", type=Path, nargs="?")
    parser.add_argument("--region")
    parser.add_argument("--bbox", help="south,west,north,east in degrees")
    parser.add_argument("--source")
    parser.add_argument("--source-date", help="extract date, YYYY-MM-DD")
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()
    if args.self_test:
        result = unittest.TextTestRunner(verbosity=2).run(unittest.defaultTestLoader.loadTestsFromName("test_hazard_pack"))
        return 0 if result.wasSuccessful() else 1
    if not all((args.extract, args.output, args.region, args.bbox, args.source, args.source_date)):
        parser.error("extract, output, --region, --bbox, --source and --source-date are required")
    build_pack(args.extract, args.output, PackDetails(args.region, args.bbox, args.source, args.source_date))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
