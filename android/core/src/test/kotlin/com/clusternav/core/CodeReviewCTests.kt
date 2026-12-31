package com.clusternav.core

import com.clusternav.core.companion.CompanionCall
import com.clusternav.core.companion.CompanionCrashAlert
import com.clusternav.core.companion.CompanionFeed
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.destinations.Favourite
import com.clusternav.core.destinations.MapLinkParser
import com.clusternav.core.destinations.MapLinkResult
import com.clusternav.core.destinations.RidePlan
import com.clusternav.core.destinations.RidePlanList
import com.clusternav.core.diagnostics.NotificationCaptureBuffer
import com.clusternav.core.domain.ClusterLinkInfo
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.domain.WriteMode
import com.clusternav.core.garage.FuelEntry
import com.clusternav.core.garage.GarageBike
import com.clusternav.core.googlemaps.GoogleMapsNotificationParser
import com.clusternav.core.googlemaps.GoogleMapsParseResult
import com.clusternav.core.googlemaps.RawNavigationNotification
import com.clusternav.core.googlemaps.TurnIconGlyph
import com.clusternav.core.group.GroupArrivalWatch
import com.clusternav.core.group.GroupMessage
import com.clusternav.core.group.GroupRoster
import com.clusternav.core.guidance.DrivingSide
import com.clusternav.core.guidance.LocationSample
import com.clusternav.core.guidance.ManeuverClassifier
import com.clusternav.core.guidance.PlannedRoute
import com.clusternav.core.guidance.PlannedStep
import com.clusternav.core.guidance.RoutePolyline
import com.clusternav.core.guidance.SpanishInstruction
import com.clusternav.core.guidance.VoicePromptPlanner
import com.clusternav.core.hazards.RoadAlertPlanner
import com.clusternav.core.history.HistoryMetrics
import com.clusternav.core.history.RideAbout
import com.clusternav.core.history.RideHistoryArchive
import com.clusternav.core.history.RideHistoryEntry
import com.clusternav.core.history.RideSummary
import com.clusternav.core.history.RideTrackMetadata
import com.clusternav.core.input.HandlebarButton
import com.clusternav.core.input.HandlebarEvent
import com.clusternav.core.input.HandlebarRecognizer
import com.clusternav.core.link.ClusterChannel
import com.clusternav.core.link.ClusterWritePump
import com.clusternav.core.link.ClusterWriteTransport
import com.clusternav.core.packs.MapPackHeader
import com.clusternav.core.packs.PackCatalogue
import com.clusternav.core.packs.PackCatalogueProblem
import com.clusternav.core.packs.PackCells
import com.clusternav.core.protocol.GeneralStatusEncoder
import com.clusternav.core.protocol.GeneralStatusFields
import com.clusternav.core.protocol.GeneralStatusProfile
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.routing.BlockedRoad
import com.clusternav.core.routing.ForwardRoute
import com.clusternav.core.routing.GPXExport
import com.clusternav.core.routing.GPXFile
import com.clusternav.core.routing.RouteLine
import com.clusternav.core.routing.RouteWaypoint
import com.clusternav.core.session.ClearReason
import com.clusternav.core.session.DashboardDelivery
import com.clusternav.core.session.DashboardIntent
import com.clusternav.core.session.RideHealth
import com.clusternav.core.session.RideHealthEvaluator
import com.clusternav.core.session.RideHealthInput
import com.clusternav.core.session.RideId
import com.clusternav.core.session.SessionCoordinator
import com.clusternav.core.watch.WatchCrash
import com.clusternav.core.watch.WatchCue
import com.clusternav.core.watch.WatchEvent
import com.clusternav.core.watch.WatchHaptic
import com.clusternav.core.watch.WatchInbox
import com.clusternav.core.watch.WatchMessage
import com.clusternav.core.watch.WatchScope
import com.clusternav.core.watch.WatchSnapshot
import com.clusternav.core.watch.haptic
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class CodeReviewCTests {
    private fun coord(lat: Double, lon: Double) = Coordinate.of(lat, lon)!!

    @Test
    fun gpxGuardRejectsUtf16AndDtdAndParsesOffsetTimestamps() {
        val utf16 = "<?xml version=\"1.0\"?><gpx/>".toByteArray(Charsets.UTF_16LE)
        assertThrows(GPXFile.Problem.Unreadable::class.java) { GPXFile.parse(utf16) }
        assertNull(GPXExport.readPlan(utf16))

        val dtd = "<!DOCTYPE gpx [<!ENTITY x \"y\">]><gpx/>".toByteArray(Charsets.UTF_8)
        assertNull(GPXExport.readPlan(dtd))

        val offsetGpx = """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1"><trk><trkseg>
              <trkpt lat="28.6000" lon="77.2000"><time>2026-06-01T10:00:00+05:30</time></trkpt>
              <trkpt lat="28.6010" lon="77.2000"><time>2026-06-01T10:01:00+05:30</time></trkpt>
              <trkpt lat="28.6020" lon="77.2000"><time>2026-06-01T10:02:00+05:30</time></trkpt>
            </trkseg></trk></gpx>
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val parsed = GPXFile.parse(offsetGpx)
        assertEquals(120.0, parsed.recordedSeconds!!, 0.5)
    }

    @Test
    fun mapLinkRejectsStreetAddressAndChecksSchemeAndAppleParams() {
        assertFalse(MapLinkParser.parse("https://maps.google.com/?q=12,+5th+Main+Road") is MapLinkResult.Place)
        val appleDirect = MapLinkParser.parse("https://maps.apple/?ll=28.6139,77.2090")
        assertTrue(appleDirect is MapLinkResult.Place)
        assertNull(MapLinkParser.parse("javascript://maps.app.goo.gl/abc"))
        val trimmed = MapLinkParser.parse("See https://maps.google.com/?q=28.6139,77.2090!")
        assertTrue(trimmed is MapLinkResult.Place)
    }

    @Test
    fun spanishExitWithoutDotAndTurkishLocaleClassifier() {
        assertEquals(2, SpanishInstruction.cues("Toma la 2ª salida hacia Madrid")?.exit)
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals(ManeuverClassifier.Side.LEFT, ManeuverClassifier.cues("TURN LEFT").side)
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun geometryGuardsRejectPolarNaNAndZeroStepLoops() {
        assertNull(coord(90.0, 0.0).moved(100.0, 90.0))
        val line = RoutePolyline.of(listOf(coord(28.6, 77.2), coord(28.61, 77.2)))!!
        assertTrue(line.positions(0.0).isEmpty())
        assertEquals(0.0, line.turnSpan(0.0, 100.0, piece = 0.0), 0.0)
        assertNull(line.project(coord(28.6, 77.2), Double.NaN, 100.0))

        val r1 = PlannedRoute(listOf(PlannedStep(listOf(coord(28.6, 77.2), coord(28.61, 77.2)), "")), Double.NaN)
        val r2 = PlannedRoute(listOf(PlannedStep(listOf(coord(28.6, 77.2), coord(28.61, 77.2)), "")), 100.0)
        assertEquals(1, ForwardRoute.best(listOf(r1, r2), Double.NaN))
        assertFalse(ForwardRoute.turnsBack(r2, Double.NaN))

        val blocked = BlockedRoad.of(listOf(coord(28.6, 77.2), coord(28.601, 77.2)))!!
        assertEquals(1, blocked.samples(Double.NaN, 30.0).size)
        val routeLine = RouteLine.of(listOf(coord(28.6, 77.2), coord(28.605, 77.2)))!!
        assertNull(blocked.endOn(routeLine, Double.NaN))
        assertNull(BlockedRoad.on(routeLine, 0.0, 100.0, Double.NaN))
        assertTrue(blocked.isUsedBy(listOf(coord(28.6, 77.2), coord(28.605, 77.2))))
        assertFalse(blocked.isUsedBy(listOf(coord(10.0, 10.0), coord(10.01, 10.0))))

        val waypoints = RouteWaypoint.along(
            listOf(coord(28.6, 77.2), coord(28.61, 77.2)),
            1110.0,
            listOf(
                Triple(coord(28.605, 77.2), "Fuel stop", "gas"),
                Triple(coord(12.0, 77.0), "Far away", "gas")
            )
        )
        assertEquals(1, waypoints.size)
    }

    @Test
    fun packCatalogueBinarySearchStrictBaseAndHeaderSections() {
        val cells = PackCells.of(listOf(listOf(400, 10, 20), listOf(401, 5, 8)))!!
        assertTrue(cells.contains(coord(400 / 4.0 - 90.0 + 0.1, 15 / 4.0 - 180.0 + 0.1)))
        assertFalse(cells.contains(coord(400 / 4.0 - 90.0 + 0.1, 25 / 4.0 - 180.0 + 0.1)))

        val badBase = """{"schema":1,"generated":"2026-01-01","licence":"ODbL","base":"https://u:p@example.com/","regions":[]}"""
        assertThrows(PackCatalogueProblem.Corrupt::class.java) {
            PackCatalogue.read(badBase.toByteArray(Charsets.UTF_8))
        }

        val badHeader = ByteArray(MapPackHeader.LENGTH)
        "PMTiles".encodeToByteArray().copyInto(badHeader, 0)
        badHeader[7] = 3
        badHeader[97] = 1
        badHeader[98] = 1
        badHeader[99] = 1
        badHeader[8] = 10 // offset 10 < 127 with non-zero length
        badHeader[16] = 5
        assertNull(MapPackHeader.parse(badHeader))
    }

    @Test
    fun ridePlanUniqueIdsAndRideHealthMaxSeverity() {
        val fav = Favourite(label = "Hills", coordinate = coord(28.6, 77.2))
        val p = RidePlan(id = "same-id", name = "Loop", destination = fav)
        val (l1, _) = RidePlanList().add(p)
        val (l2, _) = l1.add(p)
        assertEquals(2, l2.items.map { it.id }.toSet().size)

        val health = RideHealthEvaluator.evaluate(
            RideHealthInput(
                phase = RideHealthInput.Phase.NAVIGATING,
                position = RideHealthInput.Position.Measured(1.seconds, 80.0), // WARNING
                navigationState = NavigationState.Active,
                intent = DashboardIntent.Clear(ClearReason.NoSession),
                route = RideHealthInput.RouteStatus.Failed("No offline map"), // CRITICAL
                link = RideHealthInput.Link.READY,
                delivery = DashboardDelivery.GUIDANCE_SUBMITTED,
                voice = RideHealthInput.Voice.Ok
            )
        )
        assertEquals(RideHealth.Severity.CRITICAL, health.severity)
    }

    @Test
    fun voiceResetsPerSessionCourse360CaptureZeroAndStatusClamp() {
        val planner = VoicePromptPlanner()
        val s1 = NavigationSnapshot(SessionId(), RouteGeneration(1), MonotonicInstant(1.seconds), state = NavigationState.Rerouting)
        val s2 = NavigationSnapshot(SessionId(), RouteGeneration(1), MonotonicInstant(2.seconds), state = NavigationState.Rerouting)
        assertNotNull(planner.next(s1))
        assertNull(planner.next(s1.copy(observedAt = MonotonicInstant(1500.milliseconds))))
        assertNotNull(planner.next(s2))

        val north = LocationSample(coord(28.6, 77.2), 5.0, 1000L, course = 360.0)
        assertEquals(0.0, north.cleanCourse!!, 0.0)

        val zeroCap = NotificationCaptureBuffer(0)
        zeroCap.enabled = true
        zeroCap.record(RawNavigationNotification("pkg", 1L, true), GoogleMapsParseResult.Ignored)
        assertTrue(zeroCap.snapshot().isEmpty())

        val legacy = GeneralStatusEncoder.encode(GeneralStatusProfile.LEGACY_55, GeneralStatusFields(batteryBars = 256, heartbeat = 1))
        assertEquals(7, (legacy[1].toInt() ushr 3) and 0x07)
        val v2 = GeneralStatusEncoder.encode(GeneralStatusProfile.V2_89, GeneralStatusFields(batteryBars = 256, heartbeat = 1))
        assertEquals(3, (v2[1].toInt() ushr 4) and 0x03)
    }

    @Test
    fun roadAlertHistoryGarageAndGroupChecks() {
        val alertPlanner = RoadAlertPlanner<String>(leastLead = 100.0)
        val nanFix = LocationSample(coord(28.6, 77.2), 5.0, 1000L, speed = Double.NaN, course = Double.NaN)
        assertTrue(alertPlanner.check(listOf(RoadAlertPlanner.Candidate("h1", coord(28.601, 77.2))), nanFix, null).isEmpty())

        val id1 = RideId("r1")
        val sum1 = RideSummary(id1, "One", 100L, 200L, 60.0, 1_000.0, RideSummary.Outcome.COMPLETED, 1, "local", RideAbout("x".repeat(80)))
        assertEquals(60, sum1.about!!.cleanTitle!!.length)
        val archive = RideHistoryArchive().adding(sum1).adding(
            sum1.copy(id = RideId("r2"), estimatedMetres = 5_000.0)
        )
        val removed = archive.removing(sum1.copy(id = RideId("r2"), estimatedMetres = 5_000.0), remainingLongestMetres = 1_000.0)
        assertEquals(1_000.0, removed.longestMetres, 0.0)
        val unreadableEntry = RideHistoryEntry(RideId("bad"), null, RideTrackMetadata(RideId("bad"), 0L, endedAtMs = 999_999L, unreadable = true))
        assertEquals(0.0, unreadableEntry.activeSeconds, 0.0)
        assertEquals(0, HistoryMetrics.computeEntries(listOf(unreadableEntry)).rideCount)

        val bike = GarageBike(name = "Test", odometerKm = 100.0, odometerSetAtMs = 1L)
            .addFuel(FuelEntry(dateMs = 1L, odometerKm = 100.0, litres = 5.0, cost = 500.0, isFull = true))!!
            .addFuel(FuelEntry(dateMs = 2L, odometerKm = 200.0, litres = 4.0, cost = 400.0, isFull = true))!!
            .addFuel(FuelEntry(dateMs = 3L, odometerKm = 200.0, litres = 1.0, cost = 100.0, isFull = true))!!
        assertEquals(1, bike.tanks.size)
        assertEquals(5.0, bike.tanks[0].litres, 0.001)

        val watch = GroupArrivalWatch()
        val now = MonotonicInstant(10.seconds)
        val place = GroupArrivalWatch.Place(coord(28.6, 77.2), "meet")
        val riderAt400 = GroupRoster()
        val rId = UUID.randomUUID()
        val msgOk = GroupMessage(rider = rId, sent = 1000L, name = "A", position = GroupMessage.Position(coord(28.6036, 77.2), 500.0, 0.0, 0.0))
        riderAt400.receive(msgOk, 0.seconds, now)
        assertEquals(1, watch.check(riderAt400.riders, listOf(place), now).size)

        val riderTooWide = GroupRoster()
        val rId2 = UUID.randomUUID()
        riderTooWide.receive(
            GroupMessage(rider = rId2, sent = 1000L, name = "B", position = GroupMessage.Position(coord(28.6036, 77.2), 501.0, 0.0, 0.0)),
            0.seconds,
            now
        )
        assertTrue(GroupArrivalWatch().check(riderTooWide.riders, listOf(place), now).isEmpty())

        val roster = GroupRoster()
        val noisy = UUID.randomUUID()
        val quiet = UUID.randomUUID()
        roster.addHazard(GroupMessage.Hazard(UUID.randomUUID(), "pothole", coord(28.6, 77.2), 1.0), "Quiet", quiet, 0.seconds, now)
        repeat(12) {
            roster.addHazard(
                GroupMessage.Hazard(UUID.randomUUID(), "pothole", coord(28.6, 77.2), 1.0),
                "Noisy",
                noisy,
                0.seconds,
                now + it.milliseconds
            )
        }
        assertEquals(GroupRoster.MAX_HAZARDS_PER_RIDER, roster.hazards.count { it.rider == noisy })
        assertEquals(1, roster.hazards.count { it.rider == quiet })
    }

    @Test
    fun googleMapsParserHandlesEdgeFormatsAndGlyphBitboards() {
        val tz = TimeZone.getTimeZone("UTC")
        val res1 = GoogleMapsNotificationParser.parse(
            RawNavigationNotification(
                packageName = GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE,
                postedAtWallMs = 1_700_000_000_000L,
                isOngoing = true,
                title = "\u200E1,200 ft",
                text = "Turn left onto Main St · 200 m",
                subText = "10 min · 10:15 p.m."
            ),
            drivingSide = DrivingSide.LEFT,
            timeZone = tz
        ) as GoogleMapsParseResult.Turn
        assertEquals(Maneuver.TURN_LEFT, res1.parsed.step!!.maneuver)
        assertEquals(366, res1.parsed.step.distanceMetres)

        val res2 = GoogleMapsNotificationParser.parse(
            RawNavigationNotification(
                packageName = GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE,
                postedAtWallMs = 1_700_000_000_000L,
                isOngoing = true,
                bigText = "٢٥٠ m\nTurn right onto Park Ave"
            ),
            drivingSide = DrivingSide.LEFT,
            timeZone = tz
        ) as GoogleMapsParseResult.Turn
        assertEquals(Maneuver.TURN_RIGHT, res2.parsed.step!!.maneuver)
        assertEquals(250, res2.parsed.step.distanceMetres)

        val bits = ByteArray(TurnIconGlyph.BYTE_COUNT)
        bits[0] = 0b0000_1111
        val glyph = TurnIconGlyph.fromBits(bits)!!
        assertEquals(1.0, glyph.iou(glyph), 0.0001)
    }

    @Test
    fun companionFeedWatchInboxSessionCoordinatorPumpAndHandlebar() {
        val feed = CompanionFeed()
        val sos = CompanionCall(UUID.randomUUID(), "SOS")
        val crash = CompanionCrashAlert(UUID.randomUUID(), "Crash")
        val freeEvents = feed.update(
            session = null,
            generation = RouteGeneration(0),
            snapshot = null,
            now = MonotonicInstant(10.seconds),
            eligible = false,
            calls = listOf(sos),
            crash = crash
        )
        assertTrue(freeEvents.any { it is CompanionFeed.Event.GroupSOS })
        assertTrue(freeEvents.any { it is CompanionFeed.Event.Crash })
        val navEvents = feed.update(
            session = SessionId(),
            generation = RouteGeneration(1),
            snapshot = null,
            now = MonotonicInstant(11.seconds),
            eligible = true,
            calls = listOf(sos),
            crash = crash
        )
        assertFalse(navEvents.any { it is CompanionFeed.Event.GroupSOS })
        assertFalse(navEvents.any { it is CompanionFeed.Event.Crash })

        val inbox = WatchInbox()
        val cId = UUID.randomUUID().toString()
        val snap2 = WatchSnapshot("s", revision = 2, capturedAtMs = 1_000L, crash = WatchCrash(cId, null))
        assertNull(inbox.receive(WatchMessage.Snapshot(snap2), nowMs = 10_000L))
        assertEquals(cId, inbox.snapshot!!.displayCrash(nowMs = 10_000L)!!.id)
        val snap1 = WatchSnapshot("s", revision = 1, capturedAtMs = 9_900L, scope = WatchScope("r", 1), crash = WatchCrash(cId, null), guidanceExpiresAtMs = 20_000L)
        assertEquals(WatchCue.CRASH, inbox.receive(WatchMessage.Event(WatchEvent("e1", 10_000L, snap1, WatchCue.CRASH)), nowMs = 10_000L))
        assertNull(inbox.receive(WatchMessage.Event(WatchEvent("e2", 10_000L, snap1, WatchCue.LEFT)), nowMs = 10_000L))
        assertEquals(2L, inbox.snapshot!!.revision)
        assertEquals(WatchHaptic.CRASH, WatchCue.CRASH.haptic(navigationActive = false))

        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val seenNums = mutableListOf<Int>()
        var failNext = true
        val pump = ClusterWritePump(
            transport = object : ClusterWriteTransport {
                override fun maximumWriteLength(mode: WriteMode) = 64
                override val canSendWriteWithoutResponse = true
                override val reportsWithoutResponseCompletion = false
                override fun write(bytes: ByteArray, channel: ClusterChannel, mode: WriteMode): Boolean {
                    if (failNext) {
                        failNext = false
                        return false
                    }
                    seenNums.add(bytes[0].toInt() and 0xFF)
                    return true
                }
            },
            clock = clock,
            link = ClusterLinkInfo(navigationWriteMode = WriteMode.WITHOUT_RESPONSE, statusWriteMode = null, maximumWriteLength = 64),
            unhealthyThreshold = 2,
            numbered = { b, n -> b.copyOf().also { it[0] = n.toByte() } }
        )
        pump.submitNavigation(byteArrayOf(0))
        pump.submitNavigation(byteArrayOf(0))
        failNext = true
        pump.submitNavigation(byteArrayOf(0))
        assertEquals(listOf(0), seenNums)

        coordinator.linkReady(
            ClusterWritePump(
                transport = object : ClusterWriteTransport {
                    override fun maximumWriteLength(mode: WriteMode) = 64
                    override val canSendWriteWithoutResponse = true
                    override fun write(bytes: ByteArray, channel: ClusterChannel, mode: WriteMode) = true
                },
                clock = clock,
                link = ClusterLinkInfo(navigationWriteMode = WriteMode.WITH_RESPONSE, statusWriteMode = null, maximumWriteLength = 64)
            )
        )
        var c1 = false
        var c2 = false
        coordinator.clearForLinkRelease { c1 = true }
        coordinator.clearForLinkRelease { c2 = true }
        coordinator.linkLost()
        assertTrue(c1 && c2)

        val recognizer = HandlebarRecognizer(clock)
        recognizer.handle(HandlebarEvent(HandlebarButton.up, HandlebarEvent.Kind.Down))
        recognizer.cancel(HandlebarButton.up)
        clock.advance(1.seconds)
        assertTrue(recognizer.poll().isEmpty())
    }
}
