package com.clusternav.core.drivers

import com.clusternav.core.protocol.Maneuver
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal object TripperFrame {
    const val LENGTH = 20

    fun make(start: ByteArray): ByteArray {
        val content = ByteArray(18)
        start.copyInto(content, endIndex = minOf(start.size, 18))
        val crc = crc16(content)
        val out = ByteArray(LENGTH)
        content.copyInto(out)
        out[18] = (crc ushr 8).toByte()
        out[19] = (crc and 0xFF).toByte()
        return out
    }

    fun crc16(bytes: ByteArray): Int {
        var crc = 0xFFFF
        for (byte in bytes) {
            crc = crc xor ((byte.toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if ((crc and 0x8000) != 0) ((crc shl 1) xor 0x1021) and 0xFFFF else (crc shl 1) and 0xFFFF
            }
        }
        return crc
    }

    fun isValid(bytes: ByteArray): Boolean =
        bytes.size == LENGTH && make(bytes.copyOfRange(0, 18)).contentEquals(bytes)

    val ping: ByteArray get() = make(byteArrayOf(0x03))
    val showPin: ByteArray get() = make(byteArrayOf(0x21, 0x01))
    val resume: ByteArray get() = make(byteArrayOf(0x21, 0x00))
    val askIdentity: ByteArray get() = make(byteArrayOf(0x30))

    fun pin(digits: String): ByteArray? {
        if (digits.length != 6) return null
        val payload = ByteArray(7)
        payload[0] = 0x20
        for (i in 0 until 6) {
            val v = Character.getNumericValue(digits[i])
            if (v !in 0..9) return null
            payload[1 + i] = (0x30 + v).toByte()
        }
        return make(payload)
    }

    fun time(clock: ClusterClock): ByteArray = make(
        byteArrayOf(
            0x50,
            (clock.hour12 or if (clock.isPM) 0x80 else 0x40).toByte(),
            clock.clampedMinute.toByte()
        )
    )

    fun distance(metres: Int): ByteArray {
        val m = maxOf(metres, 0)
        val value = minOf(if (m <= 999) m else m / 100, 0xFEFF)
        return byteArrayOf(
            (value ushr 8).toByte(),
            (value and 0xFF).toByte(),
            if (m <= 999) 1 else 2
        )
    }
}

class TripperDriver : ClusterDriver {
    override val profile: ClusterProfile = ClusterProfile.tripper
    override val keepaliveInterval: Duration = 2.seconds
    override val keepaliveOnlyWhenQuiet: Boolean = true
    override val repeatInterval: Duration = 1.seconds
    override val clearsOnConnect: Boolean = false

    fun icon(g: ClusterGuidance): Int? = when (g.maneuver) {
        Maneuver.ARRIVAL -> 0x00
        Maneuver.STRAIGHT -> 0x09
        Maneuver.TURN_LEFT -> 0x14
        Maneuver.TURN_RIGHT -> 0x15
        Maneuver.SHARP_LEFT -> 0x16
        Maneuver.SHARP_RIGHT -> 0x17
        Maneuver.SLIGHT_LEFT -> 0x18
        Maneuver.SLIGHT_RIGHT -> 0x19
        Maneuver.KEEP_LEFT -> 0x28
        Maneuver.KEEP_RIGHT -> 0x27
        Maneuver.FORK_LEFT -> 0x06
        Maneuver.FORK_RIGHT -> 0x05
        Maneuver.RAMP_LEFT -> 0x2E
        Maneuver.RAMP_RIGHT -> 0x2D
        Maneuver.MERGE -> 0x1B
        Maneuver.U_TURN_RIGHT -> 0x1A
        Maneuver.U_TURN_LEFT -> 0x3D
        Maneuver.FERRY -> 0x3E
        Maneuver.FERRY_TRAIN -> 0x3F
        Maneuver.ROUNDABOUT_CLOCKWISE -> g.roundaboutExit?.takeIf { it in 1..9 }?.let { 0x0B + it - 1 }
        Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE -> g.roundaboutExit?.takeIf { it in 1..9 }?.let { 0x32 + it - 1 }
        Maneuver.UNSUPPORTED -> null
    }

    override fun display(guidance: ClusterGuidance): ClusterDisplay? = when (guidance.phase) {
        ClusterGuidance.Phase.REROUTING -> ClusterDisplay("Finding a new route", packets = clear)
        ClusterGuidance.Phase.ARRIVED -> ClusterDisplay("Destination", packets = listOf(navigation(0x00, 0, 0)))
        ClusterGuidance.Phase.TURN -> icon(guidance)?.let { id ->
            ClusterDisplay(guidance.maneuver.name, packets = listOf(navigation(id, guidance.stepMetres, guidance.remainingMetres)))
        }
    }

    override val clear: List<ByteArray>
        get() = listOf(TripperFrame.make(byteArrayOf(0x10, 0x11, 0x1C)))

    override fun keepalive(clock: ClusterClock, batteryBars: Int): ByteArray = TripperFrame.ping

    companion object {
        fun emphasis(metres: Int): Int = when {
            metres <= 10 -> 0x50
            metres <= 20 -> 0x40
            metres <= 45 -> 0x30
            metres <= 70 -> 0x20
            metres <= 95 -> 0x10
            else -> 0
        }

        fun navigation(icon: Int, step: Int, remaining: Int, night: Boolean = false): ByteArray {
            val stepBytes = TripperFrame.distance(step)
            val remBytes = TripperFrame.distance(remaining)
            return TripperFrame.make(
                byteArrayOf(
                    0x10, 0x11, icon.toByte(),
                    stepBytes[0], stepBytes[1], stepBytes[2],
                    (emphasis(step) + if (night) 1 else 0).toByte(),
                    0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x41,
                    remBytes[0], remBytes[1], remBytes[2]
                )
            )
        }
    }
}

class TripperHandshake private constructor(var step: Step) {
    sealed class Step {
        data class NeedsPin(val wasWrong: Boolean) : Step()
        data object CheckingPin : Step()
        data object Done : Step()
    }

    fun enter(digits: String): ByteArray? {
        if (step !is Step.NeedsPin) return null
        val packet = TripperFrame.pin(digits) ?: return null
        step = Step.CheckingPin
        return packet
    }

    fun received(bytes: ByteArray, clock: ClusterClock): List<ByteArray> {
        if (step != Step.CheckingPin || !TripperFrame.isValid(bytes) || (bytes[0].toInt() and 0xFF) != 0x20) {
            return emptyList()
        }
        if ((bytes[1].toInt() and 0xFF) != 0x01) {
            step = Step.NeedsPin(wasWrong = true)
            return listOf(TripperFrame.showPin)
        }
        step = Step.Done
        return listOf(TripperFrame.time(clock), TripperFrame.ping, TripperFrame.askIdentity)
    }

    fun gaveNoAnswer() {
        if (step == Step.CheckingPin) step = Step.NeedsPin(wasWrong = false)
    }

    companion object {
        val keepOpen: ByteArray get() = TripperFrame.ping

        fun begin(paired: Boolean, clock: ClusterClock): Pair<TripperHandshake, List<ByteArray>> =
            if (paired) {
                TripperHandshake(Step.Done) to listOf(TripperFrame.resume, TripperFrame.time(clock), TripperFrame.askIdentity)
            } else {
                TripperHandshake(Step.NeedsPin(wasWrong = false)) to listOf(TripperFrame.showPin)
            }
    }
}
