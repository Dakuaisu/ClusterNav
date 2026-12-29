package com.clusternav.core.guidance

import com.clusternav.core.domain.GuidanceStep
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.navigation.FixtureRoute
import kotlin.math.roundToInt

object RouteRehearsal {
    fun steps(
        route: PlannedRoute,
        configuration: GuidanceEngineConfiguration = GuidanceEngineConfiguration()
    ): List<GuidanceStep> {
        val engine = GuidanceEngine.create(route, SessionId(), RouteGeneration(0), configuration) ?: return emptyList()
        var previous = 0.0
        return engine.maneuvers.mapIndexed { index, maneuver ->
            val distance = maxOf(maneuver.countdownAlong - previous, 0.0).roundToInt()
            previous = maneuver.along
            GuidanceStep(
                maneuver = maneuver.maneuver,
                roundaboutExit = maneuver.exitNumber,
                roundaboutDirection = maneuver.roundaboutDirection,
                distanceMetres = distance,
                roadText = maneuver.road,
                sequence = index
            )
        }
    }

    fun steps(route: FixtureRoute): List<GuidanceStep> = route.steps.mapIndexed { index, step ->
        GuidanceStep(
            maneuver = step.maneuver,
            roundaboutExit = step.roundaboutExit,
            roundaboutDirection = step.roundaboutDirection,
            distanceMetres = step.lengthMetres,
            roadText = step.roadText,
            sequence = index
        )
    }

    fun cue(step: GuidanceStep, style: VoiceStyle, language: SpeechLanguage = SpeechLanguage.ENGLISH): String? {
        val snapshot = NavigationSnapshot(
            session = SessionId(),
            generation = RouteGeneration(0),
            observedAt = MonotonicInstant.ZERO,
            state = NavigationState.Active,
            step = step,
            remainingMetres = step.distanceMetres,
            remainingSeconds = 0
        )
        return VoicePromptPlanner(style = style, language = language).repeatPrompt(snapshot)
    }
}
