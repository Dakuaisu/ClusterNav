package com.clusternav.core.guidance

import com.clusternav.core.domain.GuidanceStep
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.domain.roundHalfAwayFromZero
import com.clusternav.core.domain.roundHalfAwayFromZeroToInt
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.protocol.RoundaboutDirection
import kotlinx.serialization.Serializable
import java.util.Locale
import kotlin.math.round
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@Serializable
enum class VoiceStyle {
    DETAILED,
    CONCISE,
    ESSENTIAL
}

@Serializable
enum class HeadsetWake(val title: String) {
    OFF("Off"),
    SILENT("Silent"),
    CHIME("Chime");

    companion object {
        val ALLOWED_LEAD_MS = listOf(200, 300, 600)
        const val DEFAULT_LEAD_MS = 600
    }
}

data class VoicePrompt(
    val text: String,
    val priority: Priority,
    val session: SessionId,
    val generation: RouteGeneration,
    val step: Int? = null
) {
    enum class Priority : Comparable<Priority> {
        TURN,
        STATUS
    }
}

class VoicePromptPlanner(
    var style: VoiceStyle = VoiceStyle.DETAILED,
    var language: SpeechLanguage = SpeechLanguage.ENGLISH
) {
    private data class StepKey(
        val session: SessionId,
        val generation: RouteGeneration,
        val maneuver: Maneuver,
        val direction: RoundaboutDirection?,
        val exit: Int?,
        val road: String?,
        val sequence: Int?
    )

    private enum class Stage : Comparable<Stage> { NONE, FAR, MID, NOW }

    private var step: StepKey? = null
    private var stage: Stage = Stage.NONE
    private var lastState: NavigationState? = null
    private var lastSession: SessionId? = null
    private var saidRerouting: Boolean = false
    private var saidLost: Boolean = false
    private var foundAt: MonotonicInstant? = null

    private fun say(english: String, spanish: String): String =
        if (language == SpeechLanguage.SPANISH) spanish else english

    private fun spoken(metres: Int): String = Companion.spoken(metres, language)

    fun prompt(snapshot: NavigationSnapshot): String? = next(snapshot)?.text

    fun unheard(sequence: Int?) {
        if (style == VoiceStyle.ESSENTIAL && sequence != null && step?.sequence == sequence) {
            stage = Stage.NONE
        }
    }

    fun next(snapshot: NavigationSnapshot): VoicePrompt? {
        val status = snapshot.state != NavigationState.Active
        val text = plan(snapshot) ?: return null
        return VoicePrompt(
            text = text,
            priority = if (status) VoicePrompt.Priority.STATUS else VoicePrompt.Priority.TURN,
            session = snapshot.session,
            generation = snapshot.generation,
            step = if (status) null else snapshot.step?.sequence
        )
    }

    fun repeatPrompt(snapshot: NavigationSnapshot): String? {
        if (snapshot.state != NavigationState.Active) return null
        val next = snapshot.step ?: return null
        if (next.maneuver == Maneuver.UNSUPPORTED) return null
        if (next.maneuver == Maneuver.STRAIGHT) return straight(next.distanceMetres)
        if (next.distanceMetres < 25) return now(snapshot, next)
        return ahead(next.distanceMetres, phrase(next) + chained(snapshot))
    }

    fun resumePrompt(snapshot: NavigationSnapshot): String? {
        val text = repeatPrompt(snapshot) ?: return null
        val next = snapshot.step ?: return null
        if (next.maneuver != Maneuver.STRAIGHT && next.distanceMetres <= NOW_METRES) {
            return now(snapshot, next)
        }
        return text
    }

    private fun straight(metres: Int): String =
        say("Continue straight for", "Continúa recto durante") + " ${spoken(metres)}."

    private fun ahead(metres: Int, what: String): String =
        say("In", "En") + " ${spoken(metres)}, $what."

    private fun now(snapshot: NavigationSnapshot, next: GuidanceStep): String =
        if (next.maneuver == Maneuver.ARRIVAL) {
            say("You are arriving at your destination.", "Estás llegando a tu destino.")
        } else {
            say("Now", "Ahora") + ", ${phrase(next) + chained(snapshot)}."
        }

    private fun plan(snapshot: NavigationSnapshot): String? {
        if (lastSession != null && snapshot.session != lastSession) {
            step = null
            stage = Stage.NONE
            saidRerouting = false
            saidLost = false
            foundAt = null
            lastState = null
        }
        lastSession = snapshot.session
        try {
            if (snapshot.state == NavigationState.NoLocation) {
                foundAt = null
            } else if (saidLost) {
                val found = foundAt ?: snapshot.observedAt
                foundAt = found
                if ((snapshot.observedAt - found) >= FOUND_FOR) {
                    saidLost = false
                    foundAt = null
                }
            }
            when (snapshot.state) {
                NavigationState.Rerouting -> {
                    val already = saidRerouting
                    saidRerouting = true
                    return if (already) null else say("Rerouting.", "Recalculando la ruta.")
                }
                NavigationState.NoLocation -> {
                    val already = saidLost
                    saidLost = true
                    return if (already) null else say("GPS signal lost.", "Se perdió la señal de GPS.")
                }
                NavigationState.Arrived -> {
                    saidRerouting = false
                    return if (lastState == NavigationState.Arrived) null else say("You have arrived.", "Has llegado a tu destino.")
                }
                NavigationState.Active -> saidRerouting = false
                else -> {
                    step = null
                    stage = Stage.NONE
                    saidRerouting = false
                    saidLost = false
                    foundAt = null
                    return null
                }
            }
            val next = snapshot.step ?: return null
            if (next.maneuver == Maneuver.UNSUPPORTED) return null

            val key = StepKey(
                session = snapshot.session,
                generation = snapshot.generation,
                maneuver = next.maneuver,
                direction = next.roundaboutDirection,
                exit = next.roundaboutExit,
                road = next.roadText,
                sequence = next.sequence
            )
            if (key != step) {
                step = key
                stage = Stage.NONE
            }
            val d = next.distanceMetres
            val text = phrase(next)

            if (next.maneuver == Maneuver.STRAIGHT) {
                if (style == VoiceStyle.ESSENTIAL) return null
                if (stage != Stage.NONE || d < 1_000) return null
                stage = Stage.NOW
                return straight(d)
            }
            if (style == VoiceStyle.ESSENTIAL) {
                if (d > ESSENTIAL_METRES || stage != Stage.NONE) return null
                stage = Stage.NOW
                return if (d <= NOW_METRES) {
                    now(snapshot, next)
                } else {
                    ahead(d, text + chained(snapshot))
                }
            }
            if (d <= NOW_METRES) {
                if (stage >= Stage.NOW) return null
                stage = Stage.NOW
                return now(snapshot, next)
            }
            if (d <= MID_METRES) {
                if (stage >= Stage.MID) return null
                stage = Stage.MID
                return ahead(d, text + chained(snapshot))
            }
            if (style == VoiceStyle.DETAILED && d in FAR_FLOOR_METRES..FAR_METRES) {
                if (stage >= Stage.FAR) return null
                stage = Stage.FAR
                return ahead(d, text)
            }
            return null
        } finally {
            lastState = snapshot.state
        }
    }

    private fun chained(snapshot: NavigationSnapshot): String =
        snapshot.followingStep?.let {
            say(", then ", ", y luego ") + phrase(it, roads = false, language = language)
        } ?: ""

    private fun phrase(step: GuidanceStep): String =
        phrase(step, roads = style == VoiceStyle.DETAILED, language = language)

    companion object {
        const val FAR_METRES = 1_200
        const val FAR_FLOOR_METRES = 700
        const val MID_METRES = 300
        const val ESSENTIAL_METRES = 200
        const val NOW_METRES = 60
        private val FOUND_FOR: Duration = 15.seconds

        private val ordinals = mapOf(
            1 to "first", 2 to "second", 3 to "third", 4 to "fourth",
            5 to "fifth", 6 to "sixth", 7 to "seventh", 8 to "eighth"
        )

        fun phrase(step: GuidanceStep, roads: Boolean = true, language: SpeechLanguage = SpeechLanguage.ENGLISH): String {
            val road = if (roads) step.roadText else null
            if (language == SpeechLanguage.SPANISH) return SpanishPhrases.phrase(step, road)
            val onto = road?.let { " onto $it" } ?: ""
            return when (step.maneuver) {
                Maneuver.TURN_LEFT -> "turn left$onto"
                Maneuver.TURN_RIGHT -> "turn right$onto"
                Maneuver.SLIGHT_LEFT -> "bear left$onto"
                Maneuver.SLIGHT_RIGHT -> "bear right$onto"
                Maneuver.SHARP_LEFT -> "turn sharp left$onto"
                Maneuver.SHARP_RIGHT -> "turn sharp right$onto"
                Maneuver.KEEP_LEFT -> "keep left$onto"
                Maneuver.KEEP_RIGHT -> "keep right$onto"
                Maneuver.FORK_LEFT -> "keep left at the fork$onto"
                Maneuver.FORK_RIGHT -> "keep right at the fork$onto"
                Maneuver.RAMP_LEFT -> "take the exit on the left$onto"
                Maneuver.RAMP_RIGHT -> "take the exit on the right$onto"
                Maneuver.MERGE -> "merge$onto"
                Maneuver.U_TURN_LEFT, Maneuver.U_TURN_RIGHT -> "make a U-turn"
                Maneuver.ROUNDABOUT_CLOCKWISE, Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE -> {
                    val word = step.roundaboutExit?.let { ordinals[it] }
                    val exit = if (word != null) {
                        "take the $word exit" + (step.roundaboutDirection?.let { ", ${heading(it)}" } ?: "")
                    } else {
                        roundabout(step.roundaboutDirection)
                    }
                    "at the roundabout, $exit" + (road?.let { ", towards $it" } ?: "")
                }
                Maneuver.FERRY -> "take the ferry"
                Maneuver.FERRY_TRAIN -> "take the train ferry"
                Maneuver.ARRIVAL -> "you will arrive at your destination"
                Maneuver.STRAIGHT -> "continue straight$onto"
                Maneuver.UNSUPPORTED -> "follow the route"
            }
        }

        private fun heading(direction: RoundaboutDirection): String = when (direction) {
            RoundaboutDirection.STRAIGHT -> "straight on"
            RoundaboutDirection.LEFT -> "to the left"
            RoundaboutDirection.RIGHT -> "to the right"
            RoundaboutDirection.SLIGHT_LEFT -> "bearing left"
            RoundaboutDirection.SLIGHT_RIGHT -> "bearing right"
            RoundaboutDirection.SHARP_LEFT -> "sharp left"
            RoundaboutDirection.SHARP_RIGHT -> "sharp right"
            RoundaboutDirection.U_TURN -> "all the way round"
        }

        private fun roundabout(direction: RoundaboutDirection?): String = when (direction) {
            RoundaboutDirection.STRAIGHT -> "go straight on"
            RoundaboutDirection.LEFT -> "take the exit on the left"
            RoundaboutDirection.RIGHT -> "take the exit on the right"
            RoundaboutDirection.SLIGHT_LEFT -> "bear left"
            RoundaboutDirection.SLIGHT_RIGHT -> "bear right"
            RoundaboutDirection.SHARP_LEFT -> "take the sharp left exit"
            RoundaboutDirection.SHARP_RIGHT -> "take the sharp right exit"
            RoundaboutDirection.U_TURN -> "go all the way round"
            null -> "take your exit"
        }

        fun spoken(metres: Int, language: SpeechLanguage = SpeechLanguage.ENGLISH): String {
            val spanish = language == SpeechLanguage.SPANISH
            if (metres < 975) {
                val rounded = maxOf(50, (metres / 50.0).roundHalfAwayFromZeroToInt() * 50)
                return "$rounded ${if (spanish) "metros" else "metres"}"
            }
            val km = (metres / 100.0).roundHalfAwayFromZero() / 10.0
            val unit = if (spanish) "kilómetro" else "kilometre"
            if (km == km.roundHalfAwayFromZero()) {
                val whole = km.toInt()
                return if (whole == 1) "1 $unit" else "$whole ${unit}s"
            }
            val number = String.format(Locale.ROOT, "%.1f", km)
            return "${if (spanish) number.replace('.', ',') else number} ${unit}s"
        }
    }
}
