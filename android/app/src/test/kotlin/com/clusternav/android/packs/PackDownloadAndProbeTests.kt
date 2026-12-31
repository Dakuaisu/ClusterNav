package com.clusternav.android.packs

import android.app.Application
import android.content.pm.ServiceInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.navigation.FakeRoutingPackSource
import com.clusternav.android.navigation.OnDeviceRouter
import com.clusternav.android.navigation.RawRouteEngine
import com.clusternav.android.navigation.RouterState
import com.clusternav.android.ui.settings.OfflineMapsScreen
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.routing.DirectionsQuery
import com.clusternav.core.routing.OnDeviceEngineFailure
import com.clusternav.core.routing.RouteRequestFailure
import com.clusternav.core.routing.RouteResult
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h915dp-xxhdpi")
class PackDownloadAndProbeTests {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun packDownloadWorkerResumesWithRangeAndAtomicallyMovesAndBuildsDataSyncForegroundInfo() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val rootDir = Files.createTempDirectory("pack-dl-").toFile()
        val folder = PackFolder(rootDir)
        val payload = "0123456789abcdefghijklmnopqrstuvwxyz".toByteArray()
        val fileName = "region.pmtiles"
        folder.make(folder.downloads)
        folder.partial(fileName).writeBytes(payload.copyOfRange(0, 10))

        val seenRange = AtomicReference<String?>(null)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/$fileName") { exchange ->
            val range = exchange.requestHeaders.getFirst("Range")
            seenRange.set(range)
            if (range == "bytes=10-") {
                val tail = payload.copyOfRange(10, payload.size)
                exchange.responseHeaders.add("Content-Range", "bytes 10-${payload.size - 1}/${payload.size}")
                exchange.sendResponseHeaders(206, tail.size.toLong())
                exchange.responseBody.use { it.write(tail) }
            } else {
                exchange.sendResponseHeaders(200, payload.size.toLong())
                exchange.responseBody.use { it.write(payload) }
            }
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/$fileName"
            val progressEvents = mutableListOf<Long>()
            val outcome = PackDownloadWorker.executeDownload(
                client = OkHttpPackDownloader.defaultClient(),
                file = fileName,
                url = url,
                expectedBytes = payload.size.toLong(),
                mobileData = false,
                folder = folder,
                networkCheck = { PackNetwork.ONLINE },
                isCancelled = { false },
                onProgress = { received, _ -> progressEvents.add(received) }
            )
            assertTrue("Expected Finished outcome, got $outcome", outcome is PackDownloadOutcome.Finished)
            assertEquals("bytes=10-", seenRange.get())
            val finalFile = folder.download(fileName)
            assertTrue(finalFile.exists())
            assertFalse(folder.partial(fileName).exists())
            assertEquals(payload.toList(), finalFile.readBytes().toList())
            assertTrue(progressEvents.contains(payload.size.toLong()))

            // ForegroundInfo uses DATA_SYNC service type and pack_downloads channel
            val fg = PackDownloadWorker.buildForegroundInfo(app, fileName, 10L, payload.size.toLong())
            assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, fg.foregroundServiceType)
            assertEquals(PackDownloadWorker.CHANNEL_ID, fg.notification.channelId)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun packDownloadWorkerHoldsBackOnMeteredNetworkWhenWifiOnlyAndFailsOn404() {
        val rootDir = Files.createTempDirectory("pack-dl-err-").toFile()
        val folder = PackFolder(rootDir)
        val blocked = PackDownloadWorker.executeDownload(
            client = OkHttpPackDownloader.defaultClient(),
            file = "big.pmtiles",
            url = "http://127.0.0.1:1/big.pmtiles",
            expectedBytes = 100L,
            mobileData = false,
            folder = folder,
            networkCheck = { PackNetwork.EXPENSIVE },
            isCancelled = { false },
            onProgress = { _, _ -> }
        )
        assertEquals(PackDownloadOutcome.Failed(PackTransferFailure.Connection), blocked)

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/gone.pmtiles") { exchange ->
            exchange.sendResponseHeaders(404, -1)
            exchange.close()
        }
        server.start()
        try {
            val gone = PackDownloadWorker.executeDownload(
                client = OkHttpPackDownloader.defaultClient(),
                file = "gone.pmtiles",
                url = "http://127.0.0.1:${server.address.port}/gone.pmtiles",
                expectedBytes = 100L,
                mobileData = true,
                folder = folder,
                networkCheck = { PackNetwork.ONLINE },
                isCancelled = { false },
                onProgress = { _, _ -> }
            )
            assertEquals(PackDownloadOutcome.Failed(PackTransferFailure.Gone), gone)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun onDeviceRouterRejectsFailedProbeClosesEngineAndRecoversAfterTileChange() {
        val dir = Files.createTempDirectory("router-probe-").toFile()
        val tiles = com.clusternav.android.navigation.FakeRawRouteEngine.sampleTiles(File(dir, "tiles"))
        val scope = TestScope(StandardTestDispatcher())
        val closedCount = AtomicInteger(0)
        val failProbe = AtomicInteger(1)
        val engine = object : RawRouteEngine {
            override fun open(tileDirectory: File, cacheBytes: Long) {}
            override fun close() { closedCount.incrementAndGet() }
            override fun route(requestJson: String): String {
                if (failProbe.get() > 0) throw OnDeviceEngineFailure.Engine(171, "bad tiles")
                return com.clusternav.android.navigation.FakeRawRouteEngine().route(requestJson)
            }
        }
        val router = OnDeviceRouter(FakeRoutingPackSource(tiles), engine, scope)
        assertEquals(RouterState.Idle, router.state.value)

        val query = DirectionsQuery(Coordinate.of(28.60, 77.20)!!, Coordinate.of(28.62, 77.22)!!)
        val firstLatch = CountDownLatch(1)
        var firstResult: RouteResult<*>? = null
        router.route(query) {
            firstResult = it
            firstLatch.countDown()
        }
        val deadline = System.currentTimeMillis() + 5_000L
        while (firstLatch.count > 0 && System.currentTimeMillis() < deadline) {
            scope.testScheduler.runCurrent()
            Thread.sleep(10)
        }
        scope.testScheduler.runCurrent()
        assertTrue("Probe failure must reject route", firstResult is RouteResult.Failure)
        assertTrue("RouterState must be Broken", router.state.value is RouterState.Broken)
        assertEquals(171, (router.state.value as RouterState.Broken).code)
        assertTrue("Engine must be closed after failed probe", closedCount.get() >= 1)
        assertFalse(router.canAnswer)

        // Changing routing tiles resets state to Idle and allows routing again once tiles are valid
        failProbe.set(0)
        val changeLatch = CountDownLatch(1)
        router.changeRoutingTiles(change = {}, done = { changeLatch.countDown() })
        val d2 = System.currentTimeMillis() + 5_000L
        while (changeLatch.count > 0 && System.currentTimeMillis() < d2) {
            scope.testScheduler.runCurrent()
            Thread.sleep(10)
        }
        scope.testScheduler.runCurrent()
        assertEquals(RouterState.Idle, router.state.value)
        assertTrue(router.canAnswer)

        // OfflineMapsScreen surfaces RouterState.Broken clearly
        val packs = OfflinePackStore(File(dir, "packs"), catalogueAddress = null, scope = scope)
        val brokenEngine = object : RawRouteEngine {
            override fun open(tileDirectory: File, cacheBytes: Long) {}
            override fun close() {}
            override fun route(requestJson: String): String = throw OnDeviceEngineFailure.Engine(442, "corrupt")
        }
        val brokenRouter = OnDeviceRouter(FakeRoutingPackSource(tiles), brokenEngine, scope)
        val bLatch = CountDownLatch(1)
        brokenRouter.route(query) { bLatch.countDown() }
        val d3 = System.currentTimeMillis() + 5_000L
        while (bLatch.count > 0 && System.currentTimeMillis() < d3) {
            scope.testScheduler.runCurrent()
            Thread.sleep(10)
        }
        scope.testScheduler.runCurrent()

        composeRule.setContent {
            OfflineMapsScreen(store = packs, router = brokenRouter, onBack = {})
        }
        composeRule.onNodeWithText("Offline routing failed its self-check (error 442). Remove and re-download the region.").assertIsDisplayed()
    }

    @Test
    fun routingProbeRunsImmediatelyWhenRoutingPackIsInstalledAfterRestart() {
        val dir = Files.createTempDirectory("pack-probe-install-").toFile()
        val scope = TestScope(StandardTestDispatcher())
        val folder = PackFolder(dir)
        val buildId = "b-2026-1"
        val tileDir = folder.tiles(buildId).apply { mkdirs() }
        File(tileDir, "0.gph").writeBytes(byteArrayOf(1, 2, 3))
        val listFile = folder.list("in-uk", buildId)
        listFile.parentFile?.mkdirs()
        listFile.writeText("0.gph\t3\n")

        val region = com.clusternav.core.packs.PackRegion(
            id = "in-uk",
            name = "Uttarakhand",
            group = "India",
            cells = com.clusternav.core.packs.PackCells(listOf(listOf(474, 1028, 1029))),
            routing = com.clusternav.core.packs.RoutingPart(
                file = "in-uk-routing.tar",
                bytes = 3L,
                sha256 = "abc",
                tiles = 1,
                probe = com.clusternav.core.packs.RoutingPart.Probe(
                    from = com.clusternav.core.packs.RoutingPart.Place(28.60, 77.20),
                    to = com.clusternav.core.packs.RoutingPart.Place(28.62, 77.22)
                )
            )
        )
        val routingBuild = com.clusternav.core.packs.RoutingBuild(buildId, "3.9", "2026-12")
        val pending = PackManifest.Pending(
            source = region,
            part = PackManifest.Part.ROUTING,
            routing = routingBuild,
            address = "https://example.invalid/in-uk-routing.tar",
            mobileData = false,
            isVerified = true
        )
        val manifest = PackManifest(pending = listOf(pending), routing = routingBuild)
        val json = kotlinx.serialization.json.Json { encodeDefaults = true }
        File(folder.root, "manifest.json").writeText(json.encodeToString(PackManifest.serializer(), manifest))

        var openCalls = 0
        val engine = object : RawRouteEngine {
            override fun open(tileDirectory: File, cacheBytes: Long) { openCalls += 1 }
            override fun close() {}
            override fun route(requestJson: String): String = com.clusternav.android.navigation.FakeRawRouteEngine().route(requestJson)
        }
        val packs = OfflinePackStore(dir, catalogueAddress = null, scope = scope)
        val router = OnDeviceRouter(packs, engine, scope)
        packs.changeRoutingTiles = { change, done -> router.changeRoutingTiles(change, done) }
        packs.onRoutingInstalled = { router.warmUp() }
        packs.start()
        val deadline = System.currentTimeMillis() + 5_000L
        while (router.state.value != RouterState.Ready && System.currentTimeMillis() < deadline) {
            scope.testScheduler.runCurrent()
            Thread.sleep(15)
        }
        assertTrue("Expected routing probe to open tiles and transition to Ready on install, got ${router.state.value}, openCalls=$openCalls", router.state.value == RouterState.Ready)
        dir.deleteRecursively()
    }

    @Test
    fun offlinePackStoreReattachesMissingPendingDownloadsOnStart() {
        val dir = Files.createTempDirectory("pack-reattach-").toFile()
        val scope = TestScope(StandardTestDispatcher())
        val folder = PackFolder(dir)
        val region = com.clusternav.core.packs.PackRegion(
            id = "in-ncr",
            name = "Delhi NCR",
            group = "India",
            cells = com.clusternav.core.packs.PackCells(listOf(listOf(474, 1028, 1029))),
            map = com.clusternav.core.packs.MapPart(
                build = "m1",
                minZoom = 0,
                maxZoom = 14,
                file = "in-ncr.pmtiles",
                bytes = 128L,
                sha256 = "abc"
            )
        )
        val pending = PackManifest.Pending(
            source = region,
            part = PackManifest.Part.MAP,
            address = "https://example.invalid/in-ncr.pmtiles",
            mobileData = false
        )
        val manifest = PackManifest(pending = listOf(pending))
        folder.make(folder.root)
        File(folder.root, "manifest.json").writeText(
            kotlinx.serialization.json.Json { encodeDefaults = true }.encodeToString(PackManifest.serializer(), manifest)
        )

        val reattached = mutableListOf<String>()
        val fakeTransfers = object : PackTransfers {
            override var onProgress: ((String, Long, Long) -> Unit)? = null
            override var onFinished: ((String, File) -> Unit)? = null
            override var onFailed: ((String, PackTransferFailure) -> Unit)? = null
            override var onReattached: ((String) -> Unit)? = null
            override fun start(file: String, url: String, expectedBytes: Long, mobileData: Boolean, folder: PackFolder) {}
            override fun stop(file: String, folder: PackFolder, onStopped: (Long) -> Unit) = onStopped(0L)
            override fun running(): List<String> = emptyList()
            override fun reattach(pending: List<PackManifest.Pending>, folder: PackFolder) {
                reattached.addAll(pending.map { it.file })
                pending.forEach { onReattached?.invoke(it.file) }
            }
        }
        val store = OfflinePackStore(dir, catalogueAddress = null, transfers = fakeTransfers, scope = scope)
        store.start()
        val deadline = System.currentTimeMillis() + 3_000L
        while (reattached.isEmpty() && System.currentTimeMillis() < deadline) {
            scope.testScheduler.runCurrent()
            Thread.sleep(15)
        }
        scope.testScheduler.runCurrent()
        assertEquals(listOf("in-ncr.pmtiles"), reattached)
        assertTrue("Reattached download must show Downloading before progress arrives, got ${store.statusOf("in-ncr")}", store.statusOf("in-ncr") is PackStatus.Downloading)
        dir.deleteRecursively()
    }

    @Test
    fun secondRegionOnSameBuildProbesEveryInstalledRegionAndFailsIfSecondIsBroken() {
        val dir = Files.createTempDirectory("pack-multi-probe-").toFile()
        val scope = TestScope(StandardTestDispatcher())
        val folder = PackFolder(dir)
        val buildId = "b-2026-2"
        folder.tiles(buildId).mkdirs()
        val r1 = PackManifest.Region(
            id = "in-ncr",
            name = "Delhi NCR",
            group = "India",
            cells = com.clusternav.core.packs.PackCells(listOf(listOf(474, 1028, 1029))),
            routing = PackManifest.RoutingInfo(
                bytes = 10L, tiles = 1, largestTile = 10L,
                probe = com.clusternav.core.packs.RoutingPart.Probe(
                    from = com.clusternav.core.packs.RoutingPart.Place(28.60, 77.20),
                    to = com.clusternav.core.packs.RoutingPart.Place(28.62, 77.22)
                )
            )
        )
        val r2 = PackManifest.Region(
            id = "in-uk",
            name = "Uttarakhand",
            group = "India",
            cells = com.clusternav.core.packs.PackCells(listOf(listOf(475, 1030, 1031))),
            routing = PackManifest.RoutingInfo(
                bytes = 10L, tiles = 1, largestTile = 10L,
                probe = com.clusternav.core.packs.RoutingPart.Probe(
                    from = com.clusternav.core.packs.RoutingPart.Place(30.31, 78.03),
                    to = com.clusternav.core.packs.RoutingPart.Place(30.35, 78.06)
                )
            )
        )
        val routingBuild = com.clusternav.core.packs.RoutingBuild(buildId, "3.9", "2026-12")
        val manifestFile = File(folder.root, "manifest.json")
        folder.make(folder.root)
        val json = kotlinx.serialization.json.Json { encodeDefaults = true }
        manifestFile.writeText(
            json.encodeToString(PackManifest.serializer(), PackManifest(regions = listOf(r1), routing = routingBuild))
        )

        val probedRequests = mutableListOf<String>()
        var failUttarakhand = false
        val engine = object : RawRouteEngine {
            override fun open(tileDirectory: File, cacheBytes: Long) {}
            override fun close() {}
            override fun route(requestJson: String): String {
                probedRequests.add(requestJson)
                if (failUttarakhand && requestJson.contains("30.31")) {
                    throw OnDeviceEngineFailure.Engine(171, "uk broken")
                }
                return com.clusternav.android.navigation.FakeRawRouteEngine().route(requestJson)
            }
        }
        val store = OfflinePackStore(dir, catalogueAddress = null, scope = scope)
        val router = OnDeviceRouter(store, engine, scope)
        assertEquals(1, store.routingTiles!!.probes.size)
        router.warmUp()
        val d1 = System.currentTimeMillis() + 3_000L
        while (router.state.value != RouterState.Ready && System.currentTimeMillis() < d1) {
            Thread.sleep(15)
        }
        assertEquals(RouterState.Ready, router.state.value)

        // Now install second region on same build where second region probe fails
        failUttarakhand = true
        probedRequests.clear()
        val pending2 = PackManifest.Pending(
            source = com.clusternav.core.packs.PackRegion(
                id = r2.id, name = r2.name, group = r2.group, cells = r2.cells,
                routing = com.clusternav.core.packs.RoutingPart(
                    file = "in-uk-routing.tar", bytes = 10L, sha256 = "abc", tiles = 1, probe = r2.routing!!.probe
                )
            ),
            part = PackManifest.Part.ROUTING,
            routing = routingBuild,
            address = "https://example.invalid/in-uk-routing.tar",
            mobileData = false,
            isVerified = true
        )
        File(folder.tiles(buildId), "1.gph").writeBytes(byteArrayOf(1, 2, 3))
        folder.list("in-uk", buildId).apply { parentFile?.mkdirs(); writeText("1.gph\t3\n") }
        manifestFile.writeText(
            json.encodeToString(PackManifest.serializer(), PackManifest(regions = listOf(r1), pending = listOf(pending2), routing = routingBuild))
        )
        val store2 = OfflinePackStore(dir, catalogueAddress = null, scope = scope)
        val router2 = OnDeviceRouter(store2, engine, scope)
        store2.changeRoutingTiles = { change, done -> router2.changeRoutingTiles(change, done) }
        store2.onRoutingInstalled = { router2.warmUp() }
        store2.start()
        val d2 = System.currentTimeMillis() + 5_000L
        while (router2.state.value !is RouterState.Broken && System.currentTimeMillis() < d2) {
            scope.testScheduler.runCurrent()
            Thread.sleep(15)
        }
        assertEquals(2, store2.routingTiles!!.probes.size)
        assertTrue("Second region probe failure must mark router Broken, got ${router2.state.value}", router2.state.value is RouterState.Broken)
        assertTrue("Both regions must have been probed", probedRequests.any { it.contains("28.6") } && probedRequests.any { it.contains("30.31") })
        dir.deleteRecursively()
    }

    @Test
    fun packDownloadWorkerMapsFgsTimeoutToFailureAndEncodesTimeLimit() {
        val timeoutResult = PackDownloadWorker.resultForOutcome(PackDownloadOutcome.Cancelled, isFgsTimeout = true)
        assertTrue("FGS timeout must return Result.failure, got $timeoutResult", timeoutResult is androidx.work.ListenableWorker.Result.Failure)
        val failureData = (timeoutResult as androidx.work.ListenableWorker.Result.Failure).outputData
        assertEquals("timelimit", failureData.getString(PackDownloadWorker.KEY_FAILURE))
        assertEquals(PackTransferFailure.TimeLimit, OkHttpPackDownloader.decodeFailure("timelimit"))

        val cancelResult = PackDownloadWorker.resultForOutcome(PackDownloadOutcome.Cancelled, isFgsTimeout = false)
        assertTrue("Ordinary cancellation should retry, got $cancelResult", cancelResult is androidx.work.ListenableWorker.Result.Retry)
    }

    @Test
    fun packDownloaderSelectsActiveWorkOverStaleTerminalAndRecognizesFgsTimeoutEnqueued() {
        val failedId = java.util.UUID.randomUUID()
        val activeId = java.util.UUID.randomUUID()
        val staleFailed = androidx.work.WorkInfo(
            id = failedId,
            state = androidx.work.WorkInfo.State.FAILED,
            tags = emptySet(),
            outputData = androidx.work.Data.EMPTY,
            progress = androidx.work.Data.EMPTY,
            runAttemptCount = 1,
            generation = 0,
            stopReason = androidx.work.WorkInfo.STOP_REASON_NOT_STOPPED
        )
        val runningInfo = androidx.work.WorkInfo(
            id = activeId,
            state = androidx.work.WorkInfo.State.ENQUEUED,
            tags = emptySet(),
            outputData = androidx.work.Data.EMPTY,
            progress = androidx.work.Data.EMPTY,
            runAttemptCount = 1,
            generation = 1,
            stopReason = -128
        )
        val chosen = OkHttpPackDownloader.selectBestWorkInfo(listOf(staleFailed, runningInfo))
        assertEquals(activeId, chosen?.id)
        assertTrue(OkHttpPackDownloader.isForegroundTimeoutStopReason(-128))
        assertTrue(OkHttpPackDownloader.isForegroundTimeoutStopReason(androidx.work.WorkInfo.STOP_REASON_FOREGROUND_SERVICE_TIMEOUT))
    }
}
