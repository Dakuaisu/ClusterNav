package com.clusternav.core.watch

enum class WatchHaptic {
    LEFT_TURN,
    RIGHT_TURN,
    MANEUVER,
    NOTIFICATION,
    FAILURE,
    SUCCESS,
    CRASH;

    val pulses: List<WatchHapticPulse>
        get() = if (this == CRASH) {
            listOf(
                WatchHapticPulse(haptic = FAILURE, delayMs = 0L),
                WatchHapticPulse(haptic = FAILURE, delayMs = 1_000L)
            )
        } else {
            listOf(WatchHapticPulse(haptic = this, delayMs = 0L))
        }
}

data class WatchHapticPulse(
    val haptic: WatchHaptic,
    val delayMs: Long
)

fun WatchSnapshot.crashHapticIsCurrent(
    incident: String,
    navigationActive: Boolean,
    expectedSession: String,
    currentSession: String?,
    expectedRide: String?,
    nowMs: Long
): Boolean = navigationActive &&
    currentSession == expectedSession &&
    scope?.session == expectedRide &&
    currentCrash(nowMs)?.id == incident

class WatchCrashHapticState {
    private val recent = ArrayDeque<String>()
    private val recentSet = HashSet<String>()

    fun begin(incident: String): Boolean {
        if (!recentSet.add(incident)) return false
        recent.addLast(incident)
        if (recent.size > MAX_RECENT) {
            val dropped = recent.removeFirst()
            recentSet.remove(dropped)
        }
        return true
    }

    companion object {
        const val MAX_RECENT = 32
    }
}

fun WatchCue.haptic(navigationActive: Boolean): WatchHaptic? {
    when (this) {
        WatchCue.GROUP_SOS -> return WatchHaptic.FAILURE
        WatchCue.CRASH -> return WatchHaptic.CRASH
        else -> Unit
    }
    if (!navigationActive) return null
    return when (this) {
        WatchCue.LEFT -> WatchHaptic.LEFT_TURN
        WatchCue.RIGHT -> WatchHaptic.RIGHT_TURN
        WatchCue.MANEUVER -> WatchHaptic.MANEUVER
        WatchCue.SHARP_BEND -> WatchHaptic.NOTIFICATION
        WatchCue.GROUP_SOS -> WatchHaptic.FAILURE
        WatchCue.CRASH -> WatchHaptic.CRASH
        WatchCue.ARRIVAL -> WatchHaptic.SUCCESS
        WatchCue.WEATHER, WatchCue.DISTANCE, WatchCue.STOPPED -> null
    }
}
