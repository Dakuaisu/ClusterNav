package com.clusternav.core.packs

import com.clusternav.core.TestVectors
import com.clusternav.core.destinations.Coordinate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path

class PacksTests {
    @Test
    fun readsSharedCatalogueAndValidatesAssetsInPlace(@TempDir tempDir: Path) {
        val packsDir = File(TestVectors.rideCoreResources, "packs/v1")
        val catalogFile = File(packsDir, "catalog.json")
        val catalogue = PackCatalogue.read(catalogFile.readBytes())
        assertEquals(1, catalogue.schema)
        assertEquals("20260101", catalogue.routing?.build)
        assertEquals(2, catalogue.regions.size)

        for (region in catalogue.regions) {
            val map = assertNotNull(region.map) { "map" }.let { region.map!! }
            val mapFile = File(packsDir, map.file)
            assertEquals(map.bytes, mapFile.length())
            assertEquals(map.sha256, FileDigest.sha256(mapFile))
            val header = MapPackHeader.parse(mapFile.readBytes())
            assertNotNull(header)
            assertEquals(map.minZoom, header!!.minZoom)
            assertEquals(map.maxZoom, header.maxZoom)
            assertTrue(header.dataEnd <= map.bytes)

            val routing = region.routing!!
            val tarFile = File(packsDir, routing.file)
            assertEquals(routing.bytes, tarFile.length())
            assertEquals(routing.sha256, FileDigest.sha256(tarFile))

            val outDir = File(tempDir.toFile(), region.id)
            val tiles = TileArchive.unpack(tarFile, outDir)
            assertEquals(routing.tiles, tiles.size)
            tiles.forEach { tile ->
                val f = File(outDir, tile.path)
                assertTrue(f.exists())
                assertEquals(tile.bytes, f.length())
            }
        }

        val zz = catalogue.regions.first { it.id == "zz" }
        assertTrue(zz.cells.contains(Coordinate.of(12.875, 77.625)!!))
        val catalogNext = PackCatalogue.read(File(packsDir, "catalog-next.json").readBytes())
        assertEquals("20260201", catalogNext.routing?.build)
    }

    @Test
    fun rejectsBadCatalogueSchemasAndInvalidRegions() {
        val future = """{"schema":99,"generated":"2026-01-01","licence":"ODbL","regions":[]}"""
        assertThrows(PackCatalogueProblem.UnknownSchema::class.java) {
            PackCatalogue.read(future.encodeToByteArray())
        }

        val traversal = """
            {"schema":1,"generated":"2026-01-01","licence":"ODbL",
             "routing":{"build":"20260101","valhalla":"3.9.2","data":"2026-01-01"},
             "regions":[
               {"id":"bad","name":"Bad","group":"G","cells":[[10,10,10]],
                "map":{"format":"pmtiles","build":"20260101","tiles":"protomaps-4","minZoom":0,"maxZoom":14,"file":"../x.pmtiles","bytes":10,"sha256":"${"0".repeat(64)}"}},
               {"id":"ok","name":"Ok","group":"G","cells":[[10,10,10]],
                "map":{"format":"pmtiles","build":"20260101","tiles":"protomaps-4","minZoom":0,"maxZoom":14,"file":"ok.pmtiles","bytes":10,"sha256":"${"a".repeat(64)}"}}
             ]}
        """.trimIndent()
        val parsed = PackCatalogue.read(traversal.encodeToByteArray())
        assertEquals(listOf("ok"), parsed.regions.map { it.id })
    }

    @Test
    fun rejectsPathTraversalAndBadHeaderInTileArchive(@TempDir tempDir: Path) {
        val tar = File(tempDir.toFile(), "evil.tar")
        val header = ByteArray(512)
        val name = "../etc/passwd".encodeToByteArray()
        name.copyInto(header, 0)
        "00000000000\u0000".encodeToByteArray().copyInto(header, 124)
        header[156] = '0'.code.toByte()
        "        ".encodeToByteArray().copyInto(header, 148)
        val sum = header.sumOf { it.toInt() and 0xFF }
        "%06o\u0000 ".format(sum).encodeToByteArray().copyInto(header, 148)
        tar.writeBytes(header + ByteArray(1024))

        assertThrows(TileArchive.Problem.UnexpectedEntry::class.java) {
            TileArchive.unpack(tar, File(tempDir.toFile(), "out"))
        }
        assertNull(MapPackHeader.parse(ByteArray(127)))
        assertTrue(TileArchive.isTile("2/000/123/456.gph"))
        assertTrue(!TileArchive.isTile("2/000/123/../../x.gph"))
        assertTrue(!TileArchive.isTile("3/000/000.gph"))
    }

    @Test
    fun tileArchiveReplacesExistingTileAtomicallyAndPreservesOnTruncatedEntry(@TempDir tempDir: Path) {
        val out = File(tempDir.toFile(), "tiles")
        val existing = File(out, "0/000/001.gph").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(9, 8, 7))
        }
        val tar = File(tempDir.toFile(), "truncated.tar")
        val header = ByteArray(512)
        "0/000/001.gph".encodeToByteArray().copyInto(header, 0)
        "00000000010\u0000".encodeToByteArray().copyInto(header, 124) // claims 8 bytes
        header[156] = '0'.code.toByte()
        "        ".encodeToByteArray().copyInto(header, 148)
        val sum = header.sumOf { it.toInt() and 0xFF }
        "%06o\u0000 ".format(sum).encodeToByteArray().copyInto(header, 148)
        tar.writeBytes(header + byteArrayOf(1, 2, 3)) // truncated

        assertThrows(TileArchive.Problem.Truncated::class.java) {
            TileArchive.unpack(tar, out)
        }
        assertTrue(byteArrayOf(9, 8, 7).contentEquals(existing.readBytes()))
    }
}
