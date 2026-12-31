package com.clusternav.android.packs

import com.clusternav.android.map.OfflineMapStyle
import com.clusternav.core.packs.PackCatalogue
import com.clusternav.core.packs.PackFormat
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class OfflinePackStoreTests {
    @Test
    fun downloaderResumesWithRangeAndRestartsOn403() = runBlocking {
        val tempDir = Files.createTempDirectory("pack-dl").toFile()
        val folder = PackFolder(tempDir)
        folder.make(folder.downloads)
        val fullPayload = ByteArray(1024) { (it % 127).toByte() }
        val fileName = "region-20260101.pmtiles"
        folder.partial(fileName).writeBytes(fullPayload.copyOfRange(0, 256))

        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .addHeader("Content-Range", "bytes 256-1023/1024")
                .setBody(Buffer().write(fullPayload.copyOfRange(256, fullPayload.size)))
        )
        server.enqueue(MockResponse().setResponseCode(403))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(fullPayload))
        )
        server.start()
        try {
            val downloader = OkHttpPackDownloader()
            val latch1 = CountDownLatch(1)
            var finished1: File? = null
            downloader.onFinished = { _, location ->
                finished1 = location
                latch1.countDown()
            }
            downloader.start(fileName, server.url("/$fileName").toString(), fullPayload.size.toLong(), true, folder)
            assertTrue(latch1.await(10, TimeUnit.SECONDS))
            val req1 = server.takeRequest()
            assertEquals("bytes=256-", req1.getHeader("Range"))
            assertTrue(fullPayload.contentEquals(finished1!!.readBytes()))

            finished1.delete()
            folder.partial(fileName).writeBytes(fullPayload.copyOfRange(0, 128))
            val latch2 = CountDownLatch(1)
            var finished2: File? = null
            downloader.onFinished = { _, location ->
                finished2 = location
                latch2.countDown()
            }
            downloader.start(fileName, server.url("/$fileName").toString(), fullPayload.size.toLong(), true, folder)
            assertTrue(latch2.await(10, TimeUnit.SECONDS))
            val req2 = server.takeRequest()
            assertEquals("bytes=128-", req2.getHeader("Range"))
            val req3 = server.takeRequest()
            assertNull(req3.getHeader("Range"))
            assertTrue(fullPayload.contentEquals(finished2!!.readBytes()))
        } finally {
            server.shutdown()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun offlineMapStyleReplacesPackPlaceholderAndChecksPrefix() {
        val template = """{"sources":{"protomaps":{"type":"vector","url":"pmtiles://{{PACK}}"}}}"""
        val file = File("/data/user/0/com.clusternav.android/no_backup/Packs/map/in-ncr.pmtiles")
        val rendered = OfflineMapStyle.json(template, file)
        assertNotNull(rendered)
        assertTrue(rendered!!.contains("pmtiles://file://"))
        assertNull(OfflineMapStyle.json("""{"sources":{}}""", file))
        assertEquals("Waiting for Wi-Fi", OfflinePackStore.heldBack(PackNetwork.EXPENSIVE, mobileData = false))
        assertNull(OfflinePackStore.heldBack(PackNetwork.EXPENSIVE, mobileData = true))
        assertEquals("Waiting. Data Saver is on.", OfflinePackStore.heldBack(PackNetwork.CONSTRAINED, mobileData = true))
        assertEquals(PackFormat.CATALOGUE_SCHEMA, 1)
    }

    @Test
    fun sharedTileRemovalKeepsTilesNeededByAnotherRegion() {
        val tempDir = Files.createTempDirectory("pack-shared").toFile()
        try {
            val folder = PackFolder(tempDir)
            val build = "20260101"
            val sharedTile = com.clusternav.core.packs.TileArchive.Tile("2/000/000/001.gph", 10L)
            val onlyA = com.clusternav.core.packs.TileArchive.Tile("2/000/000/002.gph", 10L)
            val onlyB = com.clusternav.core.packs.TileArchive.Tile("2/000/000/003.gph", 10L)
            for ((region, tiles) in listOf("a" to listOf(sharedTile, onlyA), "b" to listOf(sharedTile, onlyB))) {
                for (t in tiles) {
                    val f = File(folder.staging(region, build), t.path)
                    f.parentFile?.mkdirs()
                    f.writeBytes(ByteArray(10))
                }
                folder.install(tiles, region, build)
            }
            folder.remove("a", build)
            assertTrue(File(folder.tiles(build), sharedTile.path).exists())
            assertTrue(File(folder.tiles(build), onlyB.path).exists())
            assertTrue(!File(folder.tiles(build), onlyA.path).exists())
            folder.remove("b", build)
            assertTrue(!folder.build(build).exists())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun catalogJsonRawBytesRoundTripOfflineAfterRefresh() {
        val tempDir = Files.createTempDirectory("pack-cat").toFile()
        val rawCatalog = """
            {
              "schema": 1,
              "generated": "2026-01-01T00:00:00Z",
              "licence": "ODbL-1.0",
              "base": "https://example.invalid/v1/",
              "regions": [
                {
                  "id": "in-ncr",
                  "name": "Delhi NCR",
                  "group": "India",
                  "cells": [[474, 1028, 1029]],
                  "map": {
                    "format": "pmtiles",
                    "build": "20260101",
                    "tiles": "protomaps-4",
                    "file": "in-ncr-20260101.pmtiles",
                    "bytes": 1000,
                    "sha256": "0000000000000000000000000000000000000000000000000000000000000000",
                    "minZoom": 0,
                    "maxZoom": 14
                  }
                }
              ]
            }
        """.trimIndent().toByteArray(Charsets.UTF_8)
        try {
            val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Unconfined)
            val store1 = OfflinePackStore(
                storageDir = tempDir,
                catalogueAddress = "https://example.invalid/v1/catalog.json",
                fetchCatalogueBytes = { rawCatalog },
                scope = scope
            )
            store1.refreshCatalogue()
            val catFile = File(store1.folder.root, "catalog.json")
            val deadline = System.currentTimeMillis() + 3_000L
            while (!catFile.exists() && System.currentTimeMillis() < deadline) Thread.sleep(10)
            assertTrue("Expected catalog.json written", catFile.exists())

            val store2 = OfflinePackStore(
                storageDir = tempDir,
                catalogueAddress = "https://example.invalid/v1/catalog.json",
                fetchCatalogueBytes = { null },
                scope = scope
            )
            assertEquals(1, store2.catalogue.value?.regions?.size ?: 0)
            assertEquals("in-ncr", store2.catalogue.value?.regions?.firstOrNull()?.id)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun executeDownloadCompletesImmediatelyWhenPartMatchesExpectedBytes() {
        val tempDir = Files.createTempDirectory("pack-complete-part").toFile()
        val folder = PackFolder(tempDir)
        folder.make(folder.downloads)
        val payload = ByteArray(512) { (it % 100).toByte() }
        val fileName = "done-20260101.pmtiles"
        folder.partial(fileName).writeBytes(payload)
        val server = MockWebServer()
        server.start()
        try {
            val outcome = PackDownloadWorker.executeDownload(
                client = OkHttpPackDownloader.defaultClient(),
                file = fileName,
                url = server.url("/$fileName").toString(),
                expectedBytes = payload.size.toLong(),
                mobileData = true,
                folder = folder,
                networkCheck = { PackNetwork.ONLINE },
                isCancelled = { false },
                onProgress = { _, _ -> }
            )
            assertTrue("Expected Finished, got $outcome", outcome is PackDownloadOutcome.Finished)
            assertEquals(0, server.requestCount)
            assertTrue(payload.contentEquals((outcome as PackDownloadOutcome.Finished).location.readBytes()))
        } finally {
            server.shutdown()
            tempDir.deleteRecursively()
        }
    }
}
