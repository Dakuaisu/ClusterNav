package com.clusternav.core.drivers

import com.clusternav.core.protocol.Maneuver
import java.math.BigDecimal
import java.text.Normalizer
import java.util.Locale
import kotlin.math.round
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class HeroDriver : ClusterDriver {
    override val profile: ClusterProfile = ClusterProfile.hero
    override val keepaliveInterval: Duration = 3.seconds
    override val keepaliveOnlyWhenQuiet: Boolean = true
    override val repeatInterval: Duration = 800.milliseconds

    override fun display(guidance: ClusterGuidance): ClusterDisplay? {
        val clk = ClusterClock(guidance.arrivalHour24, guidance.arrivalMinute, 0)
        return when (guidance.phase) {
            ClusterGuidance.Phase.REROUTING -> ClusterDisplay(
                "Finding a new route",
                packets = listOf(navigation('B', 0, null, 0, ""))
            )
            ClusterGuidance.Phase.ARRIVED -> ClusterDisplay(
                "Destination",
                packets = listOf(navigation('H', 0, clk, 0, ""))
            )
            ClusterGuidance.Phase.TURN -> letter(guidance.maneuver)?.let { ch ->
                ClusterDisplay(
                    guidance.maneuver.name,
                    packets = listOf(navigation(ch, guidance.stepMetres, clk, guidance.remainingMetres, guidance.roadText.orEmpty()))
                )
            }
        }
    }

    override val clear: List<ByteArray>
        get() = listOf(navigation('G', 0, null, 0, ""), phone(batteryBars = 2))

    override fun keepalive(clock: ClusterClock, batteryBars: Int): ByteArray = phone(batteryBars)

    override fun session(key: ByteArray?): ClusterSession = HeroSession()

    companion object {
        fun letter(maneuver: Maneuver): Char? = when (maneuver) {
            Maneuver.STRAIGHT -> 'G'
            Maneuver.TURN_LEFT -> 'I'
            Maneuver.TURN_RIGHT -> 'J'
            Maneuver.SLIGHT_LEFT -> 'C'
            Maneuver.SLIGHT_RIGHT -> 'D'
            Maneuver.SHARP_LEFT -> 'E'
            Maneuver.SHARP_RIGHT -> 'F'
            Maneuver.U_TURN_LEFT -> 'O'
            Maneuver.U_TURN_RIGHT -> 'P'
            Maneuver.KEEP_LEFT, Maneuver.FORK_LEFT -> 'Q'
            Maneuver.KEEP_RIGHT, Maneuver.FORK_RIGHT -> 'R'
            Maneuver.RAMP_LEFT -> 'K'
            Maneuver.RAMP_RIGHT -> 'L'
            Maneuver.FERRY -> 'Y'
            Maneuver.ARRIVAL -> 'H'
            Maneuver.ROUNDABOUT_CLOCKWISE, Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE,
            Maneuver.MERGE, Maneuver.FERRY_TRAIN, Maneuver.UNSUPPORTED -> null
        }

        fun distance(metres: Int): String {
            val m = metres.coerceIn(0, 9_999_000)
            if (m >= 975) return pad(kilometres(m) + " ") + "k"
            val step = when {
                m <= 100 -> 5
                m <= 300 -> 10
                else -> 50
            }
            val rounded = maxOf((m.toDouble() / step.toDouble()).roundToInt() * step, step)
            return pad("$rounded ") + "1"
        }

        fun remaining(metres: Int): String {
            val m = metres.coerceIn(0, 9_999_000)
            return if (m <= 999) pad("$m") + "1" else pad(kilometres(m)) + "k"
        }

        private fun kilometres(m: Int): String {
            val km = m.toDouble() / 1_000.0
            if (m > 9_500) return round(km).toInt().toString()
            // Exact sign of (km * 1000 - m) without relying on Math.fma (API 33+).
            val lean = BigDecimal(km).multiply(BigDecimal.valueOf(1_000L)).subtract(BigDecimal.valueOf(m.toLong())).signum()
            val tenths = m / 100
            val up = m % 100 > 50 || (m % 100 == 50 && (lean > 0 || (lean == 0 && tenths % 2 == 1)))
            val shown = tenths + if (up) 1 else 0
            return if (shown % 10 == 0) "${shown / 10}" else "${shown / 10}.${shown % 10}"
        }

        private fun pad(text: String): String =
            "0".repeat(maxOf(5 - text.length, 0)) + text

        // A forward slash resets the Hero dashboard to its start page.
        fun road(name: String): String {
            val folded = Normalizer.normalize(name, Normalizer.Form.NFD)
                .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            val sb = StringBuilder(folded.length)
            for (ch in folded) {
                val allowed = (ch.code < 128 && ch.isLetterOrDigit()) || ch in ".,-"
                sb.append(if (allowed) ch else ' ')
            }
            val text = sb.toString()
                .split(' ')
                .filter { it.isNotEmpty() }
                .joinToString(" ")
                .take(18)
                .trim()
            return text + "~".repeat(18 - text.length)
        }

        fun navigation(letter: Char, step: Int, clock: ClusterClock?, remaining: Int, road: String): ByteArray {
            val still = letter == 'G' || letter == 'H'
            val time = clock?.let {
                String.format(Locale.ROOT, "%02d%s%02d", it.hour12, if (it.isPM) "p" else "a", it.clampedMinute)
            } ?: "00a00"
            return frame("1$letter" + (if (still) "000001" else distance(step)) + time + "m000" + remaining(remaining) + "~~~~~04" + road(road))
        }

        fun phone(batteryBars: Int): ByteArray =
            frame("3${batteryBars.coerceIn(0, 4)}0" + "~".repeat(18))

        private fun frame(body: String): ByteArray {
            val content = body.toByteArray(Charsets.UTF_8)
            val out = ByteArray(content.size + 2)
            out[0] = 0x0A
            content.copyInto(out, destinationOffset = 1)
            out[out.lastIndex] = 0x0A
            return out
        }
    }
}

class HeroSession : ClusterSession {
    override fun start(): List<ClusterStep> = listOf(
        ClusterStep.Listen(BIKE_CREDITS),
        ClusterStep.Listen(DATA),
        ClusterStep.Write(byteArrayOf(10), CREDITS, response = true),
        ClusterStep.Ready
    )

    override fun received(bytes: ByteArray, characteristic: String): List<ClusterStep> =
        if (characteristic.equals(DATA, ignoreCase = true)) {
            listOf(ClusterStep.Write(byteArrayOf(1), CREDITS, response = true))
        } else {
            emptyList()
        }

    companion object {
        const val DATA = "B792A4BB-DB87-436A-9066-DB63C5FB3F00"
        const val CREDITS = "F535DD6E-7975-4ABD-9719-491E38A81179"
        const val BIKE_CREDITS = "36E8614B-2DED-45C1-9AD3-C9F59A01F21E"
    }
}
