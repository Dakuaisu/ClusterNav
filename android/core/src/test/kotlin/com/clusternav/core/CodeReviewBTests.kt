package com.clusternav.core

import com.clusternav.core.domain.GuidanceStep
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.session.DashboardIntent
import com.clusternav.core.session.SessionConfiguration
import com.clusternav.core.session.SessionCoordinator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.TimeZone

class CodeReviewBTests {

    @Test
    fun sessionCoordinatorResolvesTimeZoneDynamicallyAcrossChanges() {
        var currentZone = TimeZone.getTimeZone("UTC")
        // 2026-06-01T10:00:00Z
        val clock = ManualClock(initialWallMs = 1_780_308_000_000L)
        val coordinator = SessionCoordinator(
            clock = clock,
            configuration = SessionConfiguration(timeZone = null, timeZoneProvider = { currentZone })
        )
        val sid = SessionId()
        coordinator.beginSession(sid)
        val snap = NavigationSnapshot(
            session = sid,
            generation = RouteGeneration(0),
            observedAt = clock.now,
            measurementAt = clock.now,
            state = NavigationState.Active,
            step = GuidanceStep(maneuver = Maneuver.TURN_LEFT, distanceMetres = 250, roadText = "Main St"),
            remainingMetres = 1000,
            remainingSeconds = 0,
            destinationEtaMs = clock.wallNowMs
        )
        coordinator.receive(snap)
        val utcFields = (coordinator.intent as DashboardIntent.Guidance).fields
        assertEquals(10, utcFields.etaHour)
        assertEquals(0, utcFields.etaMinute)

        // Change timezone to Asia/Kolkata (+05:30) without recreating coordinator
        currentZone = TimeZone.getTimeZone("Asia/Kolkata")
        clock.advance(kotlin.time.Duration.parse("1s"))
        coordinator.receive(
            snap.copy(
                observedAt = clock.now,
                measurementAt = clock.now,
                destinationEtaMs = clock.wallNowMs - 1_000L
            )
        )
        val istFields = (coordinator.intent as DashboardIntent.Guidance).fields
        assertEquals(3, istFields.etaHour)
        assertEquals(30, istFields.etaMinute)
    }
}
