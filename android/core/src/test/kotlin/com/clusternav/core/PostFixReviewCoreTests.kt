package com.clusternav.core

import com.clusternav.core.car.CarAlertQueue
import com.clusternav.core.car.CarResolvedAlert
import com.clusternav.core.companion.CompanionCrashAlert
import com.clusternav.core.companion.CompanionFeed
import com.clusternav.core.destinations.MapLinkParser
import com.clusternav.core.destinations.MapLinkResult
import com.clusternav.core.domain.ClusterLinkInfo
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.domain.WriteMode
import com.clusternav.core.googlemaps.GoogleMapsNotificationParser
import com.clusternav.core.googlemaps.GoogleMapsParseResult
import com.clusternav.core.googlemaps.RawNavigationNotification
import com.clusternav.core.guidance.DrivingSide
import com.clusternav.core.history.HistoryMetrics
import com.clusternav.core.history.RideHistoryArchive
import com.clusternav.core.history.RideHistoryEntry
import com.clusternav.core.history.RideSummary
import com.clusternav.core.link.BikeLinkLifecycle
import com.clusternav.core.link.ClusterChannel
import com.clusternav.core.link.ClusterWritePump
import com.clusternav.core.link.ClusterWriteTransport
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.routing.GPXFile
import com.clusternav.core.session.RideId
import com.clusternav.core.session.SessionCoordinator
import com.clusternav.core.watch.WatchCrash
import com.clusternav.core.watch.WatchCue
import com.clusternav.core.watch.WatchEvent
import com.clusternav.core.watch.WatchInbox
import com.clusternav.core.watch.WatchMessage
import com.clusternav.core.watch.WatchSnapshot
import com.clusternav.core.watch.WatchTiming
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import kotlin.math.abs
import kotlin.time.Duration.Companion.seconds

class PostFixReviewCoreTests {
    @Test
    fun gpxDenseSlowTrackPreservesIntermediateWaypointsInsteadOfCollapsingToTwoPoints() {
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?><gpx version="1.1"><trk><trkseg>""")
        // 400 points spaced ~2.2 m apart (< 5 m minimum spacing), curved north then east.
        for (i in 0 until 200) {
            val lat = 28.6000 + i * 0.00002
            val lon = 77.2000
            sb.append(String.format(Locale.ROOT, """<trkpt lat="%.6f" lon="%.6f"><ele>%.1f</ele></trkpt>""", lat, lon, 200.0 + i * 0.5))
        }
        for (i in 1..200) {
            val lat = 28.6000 + 199 * 0.00002
            val lon = 77.2000 + i * 0.000025
            sb.append(String.format(Locale.ROOT, """<trkpt lat="%.6f" lon="%.6f"><ele>%.1f</ele></trkpt>""", lat, lon, 300.0 + i * 0.5))
        }
        sb.append("""</trkseg></trk></gpx>""")

        val gpx = GPXFile.parse(sb.toString().toByteArray(Charsets.UTF_8))
        assertTrue(gpx.points.size > 50, "Expected preserved intermediate points, got ${gpx.points.size}")
        assertTrue(gpx.distanceMetres > 800.0, "Expected ~900 m riding distance, got ${gpx.distanceMetres}")
    }

    @Test
    fun gpxOverTwentyThousandPointsAndElevationProfileArePreserved() {
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?><gpx version="1.1"><trk><trkseg>""")
        val total = 22_000
        for (i in 0 until total) {
            // ~12 m apart with a mid-route hill so elevation flattening would show up clearly.
            val lat = 28.5000 + i * 0.00011
            val lon = 77.2000 + if (i % 200 < 100) 0.0 else 0.0005
            val ele = if (i in 10_000..15_000) 1_000.0 else 200.0
            sb.append(String.format(Locale.ROOT, """<trkpt lat="%.6f" lon="%.6f"><ele>%.1f</ele></trkpt>""", lat, lon, ele))
        }
        sb.append("""</trkseg></trk></gpx>""")

        val gpx = GPXFile.parse(sb.toString().toByteArray(Charsets.UTF_8))
        assertTrue(gpx.points.size in 100..GPXFile.MAX_POINTS, "Unexpected point count: ${gpx.points.size}")
        val profile = gpx.elevation
        assertNotNull(profile)
        assertTrue(profile!!.highest >= 950, "Mid-route hill must not flatten out: ${profile.highest}")
        assertTrue(profile.samples.last() <= 250, "Return to 200 m must be preserved: ${profile.samples.last()}")
    }

    @Test
    fun gpxManyTwoPointSegmentsFlattenWithoutOverflow() {
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?><gpx version="1.1"><trk>""")
        for (i in 0 until 10_500) {
            val lat1 = 28.0000 + i * 0.0001
            val lat2 = lat1 + 0.00005
            sb.append(String.format(Locale.ROOT, """<trkseg><trkpt lat="%.6f" lon="77.2000"/><trkpt lat="%.6f" lon="77.2000"/></trkseg>""", lat1, lat2))
        }
        sb.append("""</trk></gpx>""")

        val gpx = GPXFile.parse(sb.toString().toByteArray(Charsets.UTF_8))
        assertTrue(gpx.points.size in 2..GPXFile.MAX_POINTS)
        assertTrue(gpx.distanceMetres > 1_000.0)
    }

    @Test
    fun rideHistoryArchiveKeepsMoreThanOneThousandIdsAndComputesWithoutDoubleCount() {
        var archive = RideHistoryArchive()
        var firstRide: RideSummary? = null
        for (i in 1..1_050) {
            val ride = RideSummary(
                id = RideId(String.format(Locale.ROOT, "ride-%04d", i)),
                startedAtMs = i * 1_000L,
                lastObservedAtMs = i * 1_000L + 120_000L,
                estimatedMetres = 1_000.0,
                activeSeconds = 120.0,
                outcome = RideSummary.Outcome.COMPLETED,
                revision = 1,
                consentEpoch = "epoch-1"
            )
            if (i == 1) firstRide = ride
            archive = archive.adding(ride)
        }
        assertEquals(1_050, archive.rides)
        assertEquals(1_050, archive.ids.size)
        // Re-adding the oldest archived ride must remain idempotent.
        assertEquals(1_050, archive.adding(firstRide!!).rides)
        // Metrics must not double-count retained entries matching the oldest archived id.
        val metrics = HistoryMetrics.computeEntries(listOf(RideHistoryEntry(firstRide.id, firstRide, null)), archive)
        assertEquals(1_050, metrics.rideCount)
        // Removing the oldest archived ride must decrement totals.
        val afterRemove = archive.removing(firstRide)
        assertEquals(1_049, afterRemove.rides)
        assertTrue(abs(afterRemove.metres - 1_049_000.0) < 0.01)
    }

    @Test
    fun mapLinkRejectsAppleDaddrFallbackAndUnwrapsPunctuatedUrls() {
        val appleNamedDaddr = MapLinkParser.parse("https://maps.apple.com/?ll=12.9700,77.5900&daddr=Kempegowda%20Airport")
        assertNull(appleNamedDaddr)

        val cases = listOf(
            "(https://maps.google.com/?q=28.6139,77.2090).",
            "\"https://maps.google.com/?q=28.6139,77.2090\".",
            "<https://maps.google.com/?q=28.6139,77.2090>.",
            "https://maps.google.com/?q=28.6139,77.2090?"
        )
        for (raw in cases) {
            val res = MapLinkParser.parse(raw)
            assertTrue(res is MapLinkResult.Place, "Expected Place for $raw, got $res")
            val place = res as MapLinkResult.Place
            assertEquals(28.6139, place.coordinate.latitude, 1e-4)
            assertEquals(77.2090, place.coordinate.longitude, 1e-4)
        }
    }

    @Test
    fun googleMapsParserPreservesRoadAndManeuverFromMultilineBigText() {
        val notif = RawNavigationNotification(
            packageName = GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE,
            postedAtWallMs = 1_700_000_000_000L,
            isOngoing = true,
            title = "250 m",
            text = "12 min · 4.2 km",
            bigText = "250 m\nTurn right onto MG Road\nThen keep left\n12 min · 4.2 km"
        )
        val res = GoogleMapsNotificationParser.parse(notif, DrivingSide.LEFT, TimeZone.getTimeZone("UTC"))
        assertTrue(res is GoogleMapsParseResult.Turn, "Expected Turn, got $res")
        val turn = (res as GoogleMapsParseResult.Turn).parsed
        assertEquals(Maneuver.TURN_RIGHT, turn.step?.maneuver)
        assertEquals(250, turn.step?.distanceMetres)
        assertEquals("MG Road", turn.step?.roadText)
        assertEquals(4_200, turn.remainingMetres)
    }

    @Test
    fun companionFeedDeliversSafetyAlertsEvenWhenGenerationRegresses() {
        val feed = CompanionFeed()
        val session = SessionId(UUID.randomUUID())
        feed.update(
            session = session,
            generation = RouteGeneration(2),
            snapshot = null,
            eligible = false,
            now = ManualClock().now
        )
        val crash = CompanionCrashAlert(id = UUID.randomUUID(), text = "Possible crash")
        val events = feed.update(
            session = session,
            generation = RouteGeneration(0),
            snapshot = null,
            eligible = false,
            now = ManualClock().now,
            crash = crash
        )
        assertTrue(events.any { it is CompanionFeed.Event.Crash })
    }

    @Test
    fun sessionCoordinatorFlushesReleaseOnLinkReadyAndAfterFinishLinkRelease() {
        val clock = ManualClock()
        val coord = SessionCoordinator(clock)
        val transport = object : ClusterWriteTransport {
            override fun maximumWriteLength(mode: WriteMode): Int = 180
            override val canSendWriteWithoutResponse: Boolean = true
            override fun write(bytes: ByteArray, channel: ClusterChannel, mode: WriteMode): Boolean = true
        }
        val linkInfo = ClusterLinkInfo(
            navigationWriteMode = WriteMode.WITH_RESPONSE,
            statusWriteMode = WriteMode.WITHOUT_RESPONSE,
            maximumWriteLength = 180
        )
        val pump = ClusterWritePump(transport = transport, clock = clock, link = linkInfo)
        coord.linkReady(pump)
        var fired1 = 0
        coord.clearForLinkRelease { fired1 += 1 }
        // Simulate linkReady firing without intervening linkLost.
        coord.linkReady(ClusterWritePump(transport = transport, clock = clock, link = linkInfo))
        assertEquals(1, fired1)

        // Simulate clearForLinkRelease called after finishLinkRelease timed out while linkRelease is still held.
        var fired2 = 0
        coord.clearForLinkRelease { fired2 += 1 }
        clock.advance(5.seconds)
        coord.tick()
        assertEquals(1, fired2)
        var fired3 = 0
        coord.clearForLinkRelease { fired3 += 1 }
        assertEquals(1, fired3)
    }

    @Test
    fun bikeLinkLifecycleResetValidationAllowsRevalidation() {
        val lifecycle = BikeLinkLifecycle()
        val begin = lifecycle.begin("tripper-1")
        assertTrue(lifecycle.validated("tripper-1", begin.epoch))
        assertFalse(lifecycle.validated("tripper-1", begin.epoch))
        lifecycle.resetValidation("tripper-1", begin.epoch)
        assertTrue(lifecycle.validated("tripper-1", begin.epoch))
    }

    @Test
    fun carAlertQueueCanKeepActiveGroupSosDuringEndGuidance() {
        val queue = CarAlertQueue()
        queue.enqueueGroupSOS { "Alex needs help" }
        assertEquals(CarResolvedAlert("Alex needs help", urgent = true, isGroupSOS = true), queue.next())
        queue.endGuidance(keepActiveGroupSOS = true)
        assertNull(queue.next())
    }

    @Test
    fun watchInboxAdmitsSafetyEventWithFiveSecondWatchClockLag() {
        val inbox = WatchInbox()
        val nowMs = 100_000L
        assertFalse(WatchTiming.isFresh(nowMs + 5_000L, nowMs))
        val snap = WatchSnapshot(
            stream = "s",
            revision = 1,
            capturedAtMs = nowMs + 5_000L,
            crash = WatchCrash(id = "c1", deadlineMs = nowMs + 20_000L)
        )
        val cue = inbox.receive(WatchMessage.Event(WatchEvent("e-crash", nowMs + 5_000L, snap, WatchCue.CRASH)), nowMs)
        assertEquals(WatchCue.CRASH, cue)
    }
}
