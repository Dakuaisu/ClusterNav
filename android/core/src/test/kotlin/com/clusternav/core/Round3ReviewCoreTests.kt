package com.clusternav.core

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.googlemaps.GoogleMapsNotificationParser
import com.clusternav.core.googlemaps.GoogleMapsParseResult
import com.clusternav.core.googlemaps.RawNavigationNotification
import com.clusternav.core.group.GroupInvite
import com.clusternav.core.group.GroupMessage
import com.clusternav.core.group.GroupRoster
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.routing.GPXFile
import com.clusternav.core.watch.WatchCrash
import com.clusternav.core.watch.WatchCue
import com.clusternav.core.watch.WatchEvent
import com.clusternav.core.watch.WatchInbox
import com.clusternav.core.watch.WatchMessage
import com.clusternav.core.watch.WatchScope
import com.clusternav.core.watch.WatchSnapshot
import com.clusternav.core.watch.crashHapticIsCurrent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.math.cos
import kotlin.math.sin
import kotlin.time.Duration.Companion.seconds

class Round3ReviewCoreTests {
    @Test
    fun gpxMultiSegmentWithManyTinySegmentsPreservesCurvedLegGeometry() {
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><gpx version=\"1.1\"><trk><name>Mixed</name>")
        // 500-point curved first leg spanning ~10 km (~20 m spacing).
        sb.append("<trkseg>")
        for (i in 0 until 500) {
            val lat = 12.90 + i * 0.00018
            val lng = 77.50 + 0.01 * sin(i / 25.0)
            sb.append("<trkpt lat=\"").append(lat).append("\" lon=\"").append(lng).append("\"/>")
        }
        sb.append("</trkseg>")
        // 6,000 tiny 2-point segments continuing smoothly within 20 m of each other.
        var lastLat = 12.90 + 499 * 0.00018
        var lastLng = 77.50 + 0.01 * sin(499 / 25.0)
        for (s in 0 until 6_000) {
            val nextLat = lastLat + 0.0001
            val nextLng = lastLng + 0.00005 * cos(s / 10.0)
            sb.append("<trkseg>")
            sb.append("<trkpt lat=\"").append(lastLat).append("\" lon=\"").append(lastLng).append("\"/>")
            sb.append("<trkpt lat=\"").append(nextLat).append("\" lon=\"").append(nextLng).append("\"/>")
            sb.append("</trkseg>")
            lastLat = nextLat
            lastLng = nextLng
        }
        sb.append("</trk></gpx>")

        val parsed = GPXFile.parse(sb.toString().toByteArray(Charsets.UTF_8))
        assertTrue(parsed.points.size in 500..GPXFile.MAX_POINTS, "Expected preserved geometry, got ${parsed.points.size}")
        // Curve points in the first leg should not have collapsed to just 2 endpoints.
        val firstLegPoints = parsed.points.count { it.latitude <= 12.90 + 499 * 0.00018 + 0.00001 }
        assertTrue(firstLegPoints > 50, "Expected curved first leg to retain >50 points, got $firstLegPoints")
    }

    @Test
    fun gpxThinnedPreservesLargePauseGapsWhenMergeable() {
        val segA = (0 until 50).map { Coordinate(12.90 + it * 0.0001, 77.50) }
        val segB = (0 until 50).map { Coordinate(12.9049 + it * 0.0001, 77.50) } // continuous (< 100 m gap)
        val segC = (0 until 50).map { Coordinate(12.95 + it * 0.0001, 77.50) } // > 100 m gap
        val sb = StringBuilder("<gpx version=\"1.1\"><trk>")
        for (seg in listOf(segA, segB, segC)) {
            sb.append("<trkseg>")
            for (pt in seg) sb.append("<trkpt lat=\"${pt.latitude}\" lon=\"${pt.longitude}\"/>")
            sb.append("</trkseg>")
        }
        sb.append("</trk></gpx>")
        val parsed = GPXFile.parse(sb.toString().toByteArray(Charsets.UTF_8))
        assertEquals(1, parsed.gaps.size)
        assertTrue(parsed.longestGapMetres > 100.0)
    }

    @Test
    fun groupMessageRejectsSignedHoldTimeAndRosterRejectsNegativeHoldDuration() {
        val invite = GroupInvite(ByteArray(16) { it.toByte() })
        val msg = GroupMessage(
            v = 1,
            rider = UUID.randomUUID(),
            sent = 1_800_000_000_000L,
            name = "Rider",
            position = GroupMessage.Position(
                at = Coordinate(12.97, 77.59),
                accuracy = 5.0,
                age = 0.0
            )
        )
        val sealed = msg.sealed(invite)
        assertNull(GroupMessage.open("+$sealed", invite, 1_800_000_000.0))
        assertNull(GroupMessage.open("+0 $sealed", invite, 1_800_000_000.0))
        assertNotNull(GroupMessage.open("0 $sealed", invite, 1_800_000_000.0))

        val roster = GroupRoster()
        val events = roster.receive(msg, (-5).seconds, MonotonicInstant(100.seconds))
        assertTrue(events.isEmpty())
        assertTrue(roster.riders.isEmpty())
    }

    @Test
    fun gmapsParserRejectsMiddotManeuverAsSummaryAndParsesBareTwoLineTurn() {
        val mixed = RawNavigationNotification(
            packageName = GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE,
            postedAtWallMs = 1_700_000_000_000L,
            isOngoing = true,
            category = "navigation",
            text = "250 m · Turn right onto MG Road",
            bigText = "250 m · Turn right onto MG Road\n12 min · 4.2 km · 10:15 AM"
        )
        val mixedResult = GoogleMapsNotificationParser.parse(mixed) as GoogleMapsParseResult.Turn
        assertEquals(Maneuver.TURN_RIGHT, mixedResult.parsed.step?.maneuver)
        assertEquals(250, mixedResult.parsed.step?.distanceMetres)
        assertEquals("MG Road", mixedResult.parsed.step?.roadText)
        assertEquals(4_200, mixedResult.parsed.remainingMetres)
        assertEquals(720, mixedResult.parsed.remainingSeconds)

        val twoLine = RawNavigationNotification(
            packageName = GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE,
            postedAtWallMs = 1_700_000_000_000L,
            isOngoing = true,
            category = "navigation",
            title = "180 m",
            text = "Turn left\nMG Road",
            subText = "8 min · 2.5 km · 14:30"
        )
        val twoLineResult = GoogleMapsNotificationParser.parse(twoLine) as GoogleMapsParseResult.Turn
        assertEquals(Maneuver.TURN_LEFT, twoLineResult.parsed.step?.maneuver)
        assertEquals(180, twoLineResult.parsed.step?.distanceMetres)
        assertEquals("MG Road", twoLineResult.parsed.step?.roadText)
        assertEquals(2_500, twoLineResult.parsed.remainingMetres)
        assertEquals(480, twoLineResult.parsed.remainingSeconds)

        val summary24 = RawNavigationNotification(
            packageName = GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE,
            postedAtWallMs = 1_700_000_000_000L,
            isOngoing = true,
            category = "navigation",
            title = "300 m",
            text = "Turn right onto Indiranagar 100 Feet Rd",
            subText = "4.2 km · 14:30"
        )
        val summary24Result = GoogleMapsNotificationParser.parse(summary24) as GoogleMapsParseResult.Turn
        assertEquals(4_200, summary24Result.parsed.remainingMetres)
        assertNotNull(summary24Result.parsed.destinationEtaMs)
    }

    @Test
    fun watchAdmitsLaggingEventsAndBoundsCurrentAndDisplayCrash() {
        val nowMs = 100_000L
        val laggingSnap = WatchSnapshot(
            stream = "s1",
            revision = 1,
            capturedAtMs = nowMs + 8_000L,
            scope = WatchScope("ride-1", 1),
            symbol = "arrow.turn.up.left",
            distance = "200 m",
            guidanceExpiresAtMs = nowMs + 20_000L,
            crash = WatchCrash("inc-1", deadlineMs = nowMs + 30_000L)
        )
        val inbox = WatchInbox()
        assertEquals(
            WatchCue.LEFT,
            inbox.receive(WatchMessage.Event(WatchEvent("e1", nowMs + 8_000L, laggingSnap, WatchCue.LEFT)), nowMs)
        )
        assertEquals(
            WatchCue.CRASH,
            inbox.receive(WatchMessage.Event(WatchEvent("e2", nowMs + 8_000L, laggingSnap.copy(revision = 2), WatchCue.CRASH)), nowMs)
        )
        assertTrue(laggingSnap.crashHapticIsCurrent("inc-1", true, "s1", "s1", "ride-1", nowMs))
        assertFalse(laggingSnap.copy(capturedAtMs = nowMs - 6_000L).crashHapticIsCurrent("inc-1", true, "s1", "s1", "ride-1", nowMs))

        val farFuture = laggingSnap.copy(capturedAtMs = nowMs + 60_000L)
        assertNull(farFuture.displayCrash(nowMs))
        assertNull(farFuture.currentCrash(nowMs))
    }
}
