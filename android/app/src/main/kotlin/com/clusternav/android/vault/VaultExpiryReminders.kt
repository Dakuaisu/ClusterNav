package com.clusternav.android.vault

import android.content.SharedPreferences
import androidx.core.content.edit
import com.clusternav.android.garage.ReminderRequest
import com.clusternav.android.garage.ReminderScheduler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

class VaultExpiryReminders(
    private val scheduler: ReminderScheduler,
    private val prefs: SharedPreferences,
    private val nowMs: () -> Long,
    private val timeZone: TimeZone = TimeZone.getDefault()
) {
    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, false))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()

    fun setEnabled(on: Boolean) {
        _problem.value = null
        if (on && !_enabled.value && !scheduler.hasPermission()) {
            _problem.value = "Allow notifications in Settings to receive expiry reminders."
            return
        }
        _enabled.value = on
        prefs.edit { putBoolean(KEY_ENABLED, on) }
        if (!on) cancelAll()
    }

    fun refresh(documents: List<VaultDocument>) {
        if (!_enabled.value) return
        val currentMs = nowMs()
        val pendingIds = scheduler.pending().toSet()
        val deliveredIds = scheduler.delivered().toSet()
        val keep = mutableSetOf<String>()
        val requests = mutableListOf<ReminderRequest>()
        for (document in documents) {
            for (req in requestsFor(document, currentMs, keep, pendingIds, deliveredIds)) {
                requests.add(req)
            }
        }
        apply(requests, keep, pendingIds, deliveredIds)
    }

    fun cancelAll() {
        apply(emptyList(), emptySet(), scheduler.pending().toSet(), scheduler.delivered().toSet())
    }

    private fun requestsFor(
        document: VaultDocument,
        afterMs: Long,
        keep: MutableSet<String>,
        pendingIds: Set<String>,
        deliveredIds: Set<String>
    ): List<ReminderRequest> {
        val expiryMs = document.expiryMs ?: return emptyList()
        val base = "$PREFIX${document.id.lowercase(Locale.ROOT)}.expiry"
        // Privacy rule: ONLY document.kind.title is placed in notifications — NEVER document.title.
        val notices = listOf(
            Triple(15, ".advance", "Expires in 15 days."),
            Triple(0, "", "Expires today.")
        )
        return notices.mapNotNull { (daysBefore, suffix, body) ->
            val cal = Calendar.getInstance(timeZone).apply {
                timeInMillis = expiryMs
                set(Calendar.HOUR_OF_DAY, 9)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
                add(Calendar.DAY_OF_YEAR, -daysBefore)
            }
            val fireAt = cal.timeInMillis
            val id = base + suffix
            if (fireAt <= afterMs) {
                if (id in deliveredIds) {
                    keep.add(id)
                } else if (id in pendingIds) {
                    val scheduledAt = scheduler.scheduledFireAt(id)
                    if (scheduledAt == null || scheduledAt == fireAt) {
                        keep.add(id)
                    }
                }
                null
            } else {
                keep.add(id)
                ReminderRequest(
                    id = id,
                    title = document.kind.title,
                    body = body,
                    fireAtMs = fireAt,
                    passive = true
                )
            }
        }
    }

    private fun apply(
        requests: List<ReminderRequest>,
        keep: Set<String>,
        pendingIds: Set<String>,
        deliveredIds: Set<String>
    ) {
        val obsolete = (pendingIds + deliveredIds).filter { it.startsWith(PREFIX) && it !in keep }
        if (obsolete.isNotEmpty()) {
            scheduler.cancel(obsolete)
            scheduler.removeDelivered(obsolete)
        }
        for (req in requests.sortedBy { it.fireAtMs }) {
            try {
                scheduler.schedule(req)
            } catch (_: Exception) {
                _problem.value = "An expiry reminder couldn't be scheduled."
            }
        }
    }

    companion object {
        const val KEY_ENABLED = "vaultExpiryReminders"
        const val PREFIX = "vault."
    }
}
