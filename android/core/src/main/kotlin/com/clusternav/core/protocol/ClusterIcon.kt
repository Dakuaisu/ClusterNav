package com.clusternav.core.protocol

import kotlinx.serialization.Serializable

object ClusterIcon {
    const val WRONG_WAY: Int = 66
    const val SLIGHT_LEFT: Int = 67
    const val SLIGHT_RIGHT: Int = 68
    const val SHARP_LEFT: Int = 69
    const val SHARP_RIGHT: Int = 70
    const val STRAIGHT: Int = 71
    const val DESTINATION_REACHED: Int = 72
    const val TURN_LEFT: Int = 73
    const val TURN_RIGHT: Int = 74
    const val RAMP_LEFT: Int = 75
    const val RAMP_RIGHT: Int = 76
    const val ROUNDABOUT_RIGHT: Int = 78
    const val U_TURN_LEFT: Int = 79
    const val U_TURN_RIGHT: Int = 80
    const val FORK_LEFT: Int = 81
    const val FORK_RIGHT: Int = 82
    const val FERRY_TRAIN: Int = 84
    const val ROUNDABOUT_LEFT: Int = 85
    const val MERGE: Int = 86
    const val KEEP_RIGHT: Int = 88
    const val FERRY: Int = 89
    const val KEEP_LEFT: Int = 90

    const val BLINK_OFFSET: Int = 32

    val solid: Set<Int> = setOf(
        WRONG_WAY, SLIGHT_LEFT, SLIGHT_RIGHT, SHARP_LEFT, SHARP_RIGHT, STRAIGHT,
        DESTINATION_REACHED, TURN_LEFT, TURN_RIGHT, RAMP_LEFT, RAMP_RIGHT,
        ROUNDABOUT_RIGHT, U_TURN_LEFT, U_TURN_RIGHT, FORK_LEFT, FORK_RIGHT,
        FERRY_TRAIN, ROUNDABOUT_LEFT, MERGE, KEEP_RIGHT, FERRY, KEEP_LEFT
    )

    private val names: Map<Int, String> = mapOf(
        WRONG_WAY to "Wrong way",
        SLIGHT_LEFT to "Slight left",
        SLIGHT_RIGHT to "Slight right",
        SHARP_LEFT to "Sharp left",
        SHARP_RIGHT to "Sharp right",
        STRAIGHT to "Straight",
        DESTINATION_REACHED to "Destination",
        TURN_LEFT to "Turn left",
        TURN_RIGHT to "Turn right",
        RAMP_LEFT to "Ramp left",
        RAMP_RIGHT to "Ramp right",
        ROUNDABOUT_RIGHT to "Roundabout right",
        U_TURN_LEFT to "U-turn left",
        U_TURN_RIGHT to "U-turn right",
        FORK_LEFT to "Fork left",
        FORK_RIGHT to "Fork right",
        FERRY_TRAIN to "Ferry train",
        ROUNDABOUT_LEFT to "Roundabout left",
        MERGE to "Merge",
        KEEP_RIGHT to "Keep right",
        FERRY to "Ferry",
        KEEP_LEFT to "Keep left"
    )

    fun isKnown(icon: Int): Boolean =
        icon in solid || (icon >= BLINK_OFFSET && (icon - BLINK_OFFSET) in solid)

    fun name(icon: Int): String {
        val base = if (isKnown(icon) && icon !in solid) icon - BLINK_OFFSET else icon
        val blink = if (base != icon) " (blinking)" else ""
        return (names[base] ?: "Icon $icon") + blink
    }
}

@Serializable
enum class Maneuver {
    STRAIGHT,
    TURN_LEFT, TURN_RIGHT,
    SLIGHT_LEFT, SLIGHT_RIGHT,
    SHARP_LEFT, SHARP_RIGHT,
    KEEP_LEFT, KEEP_RIGHT,
    FORK_LEFT, FORK_RIGHT,
    RAMP_LEFT, RAMP_RIGHT,
    MERGE,
    U_TURN_LEFT, U_TURN_RIGHT,
    ROUNDABOUT_CLOCKWISE,
    ROUNDABOUT_COUNTER_CLOCKWISE,
    FERRY, FERRY_TRAIN,
    ARRIVAL,
    UNSUPPORTED
}

@Serializable
enum class RoundaboutDirection {
    SHARP_LEFT, LEFT, SLIGHT_LEFT, STRAIGHT, SLIGHT_RIGHT, RIGHT, SHARP_RIGHT, U_TURN
}

data class RoundaboutCalibration(
    val clockwise: Map<RoundaboutDirection, Int>,
    val counterClockwise: Map<RoundaboutDirection, Int>
) {
    fun valueFor(maneuver: Maneuver, direction: RoundaboutDirection): Int? = when (maneuver) {
        Maneuver.ROUNDABOUT_CLOCKWISE -> clockwise[direction]
        Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE -> counterClockwise[direction]
        else -> null
    }

    companion object {
        // Bench-measured angle steps on fixed N250 glyphs (entry at bottom, 1/8 turn per step).
        val n250 = RoundaboutCalibration(
            clockwise = mapOf(
                RoundaboutDirection.SHARP_LEFT to 1,
                RoundaboutDirection.LEFT to 2,
                RoundaboutDirection.SLIGHT_LEFT to 3,
                RoundaboutDirection.STRAIGHT to 4,
                RoundaboutDirection.SLIGHT_RIGHT to 5,
                RoundaboutDirection.RIGHT to 6,
                RoundaboutDirection.SHARP_RIGHT to 7
            ),
            counterClockwise = mapOf(
                RoundaboutDirection.RIGHT to 1,
                RoundaboutDirection.SLIGHT_RIGHT to 2,
                RoundaboutDirection.STRAIGHT to 3,
                RoundaboutDirection.SLIGHT_LEFT to 4,
                RoundaboutDirection.LEFT to 5,
                RoundaboutDirection.SHARP_LEFT to 6
            )
        )
    }
}

object ManeuverMapper {
    const val BLINK_THRESHOLD_METRES: Int = 100

    fun icon(maneuver: Maneuver, stepMetres: Int): Int? {
        val base = when (maneuver) {
            Maneuver.STRAIGHT -> ClusterIcon.STRAIGHT
            Maneuver.TURN_LEFT -> ClusterIcon.TURN_LEFT
            Maneuver.TURN_RIGHT -> ClusterIcon.TURN_RIGHT
            Maneuver.SLIGHT_LEFT -> ClusterIcon.SLIGHT_LEFT
            Maneuver.SLIGHT_RIGHT -> ClusterIcon.SLIGHT_RIGHT
            Maneuver.SHARP_LEFT -> ClusterIcon.SHARP_LEFT
            Maneuver.SHARP_RIGHT -> ClusterIcon.SHARP_RIGHT
            Maneuver.KEEP_LEFT -> ClusterIcon.KEEP_LEFT
            Maneuver.KEEP_RIGHT -> ClusterIcon.KEEP_RIGHT
            Maneuver.FORK_LEFT -> ClusterIcon.FORK_LEFT
            Maneuver.FORK_RIGHT -> ClusterIcon.FORK_RIGHT
            Maneuver.RAMP_LEFT -> ClusterIcon.RAMP_LEFT
            Maneuver.RAMP_RIGHT -> ClusterIcon.RAMP_RIGHT
            Maneuver.MERGE -> ClusterIcon.MERGE
            Maneuver.U_TURN_LEFT -> ClusterIcon.U_TURN_LEFT
            Maneuver.U_TURN_RIGHT -> ClusterIcon.U_TURN_RIGHT
            // Bench test showed glyph 85 sweeps clockwise and 78 anticlockwise.
            Maneuver.ROUNDABOUT_CLOCKWISE -> ClusterIcon.ROUNDABOUT_LEFT
            Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE -> ClusterIcon.ROUNDABOUT_RIGHT
            Maneuver.FERRY -> ClusterIcon.FERRY
            Maneuver.FERRY_TRAIN -> ClusterIcon.FERRY_TRAIN
            Maneuver.ARRIVAL -> return ClusterIcon.DESTINATION_REACHED
            Maneuver.UNSUPPORTED -> return null
        }
        return if (stepMetres in 0 until BLINK_THRESHOLD_METRES) {
            base + ClusterIcon.BLINK_OFFSET
        } else {
            base
        }
    }

    fun roundaboutExit(
        maneuver: Maneuver,
        direction: RoundaboutDirection?,
        calibration: RoundaboutCalibration = RoundaboutCalibration.n250
    ): Int? {
        if (maneuver != Maneuver.ROUNDABOUT_CLOCKWISE && maneuver != Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE) {
            return 0
        }
        val dir = direction ?: return null
        val value = calibration.valueFor(maneuver, dir) ?: return null
        return value.takeIf { it in 1..TbtFrame.MAX_ROUNDABOUT_EXIT }
    }
}
