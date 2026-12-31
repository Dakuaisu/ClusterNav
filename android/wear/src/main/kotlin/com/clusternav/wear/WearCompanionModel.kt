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
    private val nowMs: () -> Long = { System.currentTimeMillis() }
) {
    private val _snapshot = MutableStateFlow<WatchSnapshot?>(null)
    val snapshot: StateFlow<WatchSnapshot?> = _snapshot.asStateFlow()

    private val _reachable = MutableStateFlow(false)
    val reachable: StateFlow<Boolean> = _reachable.asStateFlow()

    private val _actionMessage = MutableStateFlow<String?>(null)
    val actionMessage: StateFlow<String?> = _actionMessage.asStateFlow()

    private val inbox = WatchInbox()
    private val crashHaptics = WatchCrashHapticState()

    init {
        transport.onMessage = { receive(it) }
        transport.onReachability = { _reachable.value = it }
        transport.onFailure = { id ->
            if (_snapshot.value?.currentCrash(nowMs())?.id == id) {
                _actionMessage.value = "Could not reach the phone. Check the phone."
            }
        }
        transport.start()
    }

    fun okay(id: String) {
        val now = nowMs()
        if (_snapshot.value?.currentCrash(now)?.id != id) {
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
        val cue = inbox.receive(message, nowMs())
        _snapshot.value = inbox.snapshot
        if (previous?.crash?.id != _snapshot.value?.crash?.id) {
            _actionMessage.value = null
        }
        if (previous?.scope != null && _snapshot.value?.scope == null) {
            navigation.stop()
        }
        if (cue == null) return
        if (cue == WatchCue.STOPPED) {
            navigation.stop()
        }
        val pattern = cue.haptic(navigationActive = navigation.isActive) ?: return
        play(pattern)
    }

    private fun play(pattern: WatchHaptic) {
        val now = nowMs()
        val incident = if (pattern == WatchHaptic.CRASH) _snapshot.value?.currentCrash(now)?.id else null
        val session = if (pattern == WatchHaptic.CRASH) navigation.activeSessionId else null
        val ride = if (pattern == WatchHaptic.CRASH) _snapshot.value?.scope?.session else null
        if (pattern == WatchHaptic.CRASH) {
            if (incident == null || session == null || !crashHaptics.begin(incident)) return
        }
        for (pulse in pattern.pulses) {
            if (pulse.delayMs == 0L) {
                haptics.play(pulse.haptic)
            } else if (incident != null && session != null) {
                scope.launch {
                    delay(pulse.delayMs)
                    val stillCurrent = _snapshot.value?.crashHapticIsCurrent(
                        incident = incident,
                        navigationActive = navigation.isActive,
                        expectedSession = session,
                        currentSession = navigation.activeSessionId,
                        expectedRide = ride,
                        nowMs = nowMs()
                    ) == true
                    if (stillCurrent) {
                        haptics.play(pulse.haptic)
                    }
                }
            }
        }
    }
}
