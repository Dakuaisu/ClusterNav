package com.clusternav.core.drivers

import com.clusternav.core.protocol.Maneuver
import java.text.Normalizer
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class MVAgustaDriver : ClusterDriver {
    override val profile: ClusterProfile = ClusterProfile.mvAgusta
    override val keepaliveInterval: Duration = 15.seconds
    override val keepaliveOnlyWhenQuiet: Boolean = true
    override val repeatInterval: Duration = 1.seconds

    override fun display(guidance: ClusterGuidance): ClusterDisplay? {
        if (guidance.phase == ClusterGuidance.Phase.REROUTING) {
            return ClusterDisplay("Finding a new route", packets = listOf(frame("RENAVI", "", "", "")))
        }
        val arrived = guidance.phase == ClusterGuidance.Phase.ARRIVED
        val iconName = if (arrived) "Finish" else icon(guidance) ?: return null
        val road = if (arrived) "" else plain(guidance.roadText.orEmpty())
        fun left(v: Int) = if (arrived) "0" else maxOf(v, 0).toString()
        return ClusterDisplay(
            name = iconName,
            opening = listOf(
                frame("DEST", "", "0.000000", "0.000000"),
                frame("REM", "", left(guidance.remainingMetres), "")
            ),
            words = listOf(
                frame("SM1", "${guidance.arrivalHour24 * 60 + guidance.arrivalMinute}", left(guidance.remainingMinutes), "")
            ),
            packets = listOf(
                frame("NAVI", iconName, if (road.isEmpty()) "" else "$road\n", road),
                frame("SM", "0", left(guidance.remainingMetres), left(guidance.stepMetres))
            )
        )
    }

    override val clear: List<ByteArray>
        get() = listOf(frame("FINISH", "", "", ""))

    override fun keepalive(clock: ClusterClock, batteryBars: Int): ByteArray =
        frame("PING", "", "", "")

    companion object {
        fun frame(command: String, vararg fields: String): ByteArray {
            val body = buildString {
                append('\r')
                append(command)
                for (f in fields) {
                    append('\u001E')
                    append(f)
                }
                append('\r')
            }
            return body.toByteArray(Charsets.UTF_8)
        }

        fun icon(g: ClusterGuidance): String? = when (g.maneuver) {
            Maneuver.STRAIGHT -> "straight"
            Maneuver.TURN_LEFT, Maneuver.SHARP_LEFT -> "turn-left"
            Maneuver.TURN_RIGHT, Maneuver.SHARP_RIGHT -> "turn-right"
            Maneuver.SLIGHT_LEFT, Maneuver.KEEP_LEFT, Maneuver.FORK_LEFT, Maneuver.RAMP_LEFT -> "turn-slight-left"
            Maneuver.SLIGHT_RIGHT, Maneuver.KEEP_RIGHT, Maneuver.FORK_RIGHT, Maneuver.RAMP_RIGHT -> "turn-slight-right"
            Maneuver.U_TURN_LEFT -> "uturn-left"
            Maneuver.U_TURN_RIGHT -> "uturn-right"
            Maneuver.ROUNDABOUT_CLOCKWISE, Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE -> {
                val exit = g.roundaboutExit?.takeIf { it in 1..12 } ?: return null
                "roundabout-${if (g.maneuver == Maneuver.ROUNDABOUT_CLOCKWISE) "left" else "right"}-$exit"
            }
            Maneuver.ARRIVAL -> "Finish"
            Maneuver.MERGE, Maneuver.FERRY, Maneuver.FERRY_TRAIN, Maneuver.UNSUPPORTED -> null
        }

        private fun plain(text: String): String {
            val folded = Normalizer.normalize(text, Normalizer.Form.NFD)
                .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            return folded.filter { it.code in 0x20 until 0x7F }.take(35)
        }
    }
}
