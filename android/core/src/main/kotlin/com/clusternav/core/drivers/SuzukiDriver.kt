package com.clusternav.core.drivers

import com.clusternav.core.protocol.GeneralStatusEncoder
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.protocol.RoundaboutDirection
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

data class SuzukiModel(
    val family: Family,
    val name: String,
    val code: String,
    internal val usesAccessIcons: Boolean
) {
    enum class Family { A, B }

    companion object {
        private data class Spec(val code: String, val name: String, val access: Boolean)

        private val known = listOf(
            Spec("BS4", "Access", true),
            Spec("AS21", "Access", true),
            Spec("AS01", "Access 125", false),
            Spec("AS02", "Access 125", false),
            Spec("AS11", "Burgman Street", false),
            Spec("AS12", "Burgman Street", false),
            Spec("BS11", "Burgman Street", false),
            Spec("BS12", "Burgman Street", false),
            Spec("BS21", "Avenis", false),
            Spec("BS22", "Avenis", false),
            Spec("BS31", "Burgman Street EX", false),
            Spec("BS32", "Burgman Street EX", false),
            Spec("BS51", "Burgman Street", true),
            Spec("BM01", "V-Strom SX", false),
            Spec("BM11", "Gixxer", false),
            Spec("BM21", "Gixxer 250", false),
            Spec("BM22", "Gixxer 250", false)
        )

        fun fromName(name: String?): SuzukiModel? {
            val clean = name?.trim()?.uppercase(Locale.ROOT) ?: return null
            if (clean.length != 12 || !clean.startsWith("S")) return null
            val rest = clean.drop(1)
            val spec = known.firstOrNull { rest.startsWith(it.code) } ?: return null
            return SuzukiModel(
                family = if (spec.code.startsWith("A")) Family.A else Family.B,
                name = spec.name,
                code = spec.code,
                usesAccessIcons = spec.access
            )
        }
    }
}

internal object SuzukiFrame {
    const val LENGTH = 30

    fun make(type: Char, family: SuzukiModel.Family, fill: (ByteArray) -> Unit): ByteArray {
        val b = ByteArray(LENGTH)
        b[0] = 0xA5.toByte()
        b[1] = type.code.toByte()
        fill(b)
        var sum = 0
        for (i in 1..27) sum = (sum + (b[i].toInt() and 0xFF)) and 0xFF
        b[28] = (if (family == SuzukiModel.Family.A) 255 - sum else sum).toByte()
        b[29] = 0x7F
        return b
    }

    fun put(text: String, offset: Int, into: ByteArray) {
        val bytes = text.toByteArray(Charsets.UTF_8)
        for (i in bytes.indices) {
            if (offset + i < into.size) into[offset + i] = bytes[i]
        }
    }

    fun distance(metres: Int): Pair<String, String> {
        val m = maxOf(metres, 0)
        return when {
            m < 1_000 -> String.format(Locale.ROOT, "%04d", m) to "M"
            m < 100_000 -> String.format(Locale.ROOT, "%02d.%d", m / 1_000, (m / 100) % 10) to "K"
            else -> String.format(Locale.ROOT, "%04d", minOf(m / 1_000, 9_999)) to "K"
        }
    }
}

class SuzukiDriver(val model: SuzukiModel) : ClusterDriver {
    override val profile: ClusterProfile = ClusterProfile.suzuki
    override val keepaliveInterval: Duration = 2.seconds
    override val repeatInterval: Duration = 800.milliseconds

    fun icon(g: ClusterGuidance): Int? = when (g.maneuver) {
        Maneuver.TURN_LEFT -> 1
        Maneuver.SHARP_LEFT -> 2
        Maneuver.SLIGHT_LEFT -> 3
        Maneuver.TURN_RIGHT -> 4
        Maneuver.SHARP_RIGHT -> 5
        Maneuver.SLIGHT_RIGHT -> 6
        Maneuver.U_TURN_LEFT -> 7
        Maneuver.STRAIGHT -> STRAIGHT
        Maneuver.ARRIVAL -> DESTINATION
        Maneuver.RAMP_RIGHT -> 10
        Maneuver.RAMP_LEFT -> if (model.usesAccessIcons) 38 else 44
        Maneuver.KEEP_LEFT, Maneuver.FORK_LEFT -> 27
        Maneuver.KEEP_RIGHT, Maneuver.FORK_RIGHT -> 28
        Maneuver.U_TURN_RIGHT -> 39
        Maneuver.FERRY -> 43
        Maneuver.ROUNDABOUT_CLOCKWISE -> when (g.roundaboutDirection) {
            RoundaboutDirection.SHARP_LEFT -> 20
            RoundaboutDirection.LEFT -> 21
            RoundaboutDirection.SLIGHT_LEFT -> 22
            RoundaboutDirection.STRAIGHT -> 23
            RoundaboutDirection.SLIGHT_RIGHT -> 24
            RoundaboutDirection.RIGHT -> 25
            RoundaboutDirection.SHARP_RIGHT, RoundaboutDirection.U_TURN -> 26
            null -> null
        }
        Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE, Maneuver.MERGE, Maneuver.FERRY_TRAIN, Maneuver.UNSUPPORTED -> null
    }

    override fun display(guidance: ClusterGuidance): ClusterDisplay? = when (guidance.phase) {
        ClusterGuidance.Phase.REROUTING -> ClusterDisplay(
            name = "Finding a new route",
            packets = listOf(navigation(WARNING, 0, 0, null, status = "2"))
        )
        ClusterGuidance.Phase.ARRIVED -> ClusterDisplay(
            name = "Destination",
            packets = listOf(navigation(DESTINATION, 0, 0, guidance.arrivalHour24 to guidance.arrivalMinute, status = "5"))
        )
        ClusterGuidance.Phase.TURN -> icon(guidance)?.let { id ->
            ClusterDisplay(
                name = guidance.maneuver.name,
                packets = listOf(
                    navigation(
                        id,
                        (guidance.stepMetres / 10) * 10,
                        guidance.remainingMetres,
                        guidance.arrivalHour24 to guidance.arrivalMinute
                    )
                )
            )
        }
    }

    fun navigation(
        icon: Int,
        step: Int,
        remaining: Int,
        arrival: Pair<Int, Int>?,
        status: String = "1",
        active: Boolean = true
    ): ByteArray = SuzukiFrame.make('1', model.family) { b ->
        for (i in 2..27) b[i] = 0xFF.toByte()
        b[2] = icon.toByte()
        val near = SuzukiFrame.distance(step)
        val far = SuzukiFrame.distance(remaining)
        SuzukiFrame.put(near.first + near.second, 4, b)
        val timeText = arrival?.let { (h24, m) ->
            val clk = ClusterClock(h24, m, 0)
            String.format(Locale.ROOT, "%02d%02d%s", clk.hour12, clk.clampedMinute, if (clk.isPM) "PM" else "AM")
        } ?: "000000"
        SuzukiFrame.put(timeText, 9, b)
        SuzukiFrame.put(far.first + far.second, 18, b)
        SuzukiFrame.put(status + if (active) "1" else "0", 23, b)
    }

    override val clear: List<ByteArray>
        get() = List(10) { navigation(STRAIGHT, 0, 0, null, active = false) }

    override fun greeting(firstTime: Boolean, clock: ClusterClock): List<ByteArray> =
        listOf(hello("Rider", firstTime))

    fun hello(name: String, firstTime: Boolean): ByteArray = SuzukiFrame.make('6', model.family) { b ->
        val bytes = GeneralStatusEncoder.utf8Prefix(name, 20)
        SuzukiFrame.put(String(bytes, Charsets.UTF_8), 2, b)
        for (i in 22..26) b[i] = 0xFF.toByte()
        SuzukiFrame.put(if (firstTime) "F" else "R", 27, b)
    }

    override fun keepalive(clock: ClusterClock, batteryBars: Int): ByteArray =
        status(clock, batteryBars, signalBars = 3)

    fun status(clock: ClusterClock, batteryBars: Int, signalBars: Int): ByteArray =
        SuzukiFrame.make('3', model.family) { b ->
            for (i in 2..27) b[i] = 0xFF.toByte()
            SuzukiFrame.put("${batteryBars.coerceIn(0, 3)}N", 2, b)
            b[7] = if (signalBars == 0 && model.family == SuzukiModel.Family.B) {
                0
            } else {
                (0x30 + signalBars.coerceIn(0, 3)).toByte()
            }
            SuzukiFrame.put(String.format(Locale.ROOT, "%02d%02d%02dNN", clock.hour12, clock.clampedMinute, clock.clampedSecond), 8, b)
            if (model.family == SuzukiModel.Family.B) {
                b[21] = 0
                b[22] = 0
                b[23] = 1
            }
        }

    companion object {
        const val STRAIGHT = 8
        const val DESTINATION = 9
        const val WARNING = 46
    }
}
