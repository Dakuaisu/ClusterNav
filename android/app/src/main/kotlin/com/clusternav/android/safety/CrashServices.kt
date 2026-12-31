package com.clusternav.android.safety

import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.safety.CrashMotionSample
import java.util.UUID

enum class CrashMotionStatus {
    AUTHORIZED,
    DENIED,
    RESTRICTED,
    UNAVAILABLE,
    NOT_DETERMINED,
    UNKNOWN
}

interface CrashMotionClient {
    val status: CrashMotionStatus
    var onSample: ((CrashMotionSample) -> Unit)?
    var onAltitude: ((Double, MonotonicInstant) -> Unit)?
    var onStatus: ((CrashMotionStatus) -> Unit)?
    fun start()
    fun stop()
}

interface CrashNotificationClient {
    var onOkay: ((UUID) -> Unit)?
    var onFailure: ((UUID) -> Unit)?
    fun requestPermission(onResult: (Boolean) -> Unit)
    fun post(incident: UUID)
    fun postEmergency(incident: UUID) = post(incident)
    fun clear(incident: UUID)
}

interface CrashWakeLock {
    fun acquire(timeoutMs: Long)
    fun release()
}

interface CrashAlarmClient {
    fun start()
    fun pulse()
    fun announce(english: String, spanish: String)
    fun stop()
}
