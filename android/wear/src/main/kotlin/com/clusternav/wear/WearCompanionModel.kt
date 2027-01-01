package com.clusternav.wear

import com.clusternav.core.watch.WatchCrashHapticState
import com.clusternav.core.watch.WatchCue
import com.clusternav.core.watch.WatchHaptic
import com.clusternav.core.watch.WatchInbox
import com.clusternav.core.watch.WatchMessage
import com.clusternav.core.watch.WatchOkay
import com.clusternav.core.watch.WatchSnapshot
import com.clusternav.core.watch.crashHapticIsCurrent
import com.clusternav.core.watch.haptic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class WearCompanionModel(
    val navigation: WearNavigationSession,
    private val transport: WearTransport,
    private val haptics: WearHapticPlayer,
    private val scope: CoroutineScope,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val onBackgroundAlert: ((WatchCue, WatchSnapshot) -> Unit)? = null,
    private val onClearBackgroundAlert: (() -> Unit)? = null
) {
    private val _snapshot = MutableStateFlow<WatchSnapshot?>(null)
    val snapshot: StateFlow<WatchSnapshot?> = _snapshot.asStateFlow()

    private val _reachable = MutableStateFlow(false)
    val reachable: StateFlow<Boolean> = _reachable.asStateFlow()

    private val _actionMessage = MutableStateFlow<String?>(null)
    val actionMessage: StateFlow<String?> = _actionMessage.asStateFlow()

    private val inbox = WatchInbox()
    private val crashHaptics = WatchCrashHapticState()
    private var lastAlertedCrashId: String? = null

    init {
        transport.onMessage = { receive(it) }
        transport.onReachability = { _reachable.value = it }
        transport.onFailure = { id ->
            if (_snapshot.value?.displayCrash(nowMs())?.id == id) {
                _actionMessage.value = "Could not reach the phone. Check the phone."
            }
        }
        transport.start()
    }

    fun okay(id: String) {
        val now = nowMs()
        if (_snapshot.value?.displayCrash(now)?.id != id) {
            _actionMessage.value = "Phone status is out of date. Check the phone."
            return
        }
        if (transport.sendOkay(WatchOkay(incident = id, sentAtMs = now))) {
            _actionMessage.value = "Request sent. Check the phone."
        } else {
            _actionMessage.value = "Phone not reachable. Check the phone."
        }
    }

    fun stop() {
        transport.stop()
    }

    private fun receive(message: WatchMessage) {
        val previous = inbox.snapshot
        val now = nowMs()
        val cue = inbox.receive(message, now)
        val updated = inbox.snapshot
        _snapshot.value = updated
        if (previous?.crash?.id != updated?.crash?.id) {
            _actionMessage.value = null
        }
        if (updated != null && updated.crash == null) {
            lastAlertedCrashId = null
            onClearBackgroundAlert?.invoke()
        }
        if (previous?.scope != null && updated?.scope == null) {
            navigation.stop()
        }
        if (cue == null) {
            // Keep WatchInbox.receive(Snapshot) returning null while still alerting on new Snapshot-delivered crashes.
            if (message is WatchMessage.Snapshot &&
                updated != null &&
                updated.crash != null &&
                updated.crash?.id != previous?.crash?.id &&
                updated.displayCrash(now) != null
            ) {
                val crashId = updated.crash?.id
                if (crashId != null && crashId != lastAlertedCrashId) {
                    lastAlertedCrashId = crashId
                    onBackgroundAlert?.invoke(WatchCue.CRASH, updated)
                }
                play(WatchHaptic.CRASH)
            }
            return
        }
        if (cue == WatchCue.STOPPED) {
            navigation.stop()
        }
        if (cue == WatchCue.CRASH && updated != null) {
            val crashId = updated.displayCrash(now)?.id ?: updated.crash?.id
            if (crashId != null && crashId != lastAlertedCrashId) {
                lastAlertedCrashId = crashId
                onBackgroundAlert?.invoke(cue, updated)
            }
        } else if (cue == WatchCue.GROUP_SOS && updated != null) {
            onBackgroundAlert?.invoke(cue, updated)
        }
        val pattern = cue.haptic(navigationActive = navigation.isActive) ?: return
        play(pattern)
    }

    private fun play(pattern: WatchHaptic) {
        val now = nowMs()
        val incident = if (pattern == WatchHaptic.CRASH) _snapshot.value?.displayCrash(now)?.id else null
        val session = if (pattern == WatchHaptic.CRASH) navigation.activeSessionId else null
        val ride = if (pattern == WatchHaptic.CRASH) _snapshot.value?.scope?.session else null
        if (pattern == WatchHaptic.CRASH) {
            if (incident == null || !crashHaptics.begin(incident)) return
        }
        for (pulse in pattern.pulses) {
            if (pulse.delayMs == 0L) {
                haptics.play(pulse.haptic)
            } else if (incident != null) {
                scope.launch {
                    delay(pulse.delayMs)
                    val snap = _snapshot.value ?: return@launch
                    val stillCurrent = if (session != null) {
                        snap.crashHapticIsCurrent(
                            incident = incident,
                            navigationActive = navigation.isActive,
                            expectedSession = session,
                            currentSession = navigation.activeSessionId,
                            expectedRide = ride,
                            nowMs = nowMs()
                        )
                    } else {
                        snap.scope?.session == ride && snap.displayCrash(nowMs())?.id == incident
                    }
                    if (stillCurrent) {
                        haptics.play(pulse.haptic)
                    }
                }
            }
        }
    }
}
