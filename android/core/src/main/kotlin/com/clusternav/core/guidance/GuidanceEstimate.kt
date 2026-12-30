package com.clusternav.core.guidance

import com.clusternav.core.domain.GuidanceStep
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.roundHalfAwayFromZero
import com.clusternav.core.protocol.Maneuver

data class GuidanceEstimate(
    val step: GuidanceStep,
    val isNear: Boolean
) {
    val spokenWarning: SpokenLine
        get() {
            val enWhat = VoicePromptPlanner.phrase(step, roads = false, language = SpeechLanguage.ENGLISH)
            val esWhat = VoicePromptPlanner.phrase(step, roads = false, language = SpeechLanguage.SPANISH)
            val enFar = VoicePromptPlanner.spoken(step.distanceMetres, SpeechLanguage.ENGLISH)
            val esFar = VoicePromptPlanner.spoken(step.distanceMetres, SpeechLanguage.SPANISH)
            return if (isNear) {
                SpokenLine(
                    "No GPS. Watch for your next turn: $enWhat.",
                    "Sin GPS. Presta atención al próximo giro: $esWhat."
                )
            } else {
                SpokenLine(
                    "No GPS. In about $enFar, $enWhat. Watch for it.",
                    "Sin GPS. En aproximadamente $esFar, $esWhat. Presta atención."
                )
            }
        }

    companion object {
        const val STARTS_AFTER = 5.0
        const val LIMIT = 60.0
        const val LIMIT_WITHOUT_TURNS = 180.0
        const val CLEAR_ROAD_METRES = 1_000.0
        const val MINIMUM_SPEED = 3.0

        fun doubt(travelledMetres: Double): Double = maxOf(100.0, travelledMetres * 0.3)

        fun rounded(metres: Double): Int {
            val unit = if (metres < 1_000.0) 100.0 else 500.0
            return (maxOf((metres / unit).roundHalfAwayFromZero(), 1.0) * unit).toInt()
        }
    }
}

fun GuidanceEngine.estimate(instant: MonotonicInstant, speed: Double): GuidanceEstimate? {
    val since = onRouteSince ?: return null
    if (!speed.isFinite() || speed < GuidanceEstimate.MINIMUM_SPEED) return null
    val elapsed = (instant - since).secondsDouble
    if (elapsed < GuidanceEstimate.STARTS_AFTER || elapsed > GuidanceEstimate.LIMIT_WITHOUT_TURNS) return null
    val index = maneuvers.indexOfFirst { it.maneuver != Maneuver.STRAIGHT && it.along > progressMetres + 1.0 }
    if (index < 0) return null
    val next = maneuvers[index]
    if (next.maneuver == Maneuver.UNSUPPORTED) return null
    val travelled = minOf(speed, 40.0) * elapsed
    val target = if (next.countdownAlong > progressMetres) next.countdownAlong else next.along
    val gap = target - progressMetres - travelled
    val doubt = GuidanceEstimate.doubt(travelled)
    if (gap <= -doubt) return null
    if (elapsed > GuidanceEstimate.LIMIT && gap < GuidanceEstimate.CLEAR_ROAD_METRES) return null
    val step = GuidanceStep(
        maneuver = next.maneuver,
        roundaboutExit = next.exitNumber,
        roundaboutDirection = next.roundaboutDirection,
        distanceMetres = GuidanceEstimate.rounded(maxOf(gap, 0.0)),
        roadText = next.road,
        sequence = index
    )
    return GuidanceEstimate(step = step, isNear = gap <= doubt)
}
