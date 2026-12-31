package com.clusternav.core.reliability

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.drivers.ClusterStep
import com.clusternav.core.drivers.KawasakiFrame
import com.clusternav.core.drivers.KawasakiSession
import com.clusternav.core.guidance.GuidanceEngine
import com.clusternav.core.guidance.GuidanceEngineConfiguration
import com.clusternav.core.guidance.LocationFix
import com.clusternav.core.guidance.PlannedRoute
import com.clusternav.core.guidance.PlannedStep
import com.clusternav.core.packs.PackHost
import com.clusternav.core.session.ClearReason
import com.clusternav.core.session.DashboardDelivery
import com.clusternav.core.session.DashboardIntent
import com.clusternav.core.session.RideHealthEvaluator
import com.clusternav.core.session.RideHealthInput
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class Tier1AndTier3ReliabilityCoreTests {
    @Test
    fun packHostAcceptsSingleFolderAndRejectsUnsafeInputs() {
        assertEquals("packs.example.org", PackHost.validatePackHost("packs.example.org"))
        assertEquals("name.github.io/clusternav-maps", PackHost.validatePackHost(" name.github.io/clusternav-maps "))
        assertEquals(
            "https://name.github.io/clusternav-maps/v1/catalog.json",
            PackHost.catalogueUrl("name.github.io/clusternav-maps")
        )
        listOf(
            "",
            "maps",
            "https://example.org",
            "example.org/",
            "example.org/a/b",
            "example.org/..",
            "example.org/a?b",
            "me@example.org/a"
        ).forEach { bad ->
            assertNull(PackHost.validatePackHost(bad), "Expected reject for '$bad'")
        }
    }

    @Test
    fun kawasakiSessionWaitsBeforeAskingQuestionZero() {
        val session = KawasakiSession()
        val steps = session.start()
        assertTrue(steps.dropLast(1).all { it is ClusterStep.Listen })
        assertEquals(ClusterStep.Timer(1), steps.last())

        // Unsolicited frame during subscription does not skip question 0.
        assertTrue(session.received(byteArrayOf(0x03, 0x00), KawasakiFrame.CONTROL).isEmpty())

        val afterTimer = session.timedOut()
        assertTrue(afterTimer.any { it is ClusterStep.Write })
    }

    @Test
    fun rideHealthRejectsFutureDatedGpsButPreservesConfirmedArrival() {
        val ridingFuture = RideHealthEvaluator.evaluate(
            RideHealthInput(
                phase = RideHealthInput.Phase.NAVIGATING,
                navigationState = NavigationState.Active,
                position = RideHealthInput.Position.Measured(age = (-500).milliseconds, accuracy = 10.0),
                intent = DashboardIntent.Clear(ClearReason.NoStep),
                route = RideHealthInput.RouteStatus.Ok,
                link = RideHealthInput.Link.READY,
                delivery = DashboardDelivery.GUIDANCE_SUBMITTED,
                voice = RideHealthInput.Voice.Ok
            )
        )
        assertFalse(ridingFuture.directionEligible)
        assertTrue(ridingFuture.items.any { it.message.contains("No GPS position yet") })

        val arrivedFuture = RideHealthEvaluator.evaluate(
            RideHealthInput(
                phase = RideHealthInput.Phase.NAVIGATING,
                navigationState = NavigationState.Arrived,
                position = RideHealthInput.Position.Measured(age = (-500).milliseconds, accuracy = 10.0),
                intent = DashboardIntent.Clear(ClearReason.NotGuiding(NavigationState.Arrived)),
                route = RideHealthInput.RouteStatus.Ok,
                link = RideHealthInput.Link.READY,
                delivery = DashboardDelivery.GUIDANCE_SUBMITTED,
                voice = RideHealthInput.Voice.Ok
            )
        )
        assertTrue(arrivedFuture.directionEligible)
    }

    @Test
    fun closedLoopRouteDoesNotArriveImmediatelyAtStart() {
        val start = Coordinate.of(28.6139, 77.2090)!!
        val north = Coordinate.of(28.6143, 77.2090)!!
        val east = Coordinate.of(28.6143, 77.2094)!!
        val south = Coordinate.of(28.6139, 77.2094)!!
        val route = PlannedRoute(
            steps = listOf(PlannedStep(points = listOf(start, north, east, south, start), instructions = "Loop")),
            expectedTravelSeconds = 60.0
        )
        val engine = GuidanceEngine.create(
            session = SessionId(UUID.randomUUID()),
            generation = RouteGeneration(1),
            route = route,
            configuration = GuidanceEngineConfiguration(arrivalMetres = 25.0)
        )!!
        val update = engine.update(LocationFix(start, 5.0, MonotonicInstant(10.seconds)))
        assertNotEquals(NavigationState.Arrived, update.snapshot.state)
    }
}
