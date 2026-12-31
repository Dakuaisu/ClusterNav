package com.clusternav.core.guidance

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.GuidanceStep
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.group.GroupArrivalWatch
import com.clusternav.core.group.GroupMessage
import com.clusternav.core.group.GroupRider
import com.clusternav.core.protocol.Maneuver
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

class EssentialVoiceAndArrivalsTests {
    private val sid = SessionId(UUID.randomUUID())
    private val gen = RouteGeneration(1)

    private fun snap(
        state: NavigationState = NavigationState.Active,
        maneuver: Maneuver = Maneuver.TURN_LEFT,
        distance: Int = 200,
        road: String? = "Main St",
        seq: Int = 1,
        following: GuidanceStep? = null,
        at: MonotonicInstant = MonotonicInstant(10.seconds)
    ) = NavigationSnapshot(
        session = sid,
        generation = gen,
        state = state,
        step = if (state == NavigationState.Active) GuidanceStep(maneuver, distanceMetres = distance, roadText = road, sequence = seq) else null,
        followingStep = following,
        observedAt = at,
        measurementAt = at
    )

    @Test
    fun essentialModeSpeaksOnceAt200mWithoutRoadNamesAndSuppressesStraight() {
        val planner = VoicePromptPlanner(style = VoiceStyle.ESSENTIAL, language = SpeechLanguage.ENGLISH)
        assertNull(planner.next(snap(maneuver = Maneuver.STRAIGHT, distance = 2_000)))
        assertNull(planner.next(snap(distance = 201)))

        val chained = GuidanceStep(Maneuver.TURN_RIGHT, distanceMetres = 80, roadText = "Oak Rd", sequence = 2)
        val first = planner.next(snap(distance = 200, road = "Main St", following = chained))
        assertNotNull(first)
        assertEquals("In 200 metres, turn left, then turn right.", first!!.text)
        assertNull(planner.next(snap(distance = 40, road = "Main St", following = chained)))

        // Unheard resets stage for same step sequence so it speaks again when GPS returns.
        planner.unheard(sequence = 1)
        val retry = planner.next(snap(distance = 40, road = "Main St", following = chained))
        assertNotNull(retry)
        assertEquals("Now, turn left, then turn right.", retry!!.text)
    }

    @Test
    fun essentialModeDistinguishesApproachingArrivalFromConfirmedArrived() {
        val planner = VoicePromptPlanner(style = VoiceStyle.ESSENTIAL, language = SpeechLanguage.ENGLISH)
        val approaching = planner.next(snap(maneuver = Maneuver.ARRIVAL, distance = 150, seq = 5))
        assertEquals("In 150 metres, you will arrive at your destination.", approaching?.text)
        val arrived = planner.next(snap(state = NavigationState.Arrived))
        assertEquals("You have arrived.", arrived?.text)
        assertNotEquals(approaching?.text, arrived?.text)
    }

    @Test
    fun essentialModeSpanishChainingAndStatusPrompts() {
        val planner = VoicePromptPlanner(style = VoiceStyle.ESSENTIAL, language = SpeechLanguage.SPANISH)
        assertEquals("Recalculando la ruta.", planner.next(snap(state = NavigationState.Rerouting))?.text)
        val chained = GuidanceStep(Maneuver.TURN_RIGHT, distanceMetres = 60, roadText = "Calle Sol", sequence = 2)
        val turn = planner.next(snap(distance = 200, road = "Avenida", seq = 1, following = chained))
        assertEquals("En 200 metros, gira a la izquierda, y luego gira a la derecha.", turn?.text)
    }

    @Test
    fun groupArrivalWatchEnforcesHysteresisWideAccuracySpeedAndLocalisation() {
        val watch = GroupArrivalWatch()
        val riderId = UUID.randomUUID()
        val meet = Coordinate.of(28.6000, 77.2000)!!
        val far400 = Coordinate.of(28.6036, 77.2000)!! // ~400 m north
        val near20 = Coordinate.of(28.6002, 77.2000)!! // ~22 m north
        val places = listOf(GroupArrivalWatch.Place(meet, "the meeting point"))

        fun rider(at: Coordinate, accuracy: Double, speed: Double?, measuredAt: MonotonicInstant) = GroupRider(
            id = riderId,
            name = "Ravi",
            position = GroupMessage.Position(at = at, accuracy = accuracy, speed = speed, age = 0.0),
            measuredAt = measuredAt,
            slot = 0,
            sent = 1_000L,
            heardAt = measuredAt
        )

        val t0 = MonotonicInstant(100.seconds)
        // Too fast -> ignored
        assertTrue(watch.check(listOf(rider(near20, 10.0, 5.0, t0)), places, t0).isEmpty())
        // Unknown speed -> ignored
        assertTrue(watch.check(listOf(rider(near20, 10.0, null, t0)), places, t0).isEmpty())
        // Stale (> 25 s) -> ignored
        assertTrue(watch.check(listOf(rider(near20, 10.0, 0.5, t0)), places, t0 + 30.seconds).isEmpty())

        // Wide-accuracy position at ~400 m with accuracy 500 m triggers once, does not repeat while >= 300 m.
        val wide = watch.check(listOf(rider(far400, 500.0, 0.5, t0)), places, t0)
        assertEquals(1, wide.size)
        assertEquals("Ravi reached the meeting point.", wide[0].english)
        assertEquals("Ravi llegó al punto de encuentro.", wide[0].spanish)
        assertTrue(watch.check(listOf(rider(far400, 500.0, 0.5, t0)), places, t0 + 2.seconds).isEmpty())

        // Return < 300 m clears awaitingReturn and re-arms arrival immediately.
        assertEquals(1, watch.check(listOf(rider(near20, 10.0, 0.5, t0)), places, t0 + 4.seconds).size)
        // Still inside < 300 m does not repeat.
        assertTrue(watch.check(listOf(rider(near20, 10.0, 0.5, t0)), places, t0 + 6.seconds).isEmpty())
        // Move >= 300 m away and return -> fires again.
        assertTrue(watch.check(listOf(rider(far400, 10.0, 0.5, t0)), places, t0 + 8.seconds).isEmpty())
        assertEquals(1, watch.check(listOf(rider(near20, 10.0, 0.5, t0)), places, t0 + 10.seconds).size)
    }
}
