package com.clusternav.core.googlemaps

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.GuidanceStep
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.protocol.Maneuver
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

class GoogleMapsFreshnessGuardTests {

    private fun turn(distance: Int, road: String = "NH 48") = ParsedGoogleMapsTurn(
        state = NavigationState.Active,
        step = GuidanceStep(Maneuver.STRAIGHT, distanceMetres = distance, roadText = road),
        remainingMetres = 5_000,
        remainingSeconds = 600
    )

    @Test
    fun keepsUnchangedTurnAliveUntilThreeMinutesThenClears() {
        val clock = ManualClock()
        val guard = GoogleMapsFreshnessGuard()
        val start = Coordinate.of(28.6000, 77.2000)!!

        guard.onTurn("k1", turn(2_000), clock.now, start, 10.0)
        clock.advance(178.seconds)
        assertNull(guard.check(clock.now, start, 10.0))

        clock.advance(2.seconds)
        assertEquals(GoogleMapsClearCause.STALE_UNCHANGED, guard.check(clock.now, start, 10.0))

        // A changed notification resets the timer.
        guard.onTurn("k1", turn(1_500), clock.now, start, 10.0)
        assertNull(guard.check(clock.now, start, 10.0))
    }

    @Test
    fun clearsWhenPhoneMovesFurtherThanShownDistanceAndMarginAllow() {
        val clock = ManualClock()
        val guard = GoogleMapsFreshnessGuard()
        val anchor = Coordinate.of(28.6000, 77.2000)!!

        guard.onTurn("k1", turn(200), clock.now, anchor, 10.0)
        // Allowed = max(100, 200 + 25 + 10 + 10) = 245 m.
        // ~111 m north: still within allowed distance.
        val near = Coordinate.of(28.6010, 77.2000)!!
        assertNull(guard.check(clock.now, near, 10.0))

        // ~333 m north: past 245 m -> clear!
        val far = Coordinate.of(28.6030, 77.2000)!!
        assertEquals(GoogleMapsClearCause.MOVED_PAST_TURN, guard.check(clock.now, far, 10.0))
    }

    @Test
    fun tripCountdownDoesNotRenewFreshnessButTurnRoadOrDistanceDoes() {
        val clock = ManualClock()
        val guard = GoogleMapsFreshnessGuard()
        val start = Coordinate.of(28.6000, 77.2000)!!

        guard.onTurn("k1", turn(2_000, road = "NH 48").copy(remainingMetres = 5_000, remainingSeconds = 600), clock.now, start, 10.0)
        clock.advance(120.seconds)
        guard.onTurn("k1", turn(2_000, road = "NH 48").copy(remainingMetres = 4_200, remainingSeconds = 480), clock.now, start, 10.0)
        clock.advance(60.seconds)
        guard.onTurn("k1", turn(2_000, road = "NH 48").copy(remainingMetres = 3_900, remainingSeconds = 420), clock.now, start, 10.0)
        assertEquals(GoogleMapsClearCause.STALE_UNCHANGED, guard.check(clock.now, start, 10.0))

        // Changing road name renews freshness.
        guard.onTurn("k1", turn(2_000, road = "Ring Rd").copy(remainingMetres = 3_900, remainingSeconds = 420), clock.now, start, 10.0)
        assertNull(guard.check(clock.now, start, 10.0))

        // Wait 180s again, then verify changing maneuver renews freshness.
        clock.advance(180.seconds)
        assertEquals(GoogleMapsClearCause.STALE_UNCHANGED, guard.check(clock.now, start, 10.0))
        guard.onTurn(
            "k1",
            ParsedGoogleMapsTurn(
                state = NavigationState.Active,
                step = GuidanceStep(Maneuver.TURN_LEFT, distanceMetres = 2_000, roadText = "Ring Rd"),
                remainingMetres = 3_900,
                remainingSeconds = 420
            ),
            clock.now,
            start,
            10.0
        )
        assertNull(guard.check(clock.now, start, 10.0))

        // Wait 180s again, then verify changing step distance renews freshness.
        clock.advance(180.seconds)
        assertEquals(GoogleMapsClearCause.STALE_UNCHANGED, guard.check(clock.now, start, 10.0))
        guard.onTurn(
            "k1",
            ParsedGoogleMapsTurn(
                state = NavigationState.Active,
                step = GuidanceStep(Maneuver.TURN_LEFT, distanceMetres = 1_500, roadText = "Ring Rd"),
                remainingMetres = 3_900,
                remainingSeconds = 420
            ),
            clock.now,
            start,
            10.0
        )
        assertNull(guard.check(clock.now, start, 10.0))
    }

    @Test
    fun newNotificationKeyDoesNotReviveStaleOrMovedPastTurn() {
        val clock = ManualClock()
        val guard = GoogleMapsFreshnessGuard()
        val start = Coordinate.of(28.6000, 77.2000)!!

        guard.onTurn("k1", turn(200, road = "NH 48"), clock.now, start, 10.0)
        clock.advance(180.seconds)
        assertEquals(GoogleMapsClearCause.STALE_UNCHANGED, guard.check(clock.now, start, 10.0))

        // Re-posting the identical turn under a brand-new key must stay stale.
        guard.onTurn("k2", turn(200, road = "NH 48"), clock.now, start, 10.0)
        assertEquals(GoogleMapsClearCause.STALE_UNCHANGED, guard.check(clock.now, start, 10.0))

        // Changing distance renews it; moving past turn clears it; a new key must stay MOVED_PAST_TURN.
        guard.onTurn("k2", turn(150, road = "NH 48"), clock.now, start, 10.0)
        assertNull(guard.check(clock.now, start, 10.0))
        val far = Coordinate.of(28.6030, 77.2000)!!
        assertEquals(GoogleMapsClearCause.MOVED_PAST_TURN, guard.check(clock.now, far, 10.0))
        guard.onTurn("k3", turn(150, road = "NH 48"), clock.now, far, 10.0)
        assertEquals(GoogleMapsClearCause.MOVED_PAST_TURN, guard.check(clock.now, far, 10.0))
    }

    @Test
    fun movedPastTurnIsRememberedWhenGpsIsLostUntilTurnChanges() {
        val clock = ManualClock()
        val guard = GoogleMapsFreshnessGuard()
        val start = Coordinate.of(28.6000, 77.2000)!!
        val far = Coordinate.of(28.6030, 77.2000)!!

        guard.onTurn("k1", turn(200, road = "NH 48"), clock.now, start, 10.0)
        assertEquals(GoogleMapsClearCause.MOVED_PAST_TURN, guard.check(clock.now, far, 10.0))

        // GPS loss afterwards must NOT forget MOVED_PAST_TURN on the same turn.
        guard.onTurn("k1", turn(200, road = "NH 48"), clock.now, null, null)
        assertEquals(GoogleMapsClearCause.MOVED_PAST_TURN, guard.check(clock.now, null, null))

        // Removal without a turn change must NOT forget MOVED_PAST_TURN or stale either.
        guard.onTurn("k2", turn(200, road = "NH 48"), clock.now, null, null)
        assertEquals(GoogleMapsClearCause.MOVED_PAST_TURN, guard.check(clock.now, null, null))

        // A genuinely changed turn resets the latch.
        guard.onTurn("k2", turn(150, road = "NH 48"), clock.now, null, null)
        assertNull(guard.check(clock.now, null, null))
    }
}
