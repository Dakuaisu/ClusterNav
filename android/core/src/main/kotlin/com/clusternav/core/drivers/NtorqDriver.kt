package com.clusternav.core.drivers

import com.clusternav.core.protocol.Maneuver
import java.text.Normalizer
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class NtorqDriver : ClusterDriver {
    override val profile: ClusterProfile = ClusterProfile.tvs
    override val keepaliveInterval: Duration = 2.seconds
    override val repeatInterval: Duration = 1500.milliseconds

    override fun display(guidance: ClusterGuidance): ClusterDisplay? {
        val code: Int
        val words: String
        when (guidance.phase) {
            ClusterGuidance.Phase.REROUTING -> return message("REROUTING", "", arrow = 7, step = 0, remaining = 0, minutes = 0)
            ClusterGuidance.Phase.ARRIVED -> return message("ARRIVED", "", arrow = 8, step = 0, remaining = 0, minutes = 0)
            ClusterGuidance.Phase.TURN -> {
                if (guidance.maneuver == Maneuver.ROUNDABOUT_CLOCKWISE || guidance.maneuver == Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE) {
                    val exit = guidance.roundaboutExit?.takeIf { it in 1..9 } ?: return null
                    code = 7
                    words = "RNDABT X$exit"
                } else {
                    val mapped = arrow(guidance.maneuver) ?: return null
                    code = mapped.first
                    words = mapped.second
                }
            }
        }
        return message(words, guidance.roadText.orEmpty(), code, guidance.stepMetres, guidance.remainingMetres, guidance.remainingMinutes)
    }

    private fun message(
        first: String,
        second: String,
        arrow: Int,
        step: Int,
        remaining: Int,
        minutes: Int
    ): ClusterDisplay {
        val cleanedSecond = clean(second)
        val wordFrames = ArrayList<ByteArray>(2)
        wordFrames.add(text(first, 0x4F))
        if (cleanedSecond.isNotEmpty()) wordFrames.add(text(cleanedSecond, 0x50))
        return ClusterDisplay(
            name = first,
            words = wordFrames,
            packets = listOf(control(step, minutes, remaining, arrow, if (cleanedSecond.isEmpty()) 1 else 2, active = true))
        )
    }

    override val clear: List<ByteArray>
        get() = listOf(control(0, 0, 0, 7, 1, active = false))

    override fun greeting(firstTime: Boolean, clock: ClusterClock): List<ByteArray> =
        listOf(keepalive(clock, batteryBars = 4))

    override fun keepalive(clock: ClusterClock, batteryBars: Int): ByteArray {
        val b = ByteArray(20)
        b[0] = 0x5B
        b[1] = 0x4A
        b[2] = ((4 shl 4) or batteryBars.coerceIn(0, 9)).toByte()
        b[5] = 2
        b[6] = clock.hour12.toByte()
        b[7] = clock.clampedMinute.toByte()
        b[8] = clock.clampedSecond.toByte()
        b[9] = if (clock.isPM) 1 else 0
        b[12] = clock.clampedDay.toByte()
        b[13] = clock.clampedMonth.toByte()
        b[14] = (clock.clampedYear % 100).toByte()
        b[19] = 0xFF.toByte()
        return b
    }

    override fun refusal(bytes: ByteArray): String? {
        if (bytes.size >= 18) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if ((b0 == 0x9A || b0 == 0x9B) && b1 == 0xF2) {
                return "This TVS dashboard only accepts the TVS Connect app."
            }
        }
        return null
    }

    companion object {
        fun arrow(maneuver: Maneuver): Pair<Int, String>? = when (maneuver) {
            Maneuver.TURN_LEFT -> 0 to "TURN LEFT"
            Maneuver.SHARP_LEFT -> 1 to "SHARP LEFT"
            Maneuver.SLIGHT_LEFT, Maneuver.KEEP_LEFT, Maneuver.FORK_LEFT, Maneuver.RAMP_LEFT -> 2 to "KEEP LEFT"
            Maneuver.TURN_RIGHT -> 3 to "TURN RIGHT"
            Maneuver.SHARP_RIGHT -> 4 to "SHARP RT"
            Maneuver.SLIGHT_RIGHT, Maneuver.KEEP_RIGHT, Maneuver.FORK_RIGHT, Maneuver.RAMP_RIGHT -> 5 to "KEEP RIGHT"
            Maneuver.U_TURN_LEFT, Maneuver.U_TURN_RIGHT -> 6 to "U-TURN"
            Maneuver.STRAIGHT -> 7 to "STRAIGHT"
            Maneuver.ARRIVAL -> 8 to "ARRIVING"
            Maneuver.ROUNDABOUT_CLOCKWISE, Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE,
            Maneuver.MERGE, Maneuver.FERRY, Maneuver.FERRY_TRAIN, Maneuver.UNSUPPORTED -> null
        }

        fun control(step: Int, minutes: Int, remaining: Int, arrow: Int, rows: Int, active: Boolean): ByteArray {
            val b = ByteArray(20)
            b[0] = 0x5A
            b[1] = 0x4E
            val s = step.coerceIn(0, 0xFFFF)
            val min = minutes.coerceIn(0, 0xFFFF)
            val rem = (if (remaining <= 0) s else remaining).coerceIn(0, 0xFFFFFF)
            b[2] = (s ushr 8).toByte()
            b[3] = (s and 0xFF).toByte()
            b[4] = (min ushr 8).toByte()
            b[5] = (min and 0xFF).toByte()
            b[6] = (rem ushr 16).toByte()
            b[7] = ((rem ushr 8) and 0xFF).toByte()
            b[8] = (rem and 0xFF).toByte()
            b[9] = arrow.toByte()
            b[10] = rows.toByte()
            b[11] = if (active) 1 else 0
            b[19] = 0xFF.toByte()
            return b
        }

        fun text(text: String, id: Int): ByteArray {
            val b = ByteArray(20)
            b[0] = 0x5B
            b[1] = id.toByte()
            val bytes = clean(text).toByteArray(Charsets.UTF_8)
            bytes.copyInto(b, destinationOffset = 2, endIndex = minOf(bytes.size, 17))
            b[19] = 0xFF.toByte()
            return b
        }

        fun clean(text: String): String {
            val folded = Normalizer.normalize(text, Normalizer.Form.NFD)
                .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            val sb = StringBuilder(folded.length)
            for (ch in folded) {
                val allowed = ch.code < 128 && (ch.isLetterOrDigit() || ch in "+-<>^")
                sb.append(if (allowed) ch else ' ')
            }
            return sb.toString()
                .split(' ')
                .filter { it.isNotEmpty() }
                .joinToString(" ")
                .take(17)
                .trim()
        }
    }
}
