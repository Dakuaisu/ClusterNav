package com.clusternav.core.companion

import com.clusternav.core.domain.GuidanceStep
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.guidance.SharpBend
import com.clusternav.core.guidance.VoicePromptPlanner
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.protocol.RoundaboutDirection
import com.clusternav.core.session.RideHealthEvaluator
import com.clusternav.core.weather.WeatherHazard
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

data class CompanionCall(
    val id: UUID,
    val text: String
)

data class CompanionCrashAlert(
    val id: UUID,
    val text: String
)

class CompanionFeed {
    data class State(
        val session: SessionId? = null,
        val generation: RouteGeneration? = null,
        val navigation: NavigationSnapshot? = null,
        val bend: SharpBend? = null,
        val calls: List<CompanionCall> = emptyList(),
        val weather: List<WeatherHazard> = emptyList(),
        val crash: CompanionCrashAlert? = null
    )

    sealed class Event {
        data class NewStep(val step: GuidanceStep) : Event()
        data class Approach(val step: GuidanceStep) : Event()
        data class SharpBendAlert(val bend: SharpBend) : Event()
        data class GroupSOS(val call: CompanionCall) : Event()
        data class Weather(val hazard: WeatherHazard) : Event()
        data class Crash(val alert: CompanionCrashAlert) : Event()
        data class DistanceMilestone(val metres: Int) : Event()
        data object Arrival : Event()
        data object Stopped : Event()
    }

    private sealed class StepKey {
        data class Sequence(val value: Int) : StepKey()
        data class Details(
            val maneuver: Maneuver,
            val roundaboutDirection: RoundaboutDirection?,
            val roundaboutExit: Int?,
            val roadText: String?
        ) : StepKey()

        companion object {
            fun from(step: GuidanceStep): StepKey =
                step.sequence?.let { Sequence(it) }
                    ?: Details(step.maneuver, step.roundaboutDirection, step.roundaboutExit, step.roadText)
        }
    }

    private data class BendKey(
        val along: Int,
        val left: Boolean,
        val hairpin: Boolean
    )

    var state: State = State()
        private set

    private var lastObserved: MonotonicInstant? = null
    private var lastMeasurement: MonotonicInstant? = null
    private var lastTrusted: NavigationSnapshot? = null
    private val steps = mutableSetOf<StepKey>()
    private val approaches = mutableSetOf<StepKey>()
    private val bends = mutableListOf<BendKey>()
    private var leastRemaining: Int? = null
    private var arrived = false
    private val activeCalls = mutableSetOf<UUID>()
    private val activeWeather = mutableSetOf<WeatherHazard>()
    private var activeCrash: UUID? = null

    fun update(
        session: SessionId?,
        generation: RouteGeneration,
        snapshot: NavigationSnapshot?,
        now: MonotonicInstant,
        eligible: Boolean,
        bend: SharpBend? = null,
        calls: List<CompanionCall> = emptyList(),
        weather: List<WeatherHazard> = emptyList(),
        crash: CompanionCrashAlert? = null
    ): List<Event> {
        if (session == null) {
            val stopped = if (state.session != null) listOf(Event.Stopped) else emptyList()
            resetNavigation()
            state = state.copy(session = null, generation = null)
            return stopped + updateAlerts(calls, weather, crash)
        }
        val currentGen = state.generation
        if (state.session == session && currentGen != null && generation < currentGen) {
            return updateAlerts(calls, weather, crash)
        }

        if (state.session != session) {
            if (state.session == null) resetNavigation() else clearAll()
            state = state.copy(session = session, generation = generation)
        } else if (state.generation != generation) {
            resetNavigation()
            state = state.copy(generation = generation)
        }

        val events = updateAlerts(calls, weather, crash).toMutableList()
        var acceptedMeasurement = false
        if (snapshot != null && snapshot.session == session && snapshot.generation == generation &&
            snapshot.observedAt <= now && (lastObserved == null || snapshot.observedAt >= lastObserved!!)
        ) {
            lastObserved = snapshot.observedAt
            val measured = snapshot.measurementAt
            if (eligible && (snapshot.state == NavigationState.Active || snapshot.state == NavigationState.Arrived) &&
                (!arrived || snapshot.state == NavigationState.Arrived) &&
                measured != null && measured <= snapshot.observedAt && measured <= now &&
                (lastMeasurement == null || measured > lastMeasurement!!) &&
                now < measured + RideHealthEvaluator.MAX_MEASUREMENT_AGE
            ) {
                lastMeasurement = measured
                lastTrusted = snapshot
                acceptedMeasurement = true
                events.addAll(navigationEvents(snapshot))
            }
        }

        val pauses = snapshot != null && snapshot.session == session && snapshot.generation == generation &&
            snapshot.state != NavigationState.Active && snapshot.state != NavigationState.Arrived
        val trusted = lastTrusted?.takeIf { snap ->
            eligible && !pauses && (snap.state == NavigationState.Arrived || isFresh(snap, now))
        }
        var nextBend = state.bend
        if (trusted != null && trusted.state == NavigationState.Active) {
            if (snapshot != null && snapshot.session == session && snapshot.generation == generation &&
                snapshot.state == NavigationState.Active && snapshot.measurementAt == trusted.measurementAt &&
                snapshot.observedAt >= trusted.observedAt && snapshot.observedAt <= now &&
                (acceptedMeasurement || bend == null)
            ) {
                nextBend = bend
            }
        } else {
            nextBend = null
        }
        state = state.copy(navigation = trusted, bend = nextBend)

        if (nextBend != null && nextBend.along.isFinite() && abs(nextBend.along) < 1_000_000_000.0) {
            val key = BendKey(nextBend.along.roundToInt(), nextBend.isLeft, nextBend.isHairpin)
            if (key !in bends) {
                bends.add(key)
                if (bends.size > MAX_BEND_RING) bends.removeAt(0)
                events.add(Event.SharpBendAlert(nextBend))
            }
        }
        return events
    }

    fun end(): List<Event> {
        val wasActive = state.session != null
        clearAll()
        return if (wasActive) listOf(Event.Stopped) else emptyList()
    }

    private fun navigationEvents(snapshot: NavigationSnapshot): List<Event> {
        if (snapshot.state == NavigationState.Arrived) {
            if (arrived) return emptyList()
            arrived = true
            return listOf(Event.Arrival)
        }
        if (snapshot.state != NavigationState.Active) return emptyList()
        val events = mutableListOf<Event>()
        val step = snapshot.step
        if (step != null && step.maneuver != Maneuver.UNSUPPORTED) {
            val key = StepKey.from(step)
            if (steps.add(key)) events.add(Event.NewStep(step))
            if (step.distanceMetres in 0..VoicePromptPlanner.MID_METRES && approaches.add(key)) {
                events.add(Event.Approach(step))
            }
        }
        val remaining = snapshot.remainingMetres
        if (remaining != null && remaining >= 0) {
            val previous = leastRemaining
            if (previous != null && remaining < previous) {
                DISTANCE_MILESTONES.filter { it in remaining until previous }.minOrNull()?.let { milestone ->
                    events.add(Event.DistanceMilestone(milestone))
                }
            }
            leastRemaining = if (previous == null) remaining else minOf(previous, remaining)
        }
        return events
    }

    private fun updateAlerts(
        calls: List<CompanionCall>,
        weather: List<WeatherHazard>,
        crash: CompanionCrashAlert?
    ): List<Event> {
        val events = mutableListOf<Event>()
        val seenCalls = activeCalls.toMutableSet()
        val seenWeather = activeWeather.toMutableSet()
        for (call in calls) {
            if (seenCalls.add(call.id)) events.add(Event.GroupSOS(call))
        }
        for (hazard in weather) {
            if (seenWeather.add(hazard)) events.add(Event.Weather(hazard))
        }
        if (crash != null && crash.id != activeCrash) {
            events.add(Event.Crash(crash))
        }
        activeCalls.clear()
        activeCalls.addAll(calls.map { it.id })
        activeWeather.clear()
        activeWeather.addAll(weather)
        activeCrash = crash?.id
        state = state.copy(calls = calls, weather = weather, crash = crash)
        return events
    }

    private fun resetNavigation() {
        lastObserved = null
        lastMeasurement = null
        lastTrusted = null
        steps.clear()
        approaches.clear()
        bends.clear()
        leastRemaining = null
        arrived = false
        state = state.copy(navigation = null, bend = null)
    }

    private fun clearAll() {
        state = State()
        lastObserved = null
        lastMeasurement = null
        lastTrusted = null
        steps.clear()
        approaches.clear()
        bends.clear()
        leastRemaining = null
        arrived = false
        activeCalls.clear()
        activeWeather.clear()
        activeCrash = null
    }

    companion object {
        val DISTANCE_MILESTONES = listOf(100_000, 50_000, 20_000, 10_000, 5_000, 2_000, 1_000, 500)
        private const val MAX_BEND_RING = 256

        private fun isFresh(snapshot: NavigationSnapshot, now: MonotonicInstant): Boolean {
            val measured = snapshot.measurementAt ?: return false
            return measured <= now && now < measured + RideHealthEvaluator.MAX_MEASUREMENT_AGE
        }
    }
}
