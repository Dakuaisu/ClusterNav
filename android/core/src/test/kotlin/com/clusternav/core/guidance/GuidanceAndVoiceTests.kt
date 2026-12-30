package com.clusternav.core.guidance

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.GuidanceStep
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.protocol.RoundaboutDirection
import com.clusternav.core.session.DashboardDelivery
import com.clusternav.core.session.DashboardIntent
import com.clusternav.core.session.ClearReason
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.Itinerary
import com.clusternav.core.session.ItineraryPolicy
import com.clusternav.core.session.RecoveryJournal
import com.clusternav.core.session.RecoveryOffer
import com.clusternav.core.session.RecoveryPolicy
import com.clusternav.core.session.RideContext
import com.clusternav.core.session.RideDestination
import com.clusternav.core.session.RideHealth
import com.clusternav.core.session.RideHealthEvaluator
import com.clusternav.core.session.RideHealthInput
import com.clusternav.core.session.RideIntent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

class GuidanceAndVoiceTests {
    @Test
    fun guidesTurnsFollowingTurnOffRouteAndArrival() {
        val clock = ManualClock()
        val p0 = Coordinate.of(28.6000, 77.2000)!!
        val p1 = p0.moved(300.0, 0.0)!!
        val p2 = p1.moved(100.0, 90.0)!!
        val p3 = p2.moved(200.0, 0.0)!!
        val route = PlannedRoute(
            steps = listOf(
                PlannedStep(listOf(p0, p1), "Turn right onto Cross Road", Maneuver.TURN_RIGHT, "Cross Road"),
                PlannedStep(listOf(p1, p2), "Turn left onto Main Road", Maneuver.TURN_LEFT, "Main Road"),
                PlannedStep(listOf(p2, p3), "Arrive", Maneuver.ARRIVAL)
            ),
            expectedTravelSeconds = 60.0
        )
        val engine = GuidanceEngine.create(route, SessionId(), RouteGeneration(0))!!
        val start = engine.update(LocationFix(p0, 5.0, clock.now, course = 0.0, speed = 10.0))
        assertEquals(NavigationState.Active, start.snapshot.state)
        assertEquals(Maneuver.TURN_RIGHT, start.snapshot.step?.maneuver)
        assertEquals(Maneuver.TURN_LEFT, start.snapshot.followingStep?.maneuver)

        val off = p0.moved(120.0, 270.0)!!
        clock.advanceSeconds(1)
        assertFalse(engine.update(LocationFix(off, 5.0, clock.now)).requestReroute)
        clock.advanceSeconds(1)
        assertFalse(engine.update(LocationFix(off, 5.0, clock.now)).requestReroute)
        clock.advanceSeconds(1)
        val reroute = engine.update(LocationFix(off, 5.0, clock.now))
        assertTrue(reroute.requestReroute)
        assertEquals(NavigationState.Rerouting, reroute.snapshot.state)

        clock.advanceSeconds(2)
        val nearEnd = p3.moved(10.0, 180.0)!!
        val arrived = engine.update(LocationFix(nearEnd, 5.0, clock.now))
        assertEquals(NavigationState.Arrived, arrived.snapshot.state)
    }

    @Test
    fun enforcesLocationAdmissionAndPlansEnglishAndSpanishVoicePrompts() {
        val clock = ManualClock()
        var admission = LocationAdmission()
        val p0 = Coordinate.of(28.60, 77.20)!!
        val stale = LocationSample(p0, 10.0, clock.wallNowMs - 6_000L)
        assertEquals(
            LocationAdmissionResult.Rejected(LocationAdmissionResult.Rejection.TOO_OLD),
            admission.admit(stale, clock.wallNowMs, clock.now)
        )
        val fresh = LocationSample(p0, 10.0, clock.wallNowMs - 500L)
        assertTrue(admission.admit(fresh, clock.wallNowMs, clock.now) is LocationAdmissionResult.Accepted)
        assertEquals(
            LocationAdmissionResult.Rejected(LocationAdmissionResult.Rejection.NOT_NEWER),
            admission.admit(fresh, clock.wallNowMs, clock.now)
        )

        val session = SessionId()
        val gen = RouteGeneration(0)
        val enPlanner = VoicePromptPlanner(VoiceStyle.DETAILED, SpeechLanguage.ENGLISH)
        val esPlanner = VoicePromptPlanner(VoiceStyle.DETAILED, SpeechLanguage.SPANISH)
        val snap = NavigationSnapshot(
            session = session,
            generation = gen,
            observedAt = clock.now,
            state = NavigationState.Active,
            step = GuidanceStep(
                maneuver = Maneuver.ROUNDABOUT_CLOCKWISE,
                roundaboutExit = 2,
                roundaboutDirection = RoundaboutDirection.STRAIGHT,
                distanceMetres = 250,
                roadText = "Ring Road",
                sequence = 0
            )
        )
        val enText = enPlanner.prompt(snap)!!
        assertTrue(enText.contains("second exit") && enText.contains("Ring Road"))
        assertNull(enPlanner.prompt(snap))
        val esText = esPlanner.prompt(snap)!!
        assertTrue(esText.contains("segunda salida") && esText.contains("Ring Road"))
    }

    @Test
    fun evaluatesHealthItineraryRecoveryAndFollowCamera() {
        val health = RideHealthEvaluator.evaluate(
            RideHealthInput(
                phase = RideHealthInput.Phase.NAVIGATING,
                position = RideHealthInput.Position.Measured(6.seconds, 10.0),
                navigationState = NavigationState.Active,
                intent = DashboardIntent.Clear(ClearReason.NoSession),
                route = RideHealthInput.RouteStatus.Ok,
                link = RideHealthInput.Link.READY,
                delivery = DashboardDelivery.GUIDANCE_SUBMITTED,
                voice = RideHealthInput.Voice.Ok,
                estimating = true
            )
        )
        assertFalse(health.directionEligible)
        assertTrue(health.estimating)
        assertEquals(RideHealth.Severity.WARNING, health.severity)

        val dest = RideDestination(coordinate = Coordinate.of(28.7, 77.2)!!, label = "End", provenance = DestinationProvenance.MANUAL)
        val stop = RideDestination(coordinate = Coordinate.of(28.65, 77.2)!!, label = "Stop", provenance = DestinationProvenance.MANUAL)
        val ctx = RideContext.of(itinerary = Itinerary(final = dest, stops = listOf(stop)))!!
        val reached = ItineraryPolicy.arrival(ctx) as ItineraryPolicy.Arrival.ReachedStop
        val continued = ItineraryPolicy.continueJourney(reached.context) as ItineraryPolicy.Outcome.Success
        assertTrue(continued.context.isFinalLeg)

        val now = 1_767_000_000_000L
        val journal = RecoveryJournal(lastCommitted = RideIntent(ctx, now - 1_000L, now - 1_000L))
        assertTrue(RecoveryPolicy.offer(journal, now, emptySet()) is RecoveryOffer.Resume)
        assertNull(RecoveryPolicy.offer(journal, now + RecoveryPolicy.LIFETIME_MS, emptySet()))

        val cam = FollowCamera()
        val slowSpeed = 20.0 / 3.6
        val fastSpeed = 100.0 / 3.6
        repeat(15) { cam.update(slowSpeed, metresToTurn = null) }
        val slowDist = cam.distance
        val slowPitch = cam.pitch
        repeat(15) { cam.update(fastSpeed, metresToTurn = null) }
        assertTrue(cam.distance > slowDist, "Faster speed must pull camera back")
        assertTrue(cam.pitch > slowPitch, "Faster speed must tilt camera higher")
        val cruiseDist = cam.distance
        val cruisePitch = cam.pitch
        repeat(15) { cam.update(fastSpeed, metresToTurn = 100.0) }
        assertTrue(cam.distance < cruiseDist, "Approaching turn must bring camera closer")
        assertTrue(cam.pitch < cruisePitch, "Approaching turn must flatten pitch")
        val beforeNudge = cam.distance
        assertTrue(cam.nudge(1))
        assertEquals(beforeNudge * 1.5, cam.distance, 1e-6)
        assertTrue(cam.nudge(-1))
        assertEquals(beforeNudge, cam.distance, 1e-6)
        assertTrue(cam.nudge(2))
        assertEquals(FollowCamera.BIAS_LIMIT, cam.bias)
        assertFalse(cam.nudge(1))
        assertTrue(cam.nudge(-4))
        assertEquals(-FollowCamera.BIAS_LIMIT, cam.bias)
        assertFalse(cam.nudge(-1))
    }

    @Test
    fun rejectsNaNAndNonFiniteValuesInGuidanceAccumulatorAndSharpBend() {
        val clock = ManualClock()
        val p0 = Coordinate.of(28.6000, 77.2000)!!
        val p1 = p0.moved(300.0, 0.0)!!
        val route = PlannedRoute(
            steps = listOf(
                PlannedStep(listOf(p0, p1), "Ride north", Maneuver.STRAIGHT, "North Rd")
            ),
            expectedTravelSeconds = 60.0
        )
        val engine = GuidanceEngine.create(route, SessionId(), RouteGeneration(0))!!

        // NaN accuracy must be rejected as NoLocation, not accepted on-route.
        val nanAcc = engine.update(LocationFix(p0, Double.NaN, clock.now))
        assertEquals(NavigationState.NoLocation, nanAcc.snapshot.state)

        // NaN from-distance in setSecondsLeft must not poison remainingSeconds.
        engine.setSecondsLeft(10.0, from = Double.NaN)
        val ok = engine.update(LocationFix(p0, 5.0, clock.now, speed = Double.NaN, course = Double.NaN))
        assertEquals(NavigationState.Active, ok.snapshot.state)
        assertEquals(60, ok.snapshot.remainingSeconds)

        // RideAccumulator ignores NaN accuracy.
        val acc = com.clusternav.core.history.RideAccumulator()
        acc.add(LocationFix(p0, Double.NaN, clock.now))
        acc.add(LocationFix(p1, Double.NaN, clock.now + 5.seconds))
        assertEquals(0.0, acc.estimatedMetres, 0.001)

        // RoadBend ignores NaN speed.
        val bend = RoadBend(along = 100.0, radius = 20.0, turn = 90.0)
        assertNull(bend.warningMetres(Double.NaN))
    }
}
