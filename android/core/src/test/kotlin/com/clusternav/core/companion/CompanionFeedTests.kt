package com.clusternav.core.companion

import com.clusternav.core.domain.GuidanceStep
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.weather.WeatherHazard
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

class CompanionFeedTests {
    @Test
    fun emitsOrderedEventsMilestonesFreshnessAndPreservesAlertsAcrossReroute() {
        val feed = CompanionFeed()
        val session = SessionId(UUID.randomUUID())
        val gen1 = RouteGeneration(1)
        val t0 = MonotonicInstant(10.seconds)
        val step = GuidanceStep(maneuver = Maneuver.TURN_LEFT, distanceMetres = 250, roadText = "Oak", sequence = 1)
        val call = CompanionCall(UUID.randomUUID(), "Sam: needs help")
        val crash = CompanionCrashAlert(UUID.randomUUID(), "Possible crash")
        val snap1 = NavigationSnapshot(
            session = session,
            generation = gen1,
            observedAt = t0,
            state = NavigationState.Active,
            step = step,
            remainingMetres = 5_500,
            measurementAt = t0
        )

        val events = feed.update(
            session = session,
            generation = gen1,
            snapshot = snap1,
            now = t0,
            eligible = true,
            calls = listOf(call),
            weather = listOf(WeatherHazard.RAIN),
            crash = crash
        )
        assertEquals(
            listOf(
                CompanionFeed.Event.GroupSOS(call),
                CompanionFeed.Event.Weather(WeatherHazard.RAIN),
                CompanionFeed.Event.Crash(crash),
                CompanionFeed.Event.NewStep(step),
                CompanionFeed.Event.Approach(step)
            ),
            events
        )

        // Jump across 5000 -> 1500 emits only nearest milestone (2000).
        val t1 = t0 + 2.seconds
        val snap2 = snap1.copy(observedAt = t1, measurementAt = t1, remainingMetres = 1_500)
        val jumpEvents = feed.update(session, gen1, snap2, t1, eligible = true, calls = listOf(call), weather = listOf(WeatherHazard.RAIN), crash = crash)
        assertEquals(listOf(CompanionFeed.Event.DistanceMilestone(2_000)), jumpEvents)

        // Past 5s freshness hides navigation snapshot.
        assertNull(
            feed.update(
                session, gen1, null, t1 + 5.seconds, eligible = true,
                calls = listOf(call), weather = listOf(WeatherHazard.RAIN), crash = crash
            ).let { feed.state.navigation }
        )

        // Reroute (gen 2) preserves existing alerts without re-emitting.
        val gen2 = RouteGeneration(2)
        val rerouteEvents = feed.update(session, gen2, null, t1 + 6.seconds, eligible = true, calls = listOf(call), weather = listOf(WeatherHazard.RAIN), crash = crash)
        assertTrue(rerouteEvents.isEmpty())
        assertEquals(listOf(call), feed.state.calls)

        // Terminal arrival does not expire.
        val t2 = t1 + 10.seconds
        val arrived = NavigationSnapshot(session, gen2, t2, NavigationState.Arrived, measurementAt = t2)
        assertEquals(listOf(CompanionFeed.Event.Arrival), feed.update(session, gen2, arrived, t2, eligible = true))
        feed.update(session, gen2, null, t2 + 60.seconds, eligible = true)
        assertNotNull(feed.state.navigation)
        assertEquals(NavigationState.Arrived, feed.state.navigation!!.state)

        // End emits Stopped once.
        assertEquals(listOf(CompanionFeed.Event.Stopped), feed.end())
        assertTrue(feed.end().isEmpty())
    }
}
