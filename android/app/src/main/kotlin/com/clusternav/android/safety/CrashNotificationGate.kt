package com.clusternav.android.safety

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

interface CrashNotificationBackend {
    fun register(onResult: (Boolean) -> Unit)
    fun schedule(incident: UUID, onResult: (Boolean) -> Unit)
    fun remove(incident: UUID)
}

class CrashNotificationGate(
    private val backend: CrashNotificationBackend,
    private val scope: CoroutineScope
) {
    private enum class Registration { WAITING, READY, FAILED }

    private var registration = Registration.WAITING
    private val active = mutableSetOf<UUID>()
    private val waiting = mutableListOf<UUID>()
    private var timeoutJob: Job? = null

    var onFailure: ((UUID) -> Unit)? = null

    init {
        backend.register { ready -> registered(ready) }
    }

    fun post(incident: UUID) {
        if (!active.add(incident)) return
        when (registration) {
            Registration.WAITING -> {
                waiting.add(incident)
                if (timeoutJob == null) {
                    timeoutJob = scope.launch {
                        delay(10_000L)
                        registered(false)
                    }
                }
            }
            Registration.READY -> schedule(incident)
            Registration.FAILED -> onFailure?.invoke(incident)
        }
    }

    fun clear(incident: UUID) {
        active.remove(incident)
        waiting.remove(incident)
        if (waiting.isEmpty()) {
            timeoutJob?.cancel()
            timeoutJob = null
        }
        backend.remove(incident)
    }

    private fun registered(success: Boolean) {
        if (registration != Registration.WAITING) return
        timeoutJob?.cancel()
        timeoutJob = null
        registration = if (success) Registration.READY else Registration.FAILED
        val pending = waiting.toList()
        waiting.clear()
        for (incident in pending) {
            if (incident in active) {
                if (success) schedule(incident) else onFailure?.invoke(incident)
            }
        }
    }

    private fun schedule(incident: UUID) {
        backend.schedule(incident) { success ->
            if (incident !in active) {
                backend.remove(incident)
                return@schedule
            }
            if (!success) onFailure?.invoke(incident)
        }
    }
}
