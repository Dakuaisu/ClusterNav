package com.clusternav.core.navigation

import com.clusternav.core.domain.GuidanceStep
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.RideClock
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.guidance.DrivingSide
import com.clusternav.core.guidance.secondsDouble
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.protocol.RoundaboutDirection

data class FixtureStep(
    val maneuver: Maneuver,
    val lengthMetres: Int,
    val roundaboutExit: Int? = null,
    val roundaboutDirection: RoundaboutDirection? = null,
    val roadText: String? = null
)

data class FixtureRoute(
    val name: String,
    val steps: List<FixtureStep>,
    val metresPerSecond: Double = 12.0
) {
    val totalMetres: Int get() = steps.sumOf { it.lengthMetres }

    companion object {
        fun demo(side: DrivingSide): FixtureRoute = FixtureRoute(
            name = "Demo loop",
            steps = listOf(
                FixtureStep(Maneuver.STRAIGHT, lengthMetres = 150, roadText = "Start Road"),
                FixtureStep(Maneuver.TURN_LEFT, lengthMetres = 400, roadText = "First Cross"),
                FixtureStep(Maneuver.TURN_RIGHT, lengthMetres = 650, roadText = "Second Main"),
                FixtureStep(
                    if (side == DrivingSide.LEFT) Maneuver.ROUNDABOUT_CLOCKWISE else Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE,
                    lengthMetres = 1_200,
                    roundaboutExit = 2,
                    roundaboutDirection = RoundaboutDirection.STRAIGHT,
                    roadText = "Circle"
                ),
                FixtureStep(Maneuver.SLIGHT_LEFT, lengthMetres = 500, roadText = "Service Road"),
                FixtureStep(
                    if (side == DrivingSide.LEFT) Maneuver.U_TURN_RIGHT else Maneuver.U_TURN_LEFT,
                    lengthMetres = 300
                ),
                FixtureStep(Maneuver.ARRIVAL, lengthMetres = 250, roadText = "Destination")
            )
        )
    }
}

class FixtureNavigationSource(
    val route: FixtureRoute,
    private val clock: RideClock
) {
    var onSnapshot: ((NavigationSnapshot) -> Unit)? = null

    private var session: SessionId? = null
    private var generation: RouteGeneration = RouteGeneration(0)
    private var startedAt: MonotonicInstant? = null
    private var finished: Boolean = false

    fun preview(session: SessionId, generation: RouteGeneration) {
        this.session = session
        this.generation = generation
        startedAt = null
        finished = false
        emit(NavigationState.Preview)
    }

    fun start() {
        if (session == null) return
        startedAt = clock.now
        tick()
    }

    fun tick() {
        val started = startedAt ?: return
        if (finished) return
        val speed = if (route.metresPerSecond > 0.0) route.metresPerSecond else 1.0
        val total = route.totalMetres
        val travelled = ((clock.now - started).secondsDouble.coerceAtLeast(0.0) * speed).toInt().coerceAtMost(total)
        if (travelled >= total) {
            finished = true
            emit(NavigationState.Arrived, remainingMetres = 0, remainingSeconds = 0)
            return
        }
        var boundary = 0
        for ((index, step) in route.steps.withIndex()) {
            boundary += step.lengthMetres
            if (travelled < boundary) {
                val remaining = total - travelled
                emit(
                    state = NavigationState.Active,
                    step = GuidanceStep(
                        maneuver = step.maneuver,
                        roundaboutExit = step.roundaboutExit,
                        roundaboutDirection = step.roundaboutDirection,
                        distanceMetres = boundary - travelled,
                        roadText = step.roadText,
                        sequence = index
                    ),
                    remainingMetres = remaining,
                    remainingSeconds = (remaining / speed).toInt()
                )
                return
            }
        }
    }

    fun stop() {
        if (session == null) return
        emit(NavigationState.Stopped)
        startedAt = null
        session = null
    }

    private fun emit(
        state: NavigationState,
        step: GuidanceStep? = null,
        remainingMetres: Int? = null,
        remainingSeconds: Int? = null
    ) {
        val currentSession = session ?: return
        onSnapshot?.invoke(
            NavigationSnapshot(
                session = currentSession,
                generation = generation,
                observedAt = clock.now,
                state = state,
                step = step,
                remainingMetres = remainingMetres,
                remainingSeconds = remainingSeconds,
                measurementAt = clock.now
            )
        )
    }
}
