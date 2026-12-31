package com.clusternav.wear

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

class WearNavigationSession(
    private val onActiveChanged: (Boolean) -> Unit = {}
) {
    enum class Status { STOPPED, ACTIVE }

    private val _status = MutableStateFlow(Status.STOPPED)
    val status: StateFlow<Status> = _status.asStateFlow()

    private val _activeSessionId = MutableStateFlow<String?>(null)
    val activeSessionId: String? get() = _activeSessionId.value

    val isActive: Boolean get() = _status.value == Status.ACTIVE

    fun setForeground(active: Boolean) {
        // Watch companion needs no location permission and stays process-scoped across foreground transitions.
    }

    fun start() {
        if (_status.value == Status.ACTIVE) return
        _activeSessionId.value = UUID.randomUUID().toString()
        _status.value = Status.ACTIVE
        onActiveChanged(true)
    }

    fun stop() {
        if (_status.value == Status.STOPPED && _activeSessionId.value == null) return
        _activeSessionId.value = null
        _status.value = Status.STOPPED
        onActiveChanged(false)
    }
}
