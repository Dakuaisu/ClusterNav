package com.clusternav.android.garage

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Calendar
import java.util.TimeZone

class GarageReminders(
    private val store: GarageStore,
    private val scheduler: ReminderScheduler,
    private val prefs: SharedPreferences,
    private val timeZone: TimeZone = TimeZone.getDefault()
) {
    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, false))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()

    private var rideStart: Map<String, Double>? = null

    fun setEnabled(on: Boolean, nowMs: Long) {
        if (on && !_enabled.value && !scheduler.hasPermission()) {
            _problem.value = "Allow notifications in Settings to use service reminders."
            return
        }
        _enabled.value = on
        prefs.edit { putBoolean(KEY_ENABLED, on) }
        _problem.value = null
        if (on) {
            refreshDates(nowMs)
        } else {
            val toCancel = (scheduler.pending() + scheduler.delivered()).toSet().filter { it.startsWith(PREFIX) }
            scheduler.cancel(toCancel)
            scheduler.removeDelivered(toCancel)
        }
    }

    fun refreshDates(nowMs: Long) {
        if (!_enabled.value || store.isBlocked.value) return
        val pendingIds = scheduler.pending().toSet()
        val deliveredIds = scheduler.delivered().toSet()
        val requests = mutableListOf<ReminderRequest>()
        val keep = mutableSetOf<String>()
        for (bike in store.bikes.value) {
            val odo = store.estimatedOdometer(bike.id) ?: bike.odometerKm
            for (item in bike.serviceItems) {
                val id = identifier(bike.id, item.id)
                val distId = "$id.distance"
                val intervalKm = item.everyKm
                if ((intervalKm != null && intervalKm > 0.0 && odo >= item.lastDoneKm + intervalKm) || distId in deliveredIds) {
                    keep.add(distId)
                }
                val days = item.everyDays ?: continue
                if (days <= 0) continue
                val cal = Calendar.getInstance(timeZone).apply {
                    timeInMillis = item.lastDoneAtMs
                    add(Calendar.DAY_OF_YEAR, days)
                    set(Calendar.HOUR_OF_DAY, 9)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                val dueMs = cal.timeInMillis
                if (dueMs > nowMs) {
                    keep.add(id)
                    requests.add(
                        ReminderRequest(
                            id = id,
                            title = "Service due",
                            body = "${bike.name}: ${item.kind.title} is due.",
                            fireAtMs = dueMs,
                            passive = true
                        )
                    )
                } else if (id in deliveredIds) {
                    keep.add(id)
                } else if (id in pendingIds) {
                    val scheduledAt = scheduler.scheduledFireAt(id)
                    if (scheduledAt == null || scheduledAt == dueMs) {
                        keep.add(id)
                    }
                }
            }
        }
        val obsolete = (pendingIds + deliveredIds).filter { it.startsWith(PREFIX) && it !in keep }
        scheduler.cancel(obsolete)
        scheduler.removeDelivered(obsolete)
        for (req in requests) {
            try {
                scheduler.schedule(req)
            } catch (_: Exception) {
                if (_enabled.value) _problem.value = "Couldn't schedule a service reminder."
            }
        }
    }

    fun beginRide() {
        if (rideStart != null) return
        rideStart = store.bikes.value.associate { bike ->
            bike.id to (store.estimatedOdometer(bike.id) ?: bike.odometerKm)
        }
    }

    fun endRide(nowMs: Long) {
        val start = rideStart ?: return
        rideStart = null
        if (!_enabled.value) return
        for (bike in store.bikes.value) {
            val before = start[bike.id] ?: continue
            val after = store.estimatedOdometer(bike.id) ?: continue
            for (item in bike.serviceItems) {
                val intervalKm = item.everyKm ?: continue
                if (intervalKm <= 0.0) continue
                val due = item.lastDoneKm + intervalKm
                if (before < due && after >= due) {
                    val req = ReminderRequest(
                        id = "${identifier(bike.id, item.id)}.distance",
                        title = "Service due",
                        body = "${bike.name}: ${item.kind.title} is due.",
                        fireAtMs = nowMs + 60_000L,
                        passive = true
                    )
                    try {
                        scheduler.schedule(req)
                    } catch (_: Exception) {
                        if (_enabled.value) _problem.value = "Couldn't schedule a service reminder."
                    }
                }
            }
        }
    }

    companion object {
        const val KEY_ENABLED = "garageRemindersEnabled"
        const val PREFIX = "garage."

        fun identifier(bikeId: String, itemId: String): String = "$PREFIX$bikeId.$itemId"
    }
}
