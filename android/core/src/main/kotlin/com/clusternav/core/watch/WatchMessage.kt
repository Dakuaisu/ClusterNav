package com.clusternav.core.watch

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class WatchScope(
    val session: String,
    val generation: Int
)

@Serializable
data class WatchCrash(
    val id: String,
    val deadlineMs: Long? = null
)

@Serializable
data class WatchSnapshot(
    val stream: String,
    val revision: Long,
    val capturedAtMs: Long,
    val scope: WatchScope? = null,
    val symbol: String? = null,
    val distance: String? = null,
    val guidanceExpiresAtMs: Long? = null,
    val crash: WatchCrash? = null,
    val confirmedArrival: Boolean? = null
) {
    fun positionIsFresh(nowMs: Long): Boolean {
        if (confirmedArrival == true && scope != null) return true
        val expires = guidanceExpiresAtMs ?: return false
        return scope != null && nowMs < expires
    }

    fun guidanceIsFresh(nowMs: Long): Boolean =
        symbol != null && distance != null && positionIsFresh(nowMs)

    fun currentCrash(nowMs: Long): WatchCrash? {
        val ageMs = try {
            Math.subtractExact(nowMs, capturedAtMs)
        } catch (_: ArithmeticException) {
            return null
        }
        return if (ageMs in WatchInbox.MAX_INBOX_CLOCK_LAG_MS..WatchTiming.MAX_AGE_MS) crash else null
    }

    fun displayCrash(nowMs: Long): WatchCrash? {
        val current = crash ?: return null
        val ageMs = try {
            Math.subtractExact(nowMs, capturedAtMs)
        } catch (_: ArithmeticException) {
            return null
        }
        return if (ageMs in WatchInbox.MAX_INBOX_CLOCK_LAG_MS..WatchTiming.MAX_CRASH_DISPLAY_AGE_MS) current else null
    }

    fun directionAccessibilityLabel(): String = when (symbol) {
        "arrow.turn.up.left", "arrow.up.left" -> "Turn left"
        "arrow.turn.up.right", "arrow.up.right" -> "Turn right"
        "arrow.uturn.left" -> "U-turn left"
        "arrow.uturn.right" -> "U-turn right"
        "arrow.triangle.merge" -> "Merge"
        "arrow.triangle.turn.up.right.circle" -> "Roundabout"
        "ferry" -> "Ferry"
        "flag.checkered" -> if (confirmedArrival == true) "Arrived" else "Approaching destination"
        "arrow.up" -> "Continue straight"
        else -> "Follow directions on the phone"
    }
}

@Serializable
enum class WatchCue {
    @SerialName("left") LEFT,
    @SerialName("right") RIGHT,
    @SerialName("maneuver") MANEUVER,
    @SerialName("sharpBend") SHARP_BEND,
    @SerialName("groupSOS") GROUP_SOS,
    @SerialName("weather") WEATHER,
    @SerialName("crash") CRASH,
    @SerialName("distance") DISTANCE,
    @SerialName("arrival") ARRIVAL,
    @SerialName("stopped") STOPPED
}

@Serializable
data class WatchEvent(
    val id: String,
    val sentAtMs: Long,
    val snapshot: WatchSnapshot,
    val cue: WatchCue
)

@Serializable
data class WatchOkay(
    val incident: String,
    val sentAtMs: Long
) {
    fun isFresh(nowMs: Long): Boolean {
        val ageMs = try {
            Math.subtractExact(nowMs, sentAtMs)
        } catch (_: ArithmeticException) {
            return false
        }
        return ageMs in -MAX_OKAY_SKEW_MS..MAX_OKAY_SKEW_MS
    }

    companion object {
        const val MAX_OKAY_SKEW_MS = 60_000L
    }
}

@Serializable
sealed class WatchMessage {
    @Serializable
    @SerialName("snapshot")
    data class Snapshot(val value: WatchSnapshot) : WatchMessage()

    @Serializable
    @SerialName("event")
    data class Event(val value: WatchEvent) : WatchMessage()

    @Serializable
    @SerialName("okay")
    data class Okay(val value: WatchOkay) : WatchMessage()
}

object WatchCodec {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        classDiscriminator = "type"
    }

    fun encode(message: WatchMessage): ByteArray =
        json.encodeToString(WatchMessage.serializer(), message).toByteArray(Charsets.UTF_8)

    fun decode(bytes: ByteArray): WatchMessage? =
        runCatching { json.decodeFromString(WatchMessage.serializer(), bytes.toString(Charsets.UTF_8)) }.getOrNull()
}

object WatchTiming {
    const val MIN_AGE_MS = -1_000L
    const val MAX_AGE_MS = 5_000L
    const val MAX_CRASH_DISPLAY_AGE_MS = 600_000L

    fun isFresh(sentAtMs: Long, nowMs: Long): Boolean {
        val ageMs = try {
            Math.subtractExact(nowMs, sentAtMs)
        } catch (_: ArithmeticException) {
            return false
        }
        return ageMs in MIN_AGE_MS..MAX_AGE_MS
    }
}

class WatchInbox {
    var snapshot: WatchSnapshot? = null
        private set
    private val recentEvents = ArrayDeque<String>()
    private val recentEventSet = HashSet<String>()

    fun receive(message: WatchMessage, nowMs: Long): WatchCue? = when (message) {
        is WatchMessage.Snapshot -> {
            accept(message.value, nowMs)
            null
        }
        is WatchMessage.Event -> {
            val event = message.value
            val eventAgeMs = try {
                Math.subtractExact(nowMs, event.sentAtMs)
            } catch (_: ArithmeticException) {
                return null
            }
            val eventFresh = eventAgeMs in MAX_INBOX_CLOCK_LAG_MS..WatchTiming.MAX_AGE_MS
            if (!eventFresh || event.id in recentEventSet) {
                null
            } else {
                val snapshotAgeMs = try {
                    Math.subtractExact(nowMs, event.snapshot.capturedAtMs)
                } catch (_: ArithmeticException) {
                    return null
                }
                val current = snapshot
                val isSameStreamOlderRevision = current != null &&
                    current.stream == event.snapshot.stream &&
                    event.snapshot.revision < current.revision
                val accepted = accept(event.snapshot, nowMs)
                val admitSafetyEventWithoutDowngrade = !accepted &&
                    isSameStreamOlderRevision &&
                    snapshotAgeMs >= MAX_INBOX_CLOCK_LAG_MS &&
                    when (event.cue) {
                        WatchCue.GROUP_SOS -> true
                        WatchCue.CRASH -> event.snapshot.crash?.id != null &&
                            current.crash?.id == event.snapshot.crash.id &&
                            current.displayCrash(nowMs) != null
                        WatchCue.STOPPED -> current.scope == null
                        WatchCue.ARRIVAL -> current.confirmedArrival == true &&
                            current.scope != null &&
                            current.scope == event.snapshot.scope
                        else -> false
                    }
                if (!accepted && !admitSafetyEventWithoutDowngrade) {
                    null
                } else {
                    val requiresFreshPosition = when (event.cue) {
                        WatchCue.LEFT, WatchCue.RIGHT, WatchCue.MANEUVER,
                        WatchCue.SHARP_BEND, WatchCue.DISTANCE, WatchCue.ARRIVAL -> true
                        WatchCue.GROUP_SOS, WatchCue.WEATHER, WatchCue.CRASH, WatchCue.STOPPED -> false
                    }
                    val targetSnapshot = if (accepted) event.snapshot else current!!
                    if (requiresFreshPosition && !targetSnapshot.positionIsFresh(nowMs)) {
                        null
                    } else {
                        recentEvents.addLast(event.id)
                        recentEventSet.add(event.id)
                        if (recentEvents.size > MAX_RECENT_EVENTS) {
                            val dropped = recentEvents.removeFirst()
                            recentEventSet.remove(dropped)
                        }
                        event.cue
                    }
                }
            }
        }
        is WatchMessage.Okay -> null
    }

    private fun accept(incoming: WatchSnapshot, nowMs: Long): Boolean {
        val ageMs = try {
            Math.subtractExact(nowMs, incoming.capturedAtMs)
        } catch (_: ArithmeticException) {
            return false
        }
        if (ageMs < MAX_INBOX_CLOCK_LAG_MS) return false
        val current = snapshot
        if (current != null) {
            if (current.stream == incoming.stream) {
                if (incoming.revision < current.revision) return false
                if (incoming.revision == current.revision && incoming != current) return false
            } else {
                if (incoming.capturedAtMs <= current.capturedAtMs) return false
                recentEvents.clear()
                recentEventSet.clear()
            }
        }
        snapshot = incoming
        return true
    }

    companion object {
        const val MAX_RECENT_EVENTS = 256
        const val MAX_INBOX_CLOCK_LAG_MS = -15_000L
    }
}
