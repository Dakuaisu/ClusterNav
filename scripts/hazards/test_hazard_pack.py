#!/usr/bin/env -S uv run --script
# /// script
# requires-python = ">=3.12"
# dependencies = ["osmium==4.4.0"]
# ///
# Run: uv run --script scripts/hazards/test_hazard_pack.py

from __future__ import annotations

import sqlite3
import tempfile
import unittest
from pathlib import Path

from build_hazard_pack import PackDetails, build_pack


class HazardPackPipelineTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.temp = tempfile.TemporaryDirectory()
        cls.output = Path(cls.temp.name) / "fixture.sqlite"
        details = PackDetails("Fixture", "-1,-180,1,180", "Fixture", "2026-01-01")
        build_pack(Path(__file__).with_name("fixture.osm"), cls.output, details)
        cls.db = sqlite3.connect(f"{cls.output.as_uri()}?immutable=1", uri=True)

    @classmethod
    def tearDownClass(cls) -> None:
        cls.db.close()
        cls.temp.cleanup()

    def test_the_database_identifies_the_format_and_extract(self) -> None:
        self.assertEqual(self.db.execute("PRAGMA application_id").fetchone(), (0x434E4856,))
        self.assertEqual(self.db.execute("PRAGMA user_version").fetchone(), (1,))
        metadata = dict(self.db.execute("SELECT key, value FROM meta"))
        self.assertEqual(metadata["format"], "clusternav-hazards")
        self.assertEqual(metadata["source_date"], "2026-01-01")
        self.assertEqual(metadata["bbox"], "-1,-180,1,180")
        self.assertEqual(metadata["count"], "9")
        self.assertEqual(metadata["licence"], "ODbL-1.0")

    def test_cameras_without_roads_use_only_numeric_direction(self) -> None:
        rows = self.db.execute("SELECT id,bearing,oneway FROM hazard WHERE id IN (1001,1002,1006) ORDER BY id").fetchall()
        self.assertEqual(rows, [(1001, 270, 0), (1002, None, 0), (1006, None, 0)])

    def test_reverse_oneway_turns_the_road_bearing_around(self) -> None:
        row = self.db.execute("SELECT kind,bearing,oneway FROM hazard WHERE id=1003").fetchone()
        self.assertEqual(row, (2, 270, 1))

    def test_two_way_and_inferred_motorway_directions(self) -> None:
        rows = self.db.execute("SELECT id,kind,bearing,oneway FROM hazard WHERE id IN (1004,1005,1007) ORDER BY id").fetchall()
        self.assertEqual(rows, [(1004, 3, 0, 0), (1005, 4, 90, 1), (1007, 2, 90, 0)])

    def test_unknown_calming_tags_are_not_in_the_pack(self) -> None:
        self.assertEqual(self.db.execute("SELECT id FROM hazard WHERE id=1008").fetchall(), [])

    def test_coordinates_and_large_ids_are_exact(self) -> None:
        row = self.db.execute("SELECT min_lat,min_lon FROM hazard WHERE id=1001").fetchone()
        self.assertEqual(row, (1, 1))
        row = self.db.execute("SELECT min_lon FROM hazard WHERE id=12345678901").fetchone()
        self.assertEqual(row, (1799999000,))

    def test_the_database_needs_no_journal_beside_it(self) -> None:
        self.assertEqual(self.db.execute("PRAGMA journal_mode").fetchone(), ("delete",))
        self.assertEqual(sorted(path.name for path in self.output.parent.iterdir()), ["fixture.sqlite"])

    def test_a_failed_build_keeps_the_previous_file(self) -> None:
        with tempfile.TemporaryDirectory() as folder:
            output = Path(folder) / "existing.sqlite"
            output.write_bytes(b"existing")
            details = PackDetails("Fixture", "-1,-180,1,180", "Fixture", "2026-01-01")
            with self.assertRaises((OSError, RuntimeError)):
                build_pack(Path(folder) / "missing.osm", output, details)
            self.assertEqual(output.read_bytes(), b"existing")

    def test_invalid_coverage_is_refused_before_writing(self) -> None:
        with tempfile.TemporaryDirectory() as folder:
            output = Path(folder) / "invalid.sqlite"
            details = PackDetails("Fixture", "91,-180,92,180", "Fixture", "2026-01-01")
            with self.assertRaises(ValueError):
                build_pack(Path(__file__).with_name("fixture.osm"), output, details)
            self.assertFalse(output.exists())

    def test_both_sides_of_the_date_line_are_available(self) -> None:
        query = "SELECT id FROM hazard WHERE max_lat>=? AND min_lat<=? AND max_lon>=? AND min_lon<=?"
        west = self.db.execute(query, (-1, 1, -1800000000, -1799000000)).fetchall()
        east = self.db.execute(query, (-1, 1, 1799000000, 1800000000)).fetchall()
        self.assertEqual(west, [(1009,)])
        self.assertEqual(east, [(12345678901,)])


if __name__ == "__main__":
    unittest.main()
