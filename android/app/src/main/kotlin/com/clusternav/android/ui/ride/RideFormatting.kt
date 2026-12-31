package com.clusternav.android.ui.ride

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DirectionsBoat
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.ForkLeft
import androidx.compose.material.icons.rounded.ForkRight
import androidx.compose.material.icons.rounded.Merge
import androidx.compose.material.icons.rounded.RoundaboutLeft
import androidx.compose.material.icons.rounded.RoundaboutRight
import androidx.compose.material.icons.rounded.Straight
import androidx.compose.material.icons.rounded.TurnLeft
import androidx.compose.material.icons.rounded.TurnRight
import androidx.compose.material.icons.rounded.TurnSharpLeft
import androidx.compose.material.icons.rounded.TurnSharpRight
import androidx.compose.material.icons.rounded.TurnSlightLeft
import androidx.compose.material.icons.rounded.TurnSlightRight
import androidx.compose.material.icons.rounded.UTurnLeft
import androidx.compose.material.icons.rounded.UTurnRight
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.ui.graphics.vector.ImageVector
import com.clusternav.core.protocol.Maneuver
import java.util.Locale
import kotlin.math.roundToInt

fun Double.safeRoundToInt(fallback: Int = 0): Int =
    if (isFinite()) coerceIn(Int.MIN_VALUE.toDouble(), Int.MAX_VALUE.toDouble()).roundToInt() else fallback

fun formatDistance(metres: Int): String {
    val safe = metres.coerceAtLeast(0)
    return when {
        safe < 1_000 -> "$safe m"
        safe < 10_000 -> String.format(Locale.ROOT, "%.1f km", safe / 1_000.0)
        else -> "${(safe + 500) / 1_000} km"
    }
}

fun formatDurationSeconds(seconds: Int): String {
    if (seconds <= 0) return "0 min"
    val totalMinutes = maxOf((seconds + 30) / 60, 1)
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return if (hours > 0) "${hours} h ${minutes} min" else "$minutes min"
}

fun formatElapsedSeconds(seconds: Int): String {
    val safe = seconds.coerceAtLeast(0)
    return if (safe < 60) "$safe s" else formatDurationSeconds(safe)
}

fun maneuverIcon(maneuver: Maneuver): ImageVector = when (maneuver) {
    Maneuver.STRAIGHT -> Icons.Rounded.Straight
    Maneuver.TURN_LEFT -> Icons.Rounded.TurnLeft
    Maneuver.TURN_RIGHT -> Icons.Rounded.TurnRight
    Maneuver.SLIGHT_LEFT, Maneuver.KEEP_LEFT -> Icons.Rounded.TurnSlightLeft
    Maneuver.SLIGHT_RIGHT, Maneuver.KEEP_RIGHT -> Icons.Rounded.TurnSlightRight
    Maneuver.SHARP_LEFT -> Icons.Rounded.TurnSharpLeft
    Maneuver.SHARP_RIGHT -> Icons.Rounded.TurnSharpRight
    Maneuver.FORK_LEFT, Maneuver.RAMP_LEFT -> Icons.Rounded.ForkLeft
    Maneuver.FORK_RIGHT, Maneuver.RAMP_RIGHT -> Icons.Rounded.ForkRight
    Maneuver.MERGE -> Icons.Rounded.Merge
    Maneuver.U_TURN_LEFT -> Icons.Rounded.UTurnLeft
    Maneuver.U_TURN_RIGHT -> Icons.Rounded.UTurnRight
    Maneuver.ROUNDABOUT_CLOCKWISE -> Icons.Rounded.RoundaboutRight
    Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE -> Icons.Rounded.RoundaboutLeft
    Maneuver.FERRY, Maneuver.FERRY_TRAIN -> Icons.Rounded.DirectionsBoat
    Maneuver.ARRIVAL -> Icons.Rounded.Flag
    Maneuver.UNSUPPORTED -> Icons.Rounded.Warning
}

fun maneuverLabel(maneuver: Maneuver, exit: Int? = null): String = when (maneuver) {
    Maneuver.STRAIGHT -> "Continue straight"
    Maneuver.TURN_LEFT -> "Turn left"
    Maneuver.TURN_RIGHT -> "Turn right"
    Maneuver.SLIGHT_LEFT -> "Bear left"
    Maneuver.SLIGHT_RIGHT -> "Bear right"
    Maneuver.SHARP_LEFT -> "Sharp left"
    Maneuver.SHARP_RIGHT -> "Sharp right"
    Maneuver.KEEP_LEFT -> "Keep left"
    Maneuver.KEEP_RIGHT -> "Keep right"
    Maneuver.FORK_LEFT -> "Fork left"
    Maneuver.FORK_RIGHT -> "Fork right"
    Maneuver.RAMP_LEFT -> "Exit left"
    Maneuver.RAMP_RIGHT -> "Exit right"
    Maneuver.MERGE -> "Merge"
    Maneuver.U_TURN_LEFT, Maneuver.U_TURN_RIGHT -> "Make a U-turn"
    Maneuver.ROUNDABOUT_CLOCKWISE, Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE ->
        if (exit != null) "Roundabout, exit $exit" else "Roundabout"
    Maneuver.FERRY -> "Take the ferry"
    Maneuver.FERRY_TRAIN -> "Take the train ferry"
    Maneuver.ARRIVAL -> "Destination"
    Maneuver.UNSUPPORTED -> "Follow the route"
}
