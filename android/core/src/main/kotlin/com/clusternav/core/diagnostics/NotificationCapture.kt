package com.clusternav.core.diagnostics

import com.clusternav.core.googlemaps.GoogleMapsParseResult
import com.clusternav.core.googlemaps.RawNavigationNotification
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class CapturedNotificationEntry(
    val recordedAtMs: Long,
    val packageName: String,
    val isOngoing: Boolean,
    val title: String? = null,
    val text: String? = null,
    val subText: String? = null,
    val bigText: String? = null,
    val infoText: String? = null,
    val parseOutcome: String,
    val iconHash: String? = null,
    val template: String? = null,
    val shortCriticalText: String? = null,
    val isPromotedOngoing: Boolean = false,
    val progress: Int? = null,
    val progressMax: Int? = null,
    val category: String? = null,
    val channelId: String? = null
)

class NotificationCaptureBuffer(private val capacity: Int = 200) {
    private val lock = Any()
    private val entries = ArrayDeque<CapturedNotificationEntry>()
    private val json = Json { encodeDefaults = false }

    @Volatile
    var enabled: Boolean = false

    fun record(notification: RawNavigationNotification, result: GoogleMapsParseResult) {
        synchronized(lock) {
            if (!enabled || capacity <= 0) return
            val outcome = when (result) {
                GoogleMapsParseResult.Ignored -> "ignored"
                is GoogleMapsParseResult.Clear -> "clear:${result.cause.name.lowercase()}"
                is GoogleMapsParseResult.Turn -> "turn:${result.parsed.state}:${result.parsed.step?.maneuver}:${result.parsed.step?.distanceMetres}m"
            }
            if (entries.size >= capacity) entries.removeFirst()
            entries.addLast(
                CapturedNotificationEntry(
                    recordedAtMs = notification.postedAtWallMs,
                    packageName = notification.packageName,
                    isOngoing = notification.isOngoing,
                    title = notification.title,
                    text = notification.text,
                    subText = notification.subText,
                    bigText = notification.bigText,
                    infoText = notification.infoText,
                    parseOutcome = outcome,
                    iconHash = notification.iconGlyph?.hash,
                    template = notification.template,
                    shortCriticalText = notification.shortCriticalText,
                    isPromotedOngoing = notification.isPromotedOngoing,
                    progress = notification.progress,
                    progressMax = notification.progressMax,
                    category = notification.category,
                    channelId = notification.channelId
                )
            )
        }
    }

    fun snapshot(): List<CapturedNotificationEntry> = synchronized(lock) { entries.toList() }

    fun exportJsonLines(): String = synchronized(lock) {
        entries.joinToString("\n") { json.encodeToString(it) }
    }

    fun clear() {
        synchronized(lock) { entries.clear() }
    }
}
