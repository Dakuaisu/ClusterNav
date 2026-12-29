package com.clusternav.core.drivers

import com.clusternav.core.input.HandlebarButton
import com.clusternav.core.input.HandlebarEvent
import com.clusternav.core.input.HandlebarPress
import com.clusternav.core.protocol.GeneralStatusEncoder
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.protocol.RoundaboutDirection
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

object OpenHUD {
    const val SERVICE = "4D930001-8017-4328-B0A3-AC32B1A2E7DE"
    const val FRAME = "4D930002-8017-4328-B0A3-AC32B1A2E7DE"
    const val EVENTS = "4D930003-8017-4328-B0A3-AC32B1A2E7DE"
}

class OpenHUDDriver : ClusterDriver {
    override val profile: ClusterProfile = ClusterProfile.openHUD
    override val repeatInterval: Duration = 1.seconds
    override val keepaliveInterval: Duration = 2.seconds

    override fun display(guidance: ClusterGuidance): ClusterDisplay? {
        val arrival = guidance.arrivalHour24.coerceIn(0, 23) * 60 + guidance.arrivalMinute.coerceIn(0, 59)
        return when (guidance.phase) {
            ClusterGuidance.Phase.REROUTING -> ClusterDisplay(
                "Finding a new route",
                packets = listOf(arrow(guidance, 2, 0, 0, UNKNOWN_24, UNKNOWN_24, UNKNOWN_16, UNKNOWN_16, 0))
            )
            ClusterGuidance.Phase.ARRIVED -> ClusterDisplay(
                "Destination",
                packets = listOf(arrow(guidance, 3, 21, 0, 0, 0, 0, arrival, 0))
            )
            ClusterGuidance.Phase.TURN -> {
                val iconId = icon(guidance.maneuver) ?: return null
                var exit = 0
                if (guidance.maneuver == Maneuver.ROUNDABOUT_CLOCKWISE || guidance.maneuver == Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE) {
                    val exitNum = guidance.roundaboutExit?.takeIf { it in 1..15 } ?: 0
                    exit = (direction(guidance.roundaboutDirection) shl 4) or exitNum
                }
                val roadBytes = text(guidance.roadText)
                val id = if (roadBytes.isEmpty()) 0 else textId(roadBytes)
                val parts = if (roadBytes.isEmpty()) {
                    emptyList()
                } else {
                    (0 until roadBytes.size step FRAGMENT).map { start ->
                        roadBytes.copyOfRange(start, minOf(start + FRAGMENT, roadBytes.size))
                    }
                }
                val words = parts.mapIndexed { idx, part ->
                    val place = ((parts.size - 1) shl 4) or idx
                    byteArrayOf(0x02, 0, id.toByte(), place.toByte()) + part
                }
                ClusterDisplay(
                    name = guidance.maneuver.name,
                    words = words,
                    packets = listOf(
                        arrow(
                            guidance, 1, iconId, exit,
                            guidance.stepMetres.coerceIn(0, UNKNOWN_24 - 1),
                            guidance.remainingMetres.coerceIn(0, UNKNOWN_24 - 1),
                            guidance.remainingMinutes.coerceIn(0, UNKNOWN_16 - 1),
                            arrival, id
                        )
                    )
                )
            }
        }
    }

    override val clear: List<ByteArray>
        get() = listOf(byteArrayOf(0x04, 0))

    override fun keepalive(clock: ClusterClock, batteryBars: Int): ByteArray =
        keepalive(clock, batteryBars, groupNeedsHelp = false)

    override fun keepalive(clock: ClusterClock, batteryBars: Int, groupNeedsHelp: Boolean): ByteArray =
        byteArrayOf(
            0x03, 0, 1, 0,
            clock.clampedHour24.toByte(),
            clock.clampedMinute.toByte(),
            clock.clampedSecond.toByte(),
            batteryBars.coerceIn(0, 4).toByte(),
            if (groupNeedsHelp) HELP_FLAG.toByte() else 0
        )

    override fun numbered(packet: ByteArray, count: Int): ByteArray {
        if (packet.size <= 1) return packet
        val copy = packet.copyOf()
        copy[1] = (count and 0xFF).toByte()
        return copy
    }

    override fun session(key: ByteArray?): ClusterSession = OpenHUDSession()

    companion object {
        private const val FRAGMENT = 16
        private const val UNKNOWN_24 = 0xFFFFFF
        private const val UNKNOWN_16 = 0xFFFF
        private const val HELP_FLAG = 0x08

        fun icon(maneuver: Maneuver): Int? = when (maneuver) {
            Maneuver.STRAIGHT -> 1
            Maneuver.TURN_LEFT -> 2
            Maneuver.TURN_RIGHT -> 3
            Maneuver.SLIGHT_LEFT -> 4
            Maneuver.SLIGHT_RIGHT -> 5
            Maneuver.SHARP_LEFT -> 6
            Maneuver.SHARP_RIGHT -> 7
            Maneuver.KEEP_LEFT -> 8
            Maneuver.KEEP_RIGHT -> 9
            Maneuver.FORK_LEFT -> 10
            Maneuver.FORK_RIGHT -> 11
            Maneuver.RAMP_LEFT -> 12
            Maneuver.RAMP_RIGHT -> 13
            Maneuver.MERGE -> 14
            Maneuver.U_TURN_LEFT -> 15
            Maneuver.U_TURN_RIGHT -> 16
            Maneuver.ROUNDABOUT_CLOCKWISE -> 17
            Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE -> 18
            Maneuver.FERRY -> 19
            Maneuver.FERRY_TRAIN -> 20
            Maneuver.ARRIVAL -> 21
            Maneuver.UNSUPPORTED -> null
        }

        private fun direction(dir: RoundaboutDirection?): Int = when (dir) {
            null -> 0
            RoundaboutDirection.SHARP_LEFT -> 1
            RoundaboutDirection.LEFT -> 2
            RoundaboutDirection.SLIGHT_LEFT -> 3
            RoundaboutDirection.STRAIGHT -> 4
            RoundaboutDirection.SLIGHT_RIGHT -> 5
            RoundaboutDirection.RIGHT -> 6
            RoundaboutDirection.SHARP_RIGHT -> 7
            RoundaboutDirection.U_TURN -> 8
        }

        fun text(road: String?): ByteArray {
            if (road.isNullOrEmpty()) return ByteArray(0)
            val words = ArrayList<String>()
            val current = StringBuilder()
            var i = 0
            while (i < road.length) {
                val cp = road.codePointAt(i)
                val isBreak = Character.isWhitespace(cp) || Character.isSpaceChar(cp) ||
                    Character.getType(cp) == Character.CONTROL.toInt()
                if (isBreak) {
                    if (current.isNotEmpty()) {
                        words.add(current.toString())
                        current.setLength(0)
                    }
                } else {
                    current.appendCodePoint(cp)
                }
                i += Character.charCount(cp)
            }
            if (current.isNotEmpty()) words.add(current.toString())
            return GeneralStatusEncoder.utf8Prefix(words.joinToString(" "), 3 * FRAGMENT)
        }

        fun textId(bytes: ByteArray): Int {
            var hash = 2_166_136_261u
            for (b in bytes) {
                hash = (hash xor b.toUByte().toUInt()) * 16_777_619u
            }
            return (hash % 255u).toInt() + 1
        }

        private fun flags(g: ClusterGuidance): Int {
            var f = if (g.groupNeedsHelp) HELP_FLAG else 0
            val bend = g.bend
            if (bend != null) {
                f = f or 0x01
                if (bend.isLeft) f = f or 0x02
                if (bend.isHairpin) f = f or 0x04
            }
            return f
        }

        private fun arrow(
            g: ClusterGuidance,
            phase: Int,
            icon: Int,
            exit: Int,
            step: Int,
            remaining: Int,
            minutes: Int,
            arrival: Int,
            textId: Int
        ): ByteArray = byteArrayOf(
            0x01, 0, phase.toByte(), icon.toByte(), exit.toByte(),
            (step and 0xFF).toByte(), ((step ushr 8) and 0xFF).toByte(), ((step ushr 16) and 0xFF).toByte(),
            (remaining and 0xFF).toByte(), ((remaining ushr 8) and 0xFF).toByte(), ((remaining ushr 16) and 0xFF).toByte(),
            (minutes and 0xFF).toByte(), ((minutes ushr 8) and 0xFF).toByte(),
            (arrival and 0xFF).toByte(), ((arrival ushr 8) and 0xFF).toByte(),
            flags(g).toByte(), 0, textId.toByte(), 0, 0
        )
    }
}

sealed class OpenHUDEvent {
    data class Hello(val major: Int, val minor: Int, val capabilities: Int, val buttons: Int) : OpenHUDEvent()
    data class Button(val number: Int, val isLong: Boolean) : OpenHUDEvent()
    data class Battery(val percent: Int?, val isCharging: Boolean) : OpenHUDEvent()

    companion object {
        fun decode(bytes: ByteArray): OpenHUDEvent? {
            if (bytes.isEmpty()) return null
            return when (bytes[0].toInt() and 0xFF) {
                0x81 -> if (bytes.size >= 8) {
                    Hello(
                        major = bytes[1].toInt() and 0xFF,
                        minor = bytes[2].toInt() and 0xFF,
                        capabilities = bytes[3].toInt() and 0xFF,
                        buttons = bytes[4].toInt() and 0xFF
                    )
                } else {
                    null
                }
                0x82 -> if (bytes.size >= 3 && (bytes[1].toInt() and 0xFF) in 1..8 && (bytes[2].toInt() and 0xFF) in 1..2) {
                    Button(bytes[1].toInt() and 0xFF, (bytes[2].toInt() and 0xFF) == 2)
                } else {
                    null
                }
                0x83 -> if (bytes.size >= 3) {
                    val pct = bytes[1].toInt() and 0xFF
                    Battery(pct.takeIf { it <= 100 }, (bytes[2].toInt() and 1) == 1)
                } else {
                    null
                }
                else -> null
            }
        }
    }
}

class OpenHUDSession : ClusterSession {
    private var isReady = false

    override fun start(): List<ClusterStep> = listOf(
        ClusterStep.Listen(OpenHUD.EVENTS),
        ClusterStep.Read(OpenHUD.EVENTS),
        ClusterStep.Timer(5_000)
    )

    override fun received(bytes: ByteArray, characteristic: String): List<ClusterStep> {
        if (!characteristic.equals(OpenHUD.EVENTS, ignoreCase = true)) return emptyList()
        return when (val event = OpenHUDEvent.decode(bytes)) {
            is OpenHUDEvent.Hello -> {
                if (isReady) return emptyList()
                if (event.major != 1) return listOf(ClusterStep.Refuse(WRONG_VERSION))
                isReady = true
                listOf(ClusterStep.Ready)
            }
            is OpenHUDEvent.Button -> {
                if (!isReady) return emptyList()
                val press = if (event.isLong) HandlebarPress.LONG else HandlebarPress.SHORT
                listOf(ClusterStep.Button(HandlebarEvent(buttons[event.number - 1], HandlebarEvent.Kind.Press(press))))
            }
            else -> emptyList()
        }
    }

    override fun timedOut(): List<ClusterStep> =
        if (isReady) emptyList() else listOf(ClusterStep.Refuse(SILENT))

    companion object {
        const val WRONG_VERSION =
            "This display speaks another Open HUD version than this app. Update the app or the display's firmware."
        const val SILENT = "This display didn't answer as an Open HUD. Check its firmware."
        private val buttons = listOf(
            HandlebarButton.select, HandlebarButton.back, HandlebarButton.next, HandlebarButton.previous,
            HandlebarButton.up, HandlebarButton.down, HandlebarButton.left, HandlebarButton.right
        )
    }
}
