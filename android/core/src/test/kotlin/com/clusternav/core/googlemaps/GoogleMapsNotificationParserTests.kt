package com.clusternav.core.googlemaps

import com.clusternav.core.domain.ManualClock
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.guidance.DrivingSide
import com.clusternav.core.protocol.ClusterIcon
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.protocol.RoundaboutDirection
import com.clusternav.core.session.ClearReason
import com.clusternav.core.session.DashboardIntent
import com.clusternav.core.session.SessionConfiguration
import com.clusternav.core.session.SessionCoordinator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.TimeZone
import kotlin.time.Duration.Companion.seconds

class GoogleMapsNotificationParserTests {
    private val ist = TimeZone.getTimeZone("Asia/Kolkata")
    private val baseMs = 1_767_000_000_000L

    private fun maps(
        title: String? = null,
        text: String? = null,
        subText: String? = null,
        bigText: String? = null,
        ongoing: Boolean = true,
        pkg: String = GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE
    ) = RawNavigationNotification(
        packageName = pkg,
        postedAtWallMs = baseMs,
        isOngoing = ongoing,
        title = title,
        text = text,
        subText = subText,
        bigText = bigText
    )

    @Test
    fun ignoresOtherAppsAndNonOngoingOrNonNavigationMapsNotifications() {
        assertEquals(
            GoogleMapsParseResult.Ignored,
            GoogleMapsNotificationParser.parse(maps(title = "250 m", text = "Turn left", pkg = "com.example.chat"))
        )
        assertEquals(
            GoogleMapsParseResult.Ignored,
            GoogleMapsNotificationParser.parse(maps(title = "Review your visit", ongoing = false))
        )
        assertEquals(
            GoogleMapsParseResult.Ignored,
            GoogleMapsNotificationParser.parse(maps(title = "Downloading offline map", text = "Delhi NCR · 45%", ongoing = true))
        )
        assertEquals(
            GoogleMapsParseResult.Ignored,
            GoogleMapsNotificationParser.parse(maps(title = "Sharing your location", text = "With 1 person", ongoing = true))
        )
    }

    @Test
    fun parsesStandardEnglishTurnWithSummaryAndEta() {
        val result = GoogleMapsNotificationParser.parse(
            maps(
                title = "250 m",
                text = "Turn right onto MG Road",
                subText = "12 min · 4.2 km · 10:15 AM"
            ),
            drivingSide = DrivingSide.LEFT,
            timeZone = ist
        ) as GoogleMapsParseResult.Turn
        assertEquals(NavigationState.Active, result.parsed.state)
        assertEquals(Maneuver.TURN_RIGHT, result.parsed.step?.maneuver)
        assertEquals(250, result.parsed.step?.distanceMetres)
        assertEquals("MG Road", result.parsed.step?.roadText)
        assertEquals(4_200, result.parsed.remainingMetres)
        assertEquals(720, result.parsed.remainingSeconds)
        assertNotNull(result.parsed.destinationEtaMs)
    }

    @Test
    fun convertsImperialDistancesAccurately() {
        val feet = GoogleMapsNotificationParser.parse(
            maps(title = "500 ft", text = "Turn left onto Main St")
        ) as GoogleMapsParseResult.Turn
        assertEquals(152, feet.parsed.step?.distanceMetres)

        val miles = GoogleMapsNotificationParser.parse(
            maps(title = "1.5 mi", text = "Keep right toward I-90")
        ) as GoogleMapsParseResult.Turn
        assertEquals(2_414, miles.parsed.step?.distanceMetres)
        assertEquals(Maneuver.KEEP_RIGHT, miles.parsed.step?.maneuver)
    }

    @Test
    fun handlesRoundaboutsAccordingToDrivingSideAndSuppressesUnknownDirection() {
        val cw = GoogleMapsNotificationParser.parse(
            maps(title = "180 m", text = "At the roundabout, take the 2nd exit and go straight onto Ring Rd"),
            drivingSide = DrivingSide.LEFT
        ) as GoogleMapsParseResult.Turn
        assertEquals(Maneuver.ROUNDABOUT_CLOCKWISE, cw.parsed.step?.maneuver)
        assertEquals(2, cw.parsed.step?.roundaboutExit)
        assertEquals(RoundaboutDirection.STRAIGHT, cw.parsed.step?.roundaboutDirection)

        val ccwNoDir = GoogleMapsNotificationParser.parse(
            maps(title = "180 m", text = "At the roundabout, take the third exit onto Avenue B"),
            drivingSide = DrivingSide.RIGHT
        ) as GoogleMapsParseResult.Turn
        assertEquals(Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE, ccwNoDir.parsed.step?.maneuver)
        assertEquals(3, ccwNoDir.parsed.step?.roundaboutExit)
        assertNull(ccwNoDir.parsed.step?.roundaboutDirection)
    }

    @Test
    fun handlesAllManeuverVariantsArrivalAndRerouting() {
        val reroute = GoogleMapsNotificationParser.parse(maps(title = "Rerouting…")) as GoogleMapsParseResult.Turn
        assertEquals(NavigationState.Rerouting, reroute.parsed.state)

        val arrived = GoogleMapsNotificationParser.parse(maps(title = "You have arrived", text = "Cubbon Park")) as GoogleMapsParseResult.Turn
        assertEquals(NavigationState.Arrived, arrived.parsed.state)
        assertEquals(Maneuver.ARRIVAL, arrived.parsed.step?.maneuver)

        val sharpLeft = GoogleMapsNotificationParser.parse(maps(title = "90 m", text = "Sharp left onto Hill Rd")) as GoogleMapsParseResult.Turn
        assertEquals(Maneuver.SHARP_LEFT, sharpLeft.parsed.step?.maneuver)

        val slightRight = GoogleMapsNotificationParser.parse(maps(title = "In 300 m, slight right onto NH 44")) as GoogleMapsParseResult.Turn
        assertEquals(Maneuver.SLIGHT_RIGHT, slightRight.parsed.step?.maneuver)
        assertEquals(300, slightRight.parsed.step?.distanceMetres)

        val uTurn = GoogleMapsNotificationParser.parse(maps(title = "100 m", text = "Make a U-turn"), drivingSide = DrivingSide.LEFT) as GoogleMapsParseResult.Turn
        assertEquals(Maneuver.U_TURN_RIGHT, uTurn.parsed.step?.maneuver)
    }

    @Test
    fun unrecognizedOrIncompleteNotificationClearsInsteadOfGuessing() {
        assertEquals(
            GoogleMapsParseResult.Ignored,
            GoogleMapsNotificationParser.parse(maps())
        )
        assertEquals(
            GoogleMapsParseResult.Clear(GoogleMapsClearCause.MISSING_DISTANCE),
            GoogleMapsNotificationParser.parse(
                maps(text = "Turn left onto MG Road").copy(category = "navigation")
            )
        )
        assertEquals(
            GoogleMapsParseResult.Clear(GoogleMapsClearCause.UNRECOGNIZED_MANEUVER),
            GoogleMapsNotificationParser.parse(maps(title = "250 m", text = "Watch for debris ahead"))
        )
    }

    @Test
    fun destinationAheadAtDistanceIsActiveNotArrived() {
        val ahead = GoogleMapsNotificationParser.parse(
            maps(
                title = "200 m",
                text = "Destination will be on the left",
                subText = "1 min · 200 m · 11:55 ETA"
            )
        ) as GoogleMapsParseResult.Turn
        assertEquals(NavigationState.Active, ahead.parsed.state)
        assertEquals(Maneuver.ARRIVAL, ahead.parsed.step?.maneuver)
        assertEquals(200, ahead.parsed.step?.distanceMetres)

        val atZero = GoogleMapsNotificationParser.parse(
            maps(title = "0 m", text = "Destination will be on the left")
        ) as GoogleMapsParseResult.Turn
        assertEquals(NavigationState.Arrived, atZero.parsed.state)
    }

    @Test
    fun stripsSecondaryThenClauseAndRoadNameAndNeverGuessesSideOrSubstrings() {
        val thenClause = GoogleMapsNotificationParser.parse(
            maps(title = "300 m", text = "Continue straight, then turn left onto Park Rd")
        ) as GoogleMapsParseResult.Turn
        assertEquals(Maneuver.STRAIGHT, thenClause.parsed.step?.maneuver)

        val exitTowardLeftRoad = GoogleMapsNotificationParser.parse(
            maps(title = "400 m", text = "Exit toward Left Bank Road")
        )
        assertEquals(GoogleMapsParseResult.Clear(GoogleMapsClearCause.UNRECOGNIZED_MANEUVER), exitTowardLeftRoad)

        val takeExitNoSide = GoogleMapsNotificationParser.parse(
            maps(title = "400 m", text = "Take the exit")
        )
        assertEquals(GoogleMapsParseResult.Clear(GoogleMapsClearCause.UNRECOGNIZED_MANEUVER), takeExitNoSide)

        val roadContainsTurnWord = GoogleMapsNotificationParser.parse(
            maps(title = "150 m", text = "Continue straight toward Turn Right Lane")
        ) as GoogleMapsParseResult.Turn
        assertEquals(Maneuver.STRAIGHT, roadContainsTurnWord.parsed.step?.maneuver)
        assertEquals("Turn Right Lane", roadContainsTurnWord.parsed.step?.roadText)

        val wordBoundary = GoogleMapsNotificationParser.parse(
            maps(title = "150 m", text = "Alright ahead")
        )
        assertEquals(GoogleMapsParseResult.Clear(GoogleMapsClearCause.UNRECOGNIZED_MANEUVER), wordBoundary)
    }

    @Test
    fun feedsSessionCoordinatorAndClearsWhenStaleOrUnrecognized() {
        val clock = ManualClock(initialWallMs = baseMs)
        val coordinator = SessionCoordinator(clock, SessionConfiguration(freshness = 5.seconds, timeZone = ist))
        val session = SessionId()
        coordinator.beginSession(session)

        val turn = GoogleMapsNotificationParser.parse(
            maps(title = "80 m", text = "Turn left onto Brigade Rd", subText = "10 min · 3.1 km · 14:30")
        ) as GoogleMapsParseResult.Turn
        coordinator.receive(turn.parsed.toSnapshot(session, RouteGeneration(0), clock.now, clock.now))
        val guidance = coordinator.intent as DashboardIntent.Guidance
        assertEquals(ClusterIcon.TURN_LEFT + ClusterIcon.BLINK_OFFSET, guidance.fields.icon)

        clock.advanceSeconds(5)
        coordinator.tick()
        assertEquals(DashboardIntent.Clear(ClearReason.Stale), coordinator.intent)

        coordinator.endSession()
        assertTrue(coordinator.intent is DashboardIntent.Clear)
    }

    @Test
    fun compassHeadInstructionsDoNotBecomeStraightArrows() {
        val departure = RawNavigationNotification(
            packageName = GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE,
            postedAtWallMs = baseMs,
            isOngoing = true,
            title = "",
            text = "Head southwest",
            subText = "48 min · 32\u00A0km · 11:35\u202Fpm ETA",
            category = "navigation"
        )
        assertEquals(
            GoogleMapsParseResult.Clear(GoogleMapsClearCause.MISSING_DISTANCE),
            GoogleMapsNotificationParser.parse(departure, DrivingSide.LEFT, ist)
        )

        for (phrase in listOf("Head southwest on MG Road", "Head north", "Head northeast", "Head east", "Head toward City Centre")) {
            assertEquals(
                GoogleMapsParseResult.Clear(GoogleMapsClearCause.UNRECOGNIZED_MANEUVER),
                GoogleMapsNotificationParser.parse(maps(title = "200 m", text = phrase), DrivingSide.LEFT, ist),
                "Expected no straight arrow for '$phrase'"
            )
        }

        // Still verify NBSP/narrow-NBSP summary parsing on a genuine turn notification.
        val validTurn = departure.copy(title = "50\u00A0m", text = "Turn right onto MG Road")
        val parsed = GoogleMapsNotificationParser.parse(validTurn, DrivingSide.LEFT, ist) as GoogleMapsParseResult.Turn
        assertEquals(Maneuver.TURN_RIGHT, parsed.parsed.step?.maneuver)
        assertEquals(50, parsed.parsed.step?.distanceMetres)
        assertEquals(32_000, parsed.parsed.remainingMetres)
        assertEquals(2_880, parsed.parsed.remainingSeconds)
    }

    @Test
    fun roadNamesNeverBecomeArrowsWithoutInstructionSentence() {
        val roadNames = listOf(
            "Right Bank Rd",
            "Left Hand Ln",
            "Old Ferry Rd",
            "Straight Mile Rd",
            "Continue St",
            "Merge Point Rd",
            "Roundabout Way",
            "Sharp Left Ln",
            "Slight Right Dr",
            "Keep Clear Ave",
            "Keep Left Blvd",
            "U-Turn Plaza",
            "Fork Creek Rd",
            "Exit Plaza",
            "Stay On Rd"
        )
        for (road in roadNames) {
            assertEquals(
                GoogleMapsParseResult.Clear(GoogleMapsClearCause.UNRECOGNIZED_MANEUVER),
                GoogleMapsNotificationParser.parse(maps(title = "300 m", text = road), DrivingSide.LEFT, ist),
                "Expected road name '$road' not to become a maneuver"
            )
        }

        // With a turn icon present, the icon decides the maneuver and the road name is preserved.
        val sampleBits = ByteArray(TurnIconGlyph.BYTE_COUNT) { if (it % 5 == 0) 0x18 else 0x00 }
        val icon = TurnIconGlyph.fromBits(sampleBits)!!
        val matcher = TurnIconMatcher.withUserTemplates(
            listOf(TurnIconTemplate(icon.hash, icon.toHexBits(), TurnIconLabel(Maneuver.TURN_LEFT), createdAtMs = 1L))
        )
        val iconDecided = GoogleMapsNotificationParser.parse(
            maps(title = "300 m", text = "Right Bank Rd").copy(iconGlyph = icon),
            DrivingSide.LEFT,
            ist,
            iconMatcher = matcher
        ) as GoogleMapsParseResult.Turn
        assertEquals(Maneuver.TURN_LEFT, iconDecided.parsed.step?.maneuver)
        assertEquals("Right Bank Rd", iconDecided.parsed.step?.roadText)

        // Genuine instruction sentences still classify.
        val valid = listOf(
            "Turn left onto Right Bank Rd" to Maneuver.TURN_LEFT,
            "Turn right" to Maneuver.TURN_RIGHT,
            "Sharp left onto Hill Rd" to Maneuver.SHARP_LEFT,
            "Slight right onto NH 44" to Maneuver.SLIGHT_RIGHT,
            "Bear left onto Old Ferry Rd" to Maneuver.SLIGHT_LEFT,
            "Keep left onto A1" to Maneuver.KEEP_LEFT,
            "Stay right" to Maneuver.KEEP_RIGHT,
            "Merge onto M1" to Maneuver.MERGE,
            "Merge right onto M1" to Maneuver.MERGE,
            "Continue straight" to Maneuver.STRAIGHT,
            "Continue onto Ring Rd" to Maneuver.STRAIGHT,
            "Go straight" to Maneuver.STRAIGHT,
            "Stay on Ring Rd" to Maneuver.STRAIGHT,
            "Take the exit on the left" to Maneuver.RAMP_LEFT,
            "Take the ramp on the right" to Maneuver.RAMP_RIGHT,
            "Exit left onto Ramp" to Maneuver.RAMP_LEFT,
            "Take the fork on the right" to Maneuver.FORK_RIGHT,
            "Make a U-turn" to Maneuver.U_TURN_RIGHT,
            "U-turn left" to Maneuver.U_TURN_LEFT,
            "Take the ferry" to Maneuver.FERRY,
            "Take the ferry train" to Maneuver.FERRY_TRAIN,
            "At the roundabout, take the 2nd exit" to Maneuver.ROUNDABOUT_CLOCKWISE,
            "Enter the roundabout" to Maneuver.ROUNDABOUT_CLOCKWISE,
            "Head straight toward City Centre" to Maneuver.STRAIGHT
        )
        for ((instruction, expected) in valid) {
            val res = GoogleMapsNotificationParser.parse(maps(title = "200 m", text = instruction), DrivingSide.LEFT, ist) as GoogleMapsParseResult.Turn
            assertEquals(expected, res.parsed.step?.maneuver, "Expected $expected for '$instruction'")
        }
    }

    @Test
    fun exitForkThenArrivalAndCompassDepartureWithIconDoNotProduceWrongArrows() {
        // 2a: Exit/fork road names must never decide side.
        for (ambiguous in listOf(
            "Take the exit for Right Bank Rd",
            "Take exit 4A for Right Bank Rd",
            "Take the exit, Right Bank Rd",
            "Take the exit to Left Bank Rd",
            "Take the fork for Right Bank Rd"
        )) {
            assertEquals(
                GoogleMapsParseResult.Clear(GoogleMapsClearCause.UNRECOGNIZED_MANEUVER),
                GoogleMapsNotificationParser.parse(maps(title = "300 m", text = ambiguous), DrivingSide.LEFT, ist),
                "Expected Clear for '$ambiguous'"
            )
        }
        val explicitSideExit = GoogleMapsNotificationParser.parse(
            maps(title = "300 m", text = "Take the exit on the left for Right Bank Rd"),
            DrivingSide.LEFT,
            ist
        ) as GoogleMapsParseResult.Turn
        assertEquals(Maneuver.RAMP_LEFT, explicitSideExit.parsed.step?.maneuver)
        assertEquals("Right Bank Rd", explicitSideExit.parsed.step?.roadText)
        val rightExit = GoogleMapsNotificationParser.parse(
            maps(title = "300 m", text = "Take the right exit"),
            DrivingSide.LEFT,
            ist
        ) as GoogleMapsParseResult.Turn
        assertEquals(Maneuver.RAMP_RIGHT, rightExit.parsed.step?.maneuver)

        // 2b: Secondary "then" clauses must be stripped before checking arrival.
        for (case in listOf(
            maps(title = "200 m", text = "Turn left onto Main St, then destination will be on the right"),
            maps(title = "0 m", text = "Turn left onto Main St, then destination will be on the right"),
            maps(title = "150 m", text = "Turn left onto Main St; then you have arrived"),
            maps(title = "150 m", text = "Turn left onto Main St").copy(bigText = "Turn left onto Main St\nThen destination will be on the left"),
            maps(title = "200 m · Turn left onto Main St, then destination will be on the right", text = "")
        )) {
            val res = GoogleMapsNotificationParser.parse(case, DrivingSide.LEFT, ist) as GoogleMapsParseResult.Turn
            assertEquals(NavigationState.Active, res.parsed.state, "Must remain Active for $case")
            assertEquals(Maneuver.TURN_LEFT, res.parsed.step?.maneuver, "Expected TURN_LEFT for $case")
        }
        val aheadArrival = GoogleMapsNotificationParser.parse(
            maps(title = "200 m", text = "Destination will be on the right"),
            DrivingSide.LEFT,
            ist
        ) as GoogleMapsParseResult.Turn
        assertEquals(NavigationState.Active, aheadArrival.parsed.state)
        assertEquals(Maneuver.ARRIVAL, aheadArrival.parsed.step?.maneuver)
        val arrivedNow = GoogleMapsNotificationParser.parse(
            maps(title = "0 m", text = "Destination will be on the right"),
            DrivingSide.LEFT,
            ist
        ) as GoogleMapsParseResult.Turn
        assertEquals(NavigationState.Arrived, arrivedNow.parsed.state)

        // 2c: Compass departures must never fall back to a recognised straight-on icon.
        val dashedHex = "000000001800003c00007e0000ff0080ff01c0ff03e0ff07f0990f601806001800001800001800001800001800001800000000001800001800000000000000001800001800000000"
        val dashedBytes = ByteArray(dashedHex.length / 2) { dashedHex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        val dashedGlyph = TurnIconGlyph.fromBits(dashedBytes)!!
        val userStraight = TurnIconMatcher.withUserTemplates(
            listOf(TurnIconTemplate(dashedGlyph.hash, dashedHex, TurnIconLabel(Maneuver.STRAIGHT), createdAtMs = 1L))
        )
        val solidStraight = TurnIconMatcher.default()
        val straightSolidBits = ByteArray(TurnIconGlyph.BYTE_COUNT) { 0x00 }.also {
            for (y in 4..20) {
                val row = y * 3
                it[row + 1] = 0x18.toByte()
            }
            it[5 * 3 + 1] = 0x7E.toByte()
        }
        val solidGlyph = TurnIconGlyph.fromBits(straightSolidBits)!!
        for (phrase in listOf("Head southwest", "Head southwest on MG Road", "Head NE", "Head north, then turn left", "Head toward City Centre")) {
            for (matcher in listOf(solidStraight, userStraight)) {
                for (glyph in listOf(dashedGlyph, solidGlyph)) {
                    assertEquals(
                        GoogleMapsParseResult.Clear(GoogleMapsClearCause.UNRECOGNIZED_MANEUVER),
                        GoogleMapsNotificationParser.parse(maps(title = "200 m", text = phrase).copy(iconGlyph = glyph), DrivingSide.LEFT, ist, iconMatcher = matcher),
                        "Compass departure '$phrase' must not emit arrow with icon"
                    )
                }
            }
        }
        val headStraight = GoogleMapsNotificationParser.parse(maps(title = "200 m", text = "Head straight"), DrivingSide.LEFT, ist) as GoogleMapsParseResult.Turn
        assertEquals(Maneuver.STRAIGHT, headStraight.parsed.step?.maneuver)
        val leftArrowBits = ByteArray(TurnIconGlyph.BYTE_COUNT) { 0x00 }.also {
            for (y in 9..19) it[y * 3 + 2] = 0x38.toByte()
            it[9 * 3] = 0x3F.toByte(); it[9 * 3 + 1] = 0xFF.toByte()
            it[10 * 3] = 0x7F.toByte(); it[10 * 3 + 1] = 0xFF.toByte()
            it[8 * 3] = 0x1C.toByte(); it[11 * 3] = 0x1C.toByte()
        }
        val leftGlyph = TurnIconGlyph.fromBits(leftArrowBits)!!
        val leftMatcher = TurnIconMatcher.withUserTemplates(
            listOf(TurnIconTemplate(leftGlyph.hash, leftGlyph.toHexBits(), TurnIconLabel(Maneuver.TURN_LEFT), createdAtMs = 1L))
        )
        val headRd = GoogleMapsNotificationParser.parse(
            maps(title = "200 m", text = "Head Rd").copy(iconGlyph = leftGlyph),
            DrivingSide.LEFT,
            ist,
            iconMatcher = leftMatcher
        ) as GoogleMapsParseResult.Turn
        assertEquals(Maneuver.TURN_LEFT, headRd.parsed.step?.maneuver)
    }

    @Test
    fun bareThenClauseDoesNotTurnLeftIntoArrival() {
        val left = GoogleMapsNotificationParser.parse(
            maps(title = "200 m", text = "Turn left onto Main St then destination will be on the right"),
            DrivingSide.LEFT,
            ist
        ) as GoogleMapsParseResult.Turn
        assertEquals(NavigationState.Active, left.parsed.state)
        assertEquals(Maneuver.TURN_LEFT, left.parsed.step?.maneuver)
        assertEquals("Main St", left.parsed.step?.roadText)

        val zeroMetres = GoogleMapsNotificationParser.parse(
            maps(title = "0 m", text = "Turn left onto Main St then destination will be on the right"),
            DrivingSide.LEFT,
            ist
        ) as GoogleMapsParseResult.Turn
        assertEquals(NavigationState.Active, zeroMetres.parsed.state)
        assertEquals(Maneuver.TURN_LEFT, zeroMetres.parsed.step?.maneuver)
        assertEquals("Main St", zeroMetres.parsed.step?.roadText)

        val athens = GoogleMapsNotificationParser.parse(
            maps(title = "200 m", text = "Turn left onto Athens Rd"),
            DrivingSide.LEFT,
            ist
        ) as GoogleMapsParseResult.Turn
        assertEquals(Maneuver.TURN_LEFT, athens.parsed.step?.maneuver)
        assertEquals("Athens Rd", athens.parsed.step?.roadText)
    }
}
