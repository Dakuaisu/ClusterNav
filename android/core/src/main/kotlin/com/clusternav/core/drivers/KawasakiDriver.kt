package com.clusternav.core.drivers

import com.clusternav.core.protocol.Maneuver
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal object KawasakiFrame {
    const val CONTROL = "ACF1B15C-10F9-4942-A32D-F9E019B95402"
    val notify = listOf(
        "3AABBB34-EAC0-40F5-9D50-3A1EE6787136",
        "02FAD1BD-358E-441C-B296-FE874AF38A7E",
        "5E119EBA-35A7-4463-A7AF-7FA40A302350"
    )

    fun filled(length: Int, start: ByteArray): ByteArray {
        val out = ByteArray(length) { 0xFF.toByte() }
        start.copyInto(out, endIndex = minOf(start.size, length))
        return out
    }

    fun turn(flag: Int, icon: Int, unit: Int, metres: Int): ByteArray {
        val b = filled(35, byteArrayOf(0x14, 0x08, 0x00, 0xFF.toByte(), 0xFF.toByte(), 0x05, 0x70))
        val m = metres.coerceIn(0, 0xFFFFFF)
        b[7] = (flag shl 4).toByte()
        b[13] = (unit shl 4).toByte()
        b[15] = 0x05
        b[16] = 0x71
        b[17] = icon.toByte()
        b[18] = (m ushr 16).toByte()
        b[19] = ((m ushr 8) and 0xFF).toByte()
        b[20] = (m and 0xFF).toByte()
        return b
    }

    fun phone(battery: Int): ByteArray {
        val b = filled(15, byteArrayOf(0x13, 0x0C, 0x00, 0xFF.toByte(), 0xFF.toByte(), 0x05, 0x00))
        b[7] = ((battery shl 4) or 15).toByte()
        b[8] = 0x30
        return b
    }

    val questions: List<ByteArray> = run {
        val service = filled(45, byteArrayOf(0x1E, 0x2A, 0x01, 0xFF.toByte(), 0xFF.toByte(), 0x05, 0x0C, 0x00))
        service[15] = 0x05; service[16] = 0x0D; service[17] = 0x00
        service[25] = 0x05; service[26] = 0x0E; service[27] = 0x00
        listOf(
            byteArrayOf(0x03, 0, 0),
            byteArrayOf(0x40, 0, 0),
            byteArrayOf(0x1A, 0, 0),
            byteArrayOf(0x1D, 0, 0),
            byteArrayOf(0x47, 0, 0),
            byteArrayOf(0x41, 0, 0),
            filled(15, byteArrayOf(0x1B, 0x0C, 0x00, 0xFF.toByte(), 0xFF.toByte(), 0x05, 0x0A, 0x00)),
            filled(45, byteArrayOf(0x48, 0x2A, 0x00, 0xFF.toByte(), 0xFF.toByte(), 0x05, 0x09, 0x00)),
            service,
            byteArrayOf(0x45, 0, 0)
        )
    }
}

class KawasakiDriver : ClusterDriver {
    override val profile: ClusterProfile = ClusterProfile.kawasaki
    override val keepaliveInterval: Duration = 5.seconds
    override val repeatInterval: Duration = 5.seconds

    fun icon(g: ClusterGuidance): Int? = when (g.maneuver) {
        Maneuver.STRAIGHT -> 0
        Maneuver.TURN_LEFT -> 1
        Maneuver.TURN_RIGHT -> 2
        Maneuver.SHARP_LEFT -> 3
        Maneuver.SHARP_RIGHT -> 4
        Maneuver.SLIGHT_LEFT -> 5
        Maneuver.SLIGHT_RIGHT -> 6
        Maneuver.U_TURN_LEFT -> 7
        Maneuver.U_TURN_RIGHT -> 8
        Maneuver.KEEP_LEFT, Maneuver.FORK_LEFT -> 9
        Maneuver.KEEP_RIGHT, Maneuver.FORK_RIGHT -> 10
        Maneuver.RAMP_LEFT -> 14
        Maneuver.RAMP_RIGHT -> 15
        Maneuver.ROUNDABOUT_CLOCKWISE, Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE -> {
            val exit = g.roundaboutExit?.takeIf { it in 1..12 } ?: return null
            (if (g.maneuver == Maneuver.ROUNDABOUT_CLOCKWISE) 17 else 29) + exit
        }
        Maneuver.ARRIVAL -> 43
        Maneuver.MERGE, Maneuver.FERRY, Maneuver.FERRY_TRAIN, Maneuver.UNSUPPORTED -> null
    }

    override fun display(guidance: ClusterGuidance): ClusterDisplay? = when (guidance.phase) {
        ClusterGuidance.Phase.REROUTING -> null
        ClusterGuidance.Phase.ARRIVED -> ClusterDisplay("Destination", packets = listOf(KawasakiFrame.turn(0, 43, 1, 0)))
        ClusterGuidance.Phase.TURN -> icon(guidance)?.let { id ->
            ClusterDisplay(guidance.maneuver.name, packets = listOf(KawasakiFrame.turn(0, id, 1, guidance.stepMetres)))
        }
    }

    override val clear: List<ByteArray>
        get() = listOf(KawasakiFrame.turn(3, 0xFF, 15, 0))

    override fun keepalive(clock: ClusterClock, batteryBars: Int): ByteArray =
        KawasakiFrame.phone(if (batteryBars <= 1) 1 else if (batteryBars <= 3) 2 else 3)

    override fun session(key: ByteArray?): ClusterSession = KawasakiSession()
}

class KawasakiSession : ClusterSession {
    private var next = 0

    override fun start(): List<ClusterStep> =
        KawasakiFrame.notify.map { ClusterStep.Listen(it) } + ClusterStep.Timer(1)

    private fun ask(): List<ClusterStep> {
        if (next >= KawasakiFrame.questions.size) {
            next += 1
            return listOf(ClusterStep.Ready)
        }
        val question = KawasakiFrame.questions[next]
        next += 1
        return listOf(
            ClusterStep.Wait(50),
            ClusterStep.Write(question, KawasakiFrame.CONTROL, response = true),
            ClusterStep.Timer(3_250)
        )
    }

    override fun received(bytes: ByteArray, characteristic: String): List<ClusterStep> {
        if (bytes.isEmpty()) return emptyList()
        val first = bytes[0].toInt() and 0xFF
        if (first == 0x1A && bytes.size >= 14 && ((bytes[12].toInt() and 0xFF) ushr 4) == 15) {
            return listOf(ClusterStep.Refuse("This Kawasaki's dashboard can't show directions."))
        }
        if (next < 1 || next > KawasakiFrame.questions.size) return emptyList()
        val asked = KawasakiFrame.questions[next - 1][0].toInt() and 0xFF
        if (first != asked && !(first == 0x20 && bytes.size > 3 && (bytes[3].toInt() and 0xFF) == asked)) {
            return emptyList()
        }
        return ask()
    }

    override fun timedOut(): List<ClusterStep> =
        if (next <= KawasakiFrame.questions.size) ask() else emptyList()
}
