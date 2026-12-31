package com.clusternav.wear

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

interface WearLocationPermission {
    fun hasPermission(): Boolean
    fun requestPermission(onResult: (Boolean) -> Unit)
}

class AndroidWearLocationPermission(
    private val context: Context,
    private val launcher: ((Boolean) -> Unit) -> Unit
) : WearLocationPermission {
    override fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    override fun requestPermission(onResult: (Boolean) -> Unit) {
        launcher(onResult)
    }
}

class WearNavigationSession(
    private val permission: WearLocationPermission
) {
    enum class Status { STOPPED, REQUESTING, ACTIVE, DENIED }

    private val _status = MutableStateFlow(Status.STOPPED)
    val status: StateFlow<Status> = _status.asStateFlow()

    private val _activeSessionId = MutableStateFlow<String?>(null)
    val activeSessionId: String? get() = _activeSessionId.value

    val isActive: Boolean get() = _status.value == Status.ACTIVE

    private var wantsStart = false
    private var foreground = false

    fun setForeground(active: Boolean) {
        foreground = active
        if (active && wantsStart) startIfAllowed()
    }

    fun start() {
        wantsStart = true
        startIfAllowed()
    }

    fun stop() {
        wantsStart = false
        _activeSessionId.value = null
        _status.value = Status.STOPPED
    }

    private fun startIfAllowed() {
        if (!foreground || !wantsStart || _status.value == Status.ACTIVE) return
        if (permission.hasPermission()) {
            _activeSessionId.value = UUID.randomUUID().toString()
            _status.value = Status.ACTIVE
        } else if (_status.value != Status.REQUESTING) {
            _status.value = Status.REQUESTING
            permission.requestPermission { granted ->
                if (!wantsStart) return@requestPermission
                if (granted) {
                    _activeSessionId.value = UUID.randomUUID().toString()
                    _status.value = Status.ACTIVE
                } else {
                    _activeSessionId.value = null
                    _status.value = Status.DENIED
                }
            }
        }
    }
}
