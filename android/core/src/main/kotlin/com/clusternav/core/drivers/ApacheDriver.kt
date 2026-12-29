package com.clusternav.core.drivers

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class ApacheDriver : ClusterDriver {
    override val profile: ClusterProfile = ClusterProfile.tvs
    override val keepaliveInterval: Duration = 2.seconds
    override val repeatInterval: Duration = 1500.milliseconds

    override fun display(guidance: ClusterGuidance): ClusterDisplay? = when (guidance.phase) {
        ClusterGuidance.Phase.REROUTING -> null
        ClusterGuidance.Phase.ARRIVED -> shown(8, "ARRIVED", guidance)
        ClusterGuidance.Phase.TURN -> NtorqDriver.arrow(guidance.maneuver)?.let { (code, words) ->
            shown(code, words, guidance)
        }
    }

    private fun shown(arrow: Int, words: String, g: ClusterGuidance): ClusterDisplay {
        val arrived = g.phase == ClusterGuidance.Phase.ARRIVED
        val step = if (arrived) 0 else g.stepMetres
        val minutes = if (arrived) 0 else g.remainingMinutes
        val metres = if (arrived) 0 else g.remainingMetres
        return ClusterDisplay(
            name = words,
            words = listOf(seal(NtorqDriver.text(words, 0x4F))),
            packets = listOf(seal(control(step, minutes, metres, arrow, arrived)))
        )
    }

    override val clear: List<ByteArray>
        get() {
            val packet = ByteArray(20)
            packet[0] = 0x5A
            packet[1] = 0x4E
            packet[19] = 0xFF.toByte()
            return listOf(seal(packet))
        }

    override fun greeting(firstTime: Boolean, clock: ClusterClock): List<ByteArray> =
        listOf(keepalive(clock, batteryBars = 4))

    override fun keepalive(clock: ClusterClock, batteryBars: Int): ByteArray {
        val b = NtorqDriver().keepalive(clock, batteryBars)
        b[3] = 0x78
        b[5] = 0
        b[11] = 4
        return seal(b, checksum = false)
    }

    override fun refusal(bytes: ByteArray): String? = NtorqDriver().refusal(bytes)

    companion object {
        fun seal(packet: ByteArray, checksum: Boolean = true): ByteArray {
            val b = packet.copyOf()
            if (checksum) {
                var sum = 0
                for (i in 0..17) sum = (sum + (b[i].toInt() and 0xFF)) and 0xFF
                b[18] = (255 - sum).toByte()
            }
            for (i in 2..18) b[i] = (b[i].toInt() xor 0xEB).toByte()
            return b
        }

        fun control(step: Int, minutes: Int, remaining: Int, arrow: Int, arrived: Boolean = false): ByteArray {
            val b = NtorqDriver.control(step, minutes, remaining, arrow, rows = 1, active = true)
            b[11] = if (arrived) 0 else 0xFF.toByte()
            b[14] = when {
                step >= 1_000 -> 5
                step < 65 && arrow in 0..2 -> 3
                step < 65 && arrow in 3..5 -> 4
                else -> 1
            }.toByte()
            return b
        }
    }
}
