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
    fun ignoresOtherAppsAndClearsNonOngoingMapsNotifications() {
        assertEquals(
            GoogleMapsParseResult.Ignored,
            GoogleMapsNotificationParser.parse(maps(title = "250 m", text = "Turn left", pkg = "com.example.chat"))
        )
        assertEquals(
            GoogleMapsParseResult.Clear(GoogleMapsClearCause.NOT_ONGOING),
            GoogleMapsNotificationParser.parse(maps(title = "Review your visit", ongoing = false))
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
            GoogleMapsParseResult.Clear(GoogleMapsClearCause.EMPTY_TEXT),
            GoogleMapsNotificationParser.parse(maps())
        )
        assertEquals(
            GoogleMapsParseResult.Clear(GoogleMapsClearCause.MISSING_DISTANCE),
            GoogleMapsNotificationParser.parse(maps(text = "Turn left onto MG Road"))
        )
        assertEquals(
            GoogleMapsParseResult.Clear(GoogleMapsClearCause.UNRECOGNIZED_MANEUVER),
            GoogleMapsNotificationParser.parse(maps(title = "250 m", text = "Watch for debris ahead"))
        )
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
}
