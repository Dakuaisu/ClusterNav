package com.clusternav.android.safety

import android.content.SharedPreferences
import androidx.core.content.edit
import com.clusternav.core.companion.CompanionCrashAlert
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.RideClock
import com.clusternav.core.guidance.AdmittedFix
import com.clusternav.core.safety.CrashDetector
import com.clusternav.core.safety.CrashMotionSample
import com.clusternav.core.safety.CrashPeak
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.ceil
import kotlin.time.Duration.Companion.seconds

enum class CrashIncidentPhase {
    COUNTDOWN,
    EMERGENCY,
    REHEARSAL_FINISHED
}

data class CrashIncident(
    val id: UUID,
    val rehearsal: Boolean,
    val deadline: MonotonicInstant,
    val remainingSeconds: Int,
    val phase: CrashIncidentPhase,
    val helpRequested: Boolean = false
)

class CrashWatch(
    private val clock: RideClock,
    private val scope: CoroutineScope,
    private val motion: CrashMotionClient,
    private val notifications: CrashNotificationClient,
    private val alarm: CrashAlarmClient,
    private val prefs: SharedPreferences,
    private val sendHelp: () -> UUID?,
    private val sendAllGood: (UUID) -> Unit,
    private val wakeLock: CrashWakeLock? = null
) {
    val trace = CrashTraceRecorder(prefs)

    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, false))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _monitoring = MutableStateFlow(false)
    val monitoring: StateFlow<Boolean> = _monitoring.asStateFlow()

    private val _motionStatus = MutableStateFlow(motion.status)
    val motionStatus: StateFlow<CrashMotionStatus> = _motionStatus.asStateFlow()

    private val _notificationsAllowed = MutableStateFlow<Boolean?>(null)
    val notificationsAllowed: StateFlow<Boolean?> = _notificationsAllowed.asStateFlow()

    private val _notificationProblem = MutableStateFlow<String?>(null)
    val notificationProblem: StateFlow<String?> = _notificationProblem.asStateFlow()

    private val _incident = MutableStateFlow<CrashIncident?>(null)
    val incident: StateFlow<CrashIncident?> = _incident.asStateFlow()

    private val _rideActive = MutableStateFlow(false)
    val rideActive: StateFlow<Boolean> = _rideActive.asStateFlow()

    var onChange: (() -> Unit)? = null
    var onPeak: ((CrashPeak) -> Unit)? = null

    private val detectorLock = Any()
    private val detector = CrashDetector()
    private var tickJob: Job? = null
    private var notificationIncident: UUID? = null
    private var helpInFlight: UUID? = null
    private var acknowledgedDuringHelp: UUID? = null
    private var helpMembership: Pair<UUID, UUID>? = null

    init {
        motion.onSample = { receive(it) }
        motion.onAltitude = { value, measuredAt ->
            if (_monitoring.value) trace.recordAltitude(value, measuredAt, clock.now)
        }
        motion.onStatus = { statusChanged(it) }
        notifications.onOkay = { okay(it) }
        notifications.onFailure = { id ->
            if (_incident.value?.id == id) {
                _notificationProblem.value = "Lock Screen notification unavailable."
                onChange?.invoke()
            }
        }
    }

    val companionAlert: CompanionCrashAlert?
        get() {
            val active = _incident.value ?: return null
            if (active.rehearsal) return null
            val text = if (active.phase == CrashIncidentPhase.COUNTDOWN) {
                "Possible crash. Are you OK? ${active.remainingSeconds} seconds."
            } else {
                "Possible crash. Check the phone for emergency options."
            }
            return CompanionCrashAlert(active.id, text)
        }

    val canRehearse: Boolean get() = !_rideActive.value && _incident.value == null

    fun setEnabled(on: Boolean) {
        if (_enabled.value == on) return
        _enabled.value = on
        prefs.edit { putBoolean(KEY_ENABLED, on) }
        if (on) {
            notifications.requestPermission { allowed -> _notificationsAllowed.value = allowed }
        } else {
            val active = _incident.value
            if (active != null && !active.rehearsal && active.phase == CrashIncidentPhase.COUNTDOWN) {
                dismiss(active)
            }
        }
        updateMonitoring()
    }

    fun setRideActive(active: Boolean) {
        if (_rideActive.value == active) return
        _rideActive.value = active
        val current = _incident.value
        if (active && current != null && current.rehearsal) {
            dismiss(current)
        }
        updateMonitoring()
    }

    private fun updateMonitoring() {
        val wanted = _enabled.value && _rideActive.value
        if (wanted && !_monitoring.value) {
            synchronized(detectorLock) { detector.reset() }
            _monitoring.value = true
            motion.start()
        } else if (!wanted && _monitoring.value) {
            _monitoring.value = false
            motion.stop()
            synchronized(detectorLock) { detector.reset() }
        }
    }

    fun receive(fix: AdmittedFix) {
        if (!_monitoring.value) return
        val events = synchronized(detectorLock) { detector.accept(fix, clock.now) }
        handle(events)
    }

    private fun receive(sample: CrashMotionSample) {
        if (!_monitoring.value) return
        val now = clock.now
        trace.record(sample, now)
        val events = synchronized(detectorLock) { detector.accept(sample, now) }
        if (events.isNotEmpty()) {
            scope.launch { handle(events) }
        }
    }

    private fun handle(events: List<CrashDetector.Event>) {
        for (ev in events) {
            when (ev) {
                is CrashDetector.Event.Peak -> {
                    trace.peak(ev.peak.measuredAt)
                    onPeak?.invoke(ev.peak)
                }
                is CrashDetector.Event.PossibleCrash -> possibleCrash()
            }
        }
    }

    fun possibleCrash() {
        if (!_enabled.value || !_rideActive.value || _incident.value != null) return
        begin(rehearsal = false)
    }

    fun rehearse(): Boolean {
        if (!canRehearse) return false
        begin(rehearsal = true)
        return true
    }

    private fun begin(rehearsal: Boolean) {
        val id = UUID.randomUUID()
        _notificationProblem.value = null
        _incident.value = CrashIncident(
            id = id,
            rehearsal = rehearsal,
            deadline = clock.now + COUNTDOWN,
            remainingSeconds = 30,
            phase = CrashIncidentPhase.COUNTDOWN
        )
        if (!rehearsal) {
            wakeLock?.acquire(45_000L)
            notificationIncident = id
            notifications.post(id)
        }
        alarm.start()
        announce(rehearsal)
        onChange?.invoke()
        schedule(id)
    }

    fun okay(id: UUID) {
        val active = _incident.value ?: return
        if (active.id != id) return
        val needsAllGood = !active.rehearsal &&
            active.phase == CrashIncidentPhase.EMERGENCY &&
            active.helpRequested
        val rider = helpMembership?.takeIf { it.first == id }?.second
        if (helpInFlight == id) acknowledgedDuringHelp = id
        dismiss(active)
        synchronized(detectorLock) { detector.reset() }
        if (needsAllGood && rider != null) sendAllGood(rider)
    }

    /** Only when the rider asks: a pothole and a red light after it can look like a crash. */
    fun requestHelp(id: UUID) {
        val current = _incident.value ?: return
        if (current.id != id || current.rehearsal ||
            current.phase != CrashIncidentPhase.EMERGENCY || current.helpRequested
        ) {
            return
        }
        helpInFlight = id
        val rider = sendHelp()
        helpInFlight = null
        if (acknowledgedDuringHelp == id) {
            acknowledgedDuringHelp = null
            if (rider != null) sendAllGood(rider)
            return
        }
        val stillActive = _incident.value ?: return
        if (stillActive.id != id || stillActive.phase != CrashIncidentPhase.EMERGENCY) return
        helpMembership = rider?.let { id to it }
        _incident.value = stillActive.copy(helpRequested = rider != null)
        onChange?.invoke()
    }

    fun catchUp() {
        val active = _incident.value ?: return
        if (active.phase == CrashIncidentPhase.COUNTDOWN) tick(active.id)
    }

    fun refreshMotionStatus() {
        statusChanged(motion.status)
    }

    private fun schedule(id: UUID) {
        tickJob?.cancel()
        tickJob = scope.launch {
            delay(1_000L)
            tick(id)
        }
    }

    private fun tick(id: UUID) {
        val current = _incident.value ?: return
        if (current.id != id || current.phase != CrashIncidentPhase.COUNTDOWN) return
        val leftSec = (current.deadline - clock.now).inWholeMilliseconds / 1_000.0
        if (leftSec <= 0.0) {
            _incident.value = current.copy(
                remainingSeconds = 0,
                phase = if (current.rehearsal) CrashIncidentPhase.REHEARSAL_FINISHED else CrashIncidentPhase.EMERGENCY
            )
            tickJob?.cancel()
            tickJob = null
            wakeLock?.release()
            alarm.stop()
            if (!current.rehearsal) notifications.postEmergency(id)
            onChange?.invoke()
            return
        }
        val remaining = ceil(leftSec).toInt()
        if (remaining != current.remainingSeconds) {
            _incident.value = current.copy(remainingSeconds = remaining)
            alarm.pulse()
            if (remaining % 5 == 0) announce(current.rehearsal)
            onChange?.invoke()
        }
        schedule(id)
    }

    private fun dismiss(current: CrashIncident) {
        tickJob?.cancel()
        tickJob = null
        wakeLock?.release()
        if (current.phase == CrashIncidentPhase.COUNTDOWN) alarm.stop()
        if (!current.rehearsal) clearNotification(current.id)
        if (helpMembership?.first == current.id) helpMembership = null
        _incident.value = null
        onChange?.invoke()
    }

    private fun clearNotification(id: UUID) {
        if (notificationIncident != id) return
        notificationIncident = null
        notifications.clear(id)
    }

    private fun announce(rehearsal: Boolean) {
        if (rehearsal) {
            alarm.announce(
                "This is a rehearsal. Tap I'm OK to stop it.",
                "Esto es un ensayo. Pulsa Estoy bien para detenerlo."
            )
        } else {
            alarm.announce(
                "Possible crash. Tap I'm OK to cancel the alert.",
                "Posible accidente. Pulsa Estoy bien para cancelar la alerta."
            )
        }
    }

    private fun statusChanged(status: CrashMotionStatus) {
        _motionStatus.value = status
        if (status == CrashMotionStatus.DENIED ||
            status == CrashMotionStatus.RESTRICTED ||
            status == CrashMotionStatus.UNAVAILABLE
        ) {
            if (_monitoring.value) {
                _monitoring.value = false
                motion.stop()
                synchronized(detectorLock) { detector.reset() }
            }
        } else if (_enabled.value && _rideActive.value && !_monitoring.value) {
            updateMonitoring()
        }
    }

    companion object {
        const val KEY_ENABLED = "crashDetectionEnabled"
        val COUNTDOWN = 30.seconds
    }
}
