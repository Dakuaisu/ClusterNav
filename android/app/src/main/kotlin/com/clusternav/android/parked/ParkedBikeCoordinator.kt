package com.clusternav.android.parked

import android.content.Context
import android.os.PowerManager
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.location.LocationOwner
import com.clusternav.android.persistence.ParkedBikeStore
import com.clusternav.core.domain.RideClock
import com.clusternav.core.guidance.LocationSample
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.abs

interface ParkingLocator {
    fun locate(inBackground: Boolean, onResult: (LocationSample?) -> Unit)
    fun cancel()
}

class AndroidParkingLocator(
    context: Context,
    private val locationSource: AndroidLocationSource,
    private val clock: RideClock,
    private val scope: CoroutineScope
) : ParkingLocator {
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private var wakeLock: PowerManager.WakeLock? = null
    private var listenerId: UUID? = null
    private var timeoutJob: Job? = null
    private var best: LocationSample? = null
    private var callback: ((LocationSample?) -> Unit)? = null
    private var active = false

    override fun locate(inBackground: Boolean, onResult: (LocationSample?) -> Unit) {
        cancel()
        active = true
        best = null
        callback = onResult

        val pm = powerManager
        if (inBackground && pm != null) {
            runCatching {
                val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "clusternav:parked-locate")
                wl.setReferenceCounted(false)
                wl.acquire(WAKELOCK_MS)
                wakeLock = wl
            }
        }

        listenerId = locationSource.addSampleListener { sample -> onSample(sample) }
        timeoutJob = scope.launch {
            delay(TIMEOUT_MS)
            finish()
        }
        locationSource.acquire(LocationOwner.PARKED_LOCATE)
    }

    override fun cancel() {
        callback = null
        finish()
    }

    private fun onSample(sample: LocationSample) {
        if (!active) return
        val acc = sample.horizontalAccuracy
        val ageMs = abs(clock.wallNowMs - sample.timestampMs)
        if (acc.isFinite() && acc in 0.0..USABLE_ACCURACY_M && ageMs < 15_000L) {
            val prev = best
            if (prev == null || acc < prev.horizontalAccuracy) {
                best = sample
            }
            if (acc <= GOOD_ACCURACY_M) {
                finish()
            }
        }
    }

    private fun finish() {
        if (!active) return
        active = false
        timeoutJob?.cancel()
        timeoutJob = null
        listenerId?.let { locationSource.removeSampleListener(it) }
        listenerId = null
        locationSource.release(LocationOwner.PARKED_LOCATE)
        wakeLock?.let { wl ->
            runCatching { if (wl.isHeld) wl.release() }
        }
        wakeLock = null
        val answer = callback
        val sample = best
        callback = null
        best = null
        answer?.invoke(sample)
    }

    companion object {
        const val GOOD_ACCURACY_M = 30.0
        const val USABLE_ACCURACY_M = 100.0
        const val TIMEOUT_MS = 10_000L
        const val WAKELOCK_MS = 12_000L
    }
}

class ParkedBikeCoordinator(
    private val store: ParkedBikeStore,
    private val locator: ParkingLocator,
    private val clock: RideClock,
    private val autoSaveEnabled: () -> Boolean,
    private val hasLocationPermission: () -> Boolean,
    private val hasBackgroundPermission: () -> Boolean,
    private val isInBackground: () -> Boolean = { false },
    private val backgroundSaveEnabled: () -> Boolean = { true }
) {
    private val _isLocating = MutableStateFlow(false)
    val isLocating: StateFlow<Boolean> = _isLocating.asStateFlow()

    private var parksWhenStopped = false
    private var rodeOn = false
    private var locatesForRider = false

    val isOnTheMove: Boolean
        get() = parksWhenStopped && rodeOn

    fun saveHere() {
        locate(manual = true, fallback = null)
    }

    fun bikeConnected() {
        parksWhenStopped = false
        if (!locatesForRider) {
            locator.cancel()
            _isLocating.value = false
        }
        store.bikeConnected()
    }

    private fun allowsAutomaticSave(): Boolean =
        autoSaveEnabled() && (!isInBackground() || backgroundSaveEnabled())

    fun bikeLeft(recent: LocationSample?, duringRide: Boolean) {
        if (!autoSaveEnabled()) return
        if (!allowsAutomaticSave()) {
            parksWhenStopped = false
            store.missed(manual = false, needsBackground = false)
            return
        }
        val nowMs = clock.wallNowMs
        if (duringRide && recent != null && (recent.cleanSpeed ?: 0.0) > RIDING_MPS &&
            isFresh(recent, nowMs, maxAgeMs = 15_000L, maxAccuracyM = 100.0)
        ) {
            parksWhenStopped = true
            rodeOn = true
            return
        }
        parksWhenStopped = false
        if (recent != null && isFresh(recent, nowMs, maxAgeMs = 15_000L, maxAccuracyM = 30.0)) {
            store.save(recent, manual = false)
            return
        }
        val fallback = recent?.takeIf { isFresh(it, nowMs, maxAgeMs = 60_000L, maxAccuracyM = 100.0) }
        locate(manual = false, fallback = fallback)
    }

    fun moved(sample: LocationSample) {
        if (!parksWhenStopped) return
        val speed = sample.cleanSpeed ?: return
        if (speed > WALKING_MPS) rodeOn = true
        if (rodeOn && speed < 1.0 && allowsAutomaticSave() && sample.horizontalAccuracy.isFinite() && sample.horizontalAccuracy in 0.0..30.0) {
            rodeOn = false
            store.save(sample, manual = false)
        }
    }

    fun rideEnds(last: LocationSample?, ridesOn: Boolean = false) {
        if (isOnTheMove && allowsAutomaticSave()) {
            locate(manual = false, fallback = last)
        }
        parksWhenStopped = parksWhenStopped && ridesOn
        rodeOn = false
    }

    private fun locate(manual: Boolean, fallback: LocationSample?) {
        if (!manual && locatesForRider) return
        if (!manual && !allowsAutomaticSave()) {
            store.missed(manual = false, needsBackground = false)
            return
        }
        if (!hasLocationPermission()) {
            store.missed(manual = manual)
            return
        }
        val inBg = isInBackground()
        val needsBg = !manual && inBg && !hasBackgroundPermission()
        if (inBg && !manual && !hasBackgroundPermission()) {
            if (fallback != null && allowsAutomaticSave()) {
                store.save(fallback, manual = false)
            } else {
                store.missed(manual = false, needsBackground = needsBg)
            }
            return
        }
        _isLocating.value = true
        locatesForRider = manual
        locator.locate(inBackground = inBg) { sample ->
            _isLocating.value = false
            locatesForRider = false
            if (!manual && !allowsAutomaticSave()) return@locate
            val chosen = sample ?: fallback
            if (chosen != null) {
                store.save(chosen, manual = manual)
            } else {
                store.missed(manual = manual, needsBackground = needsBg)
            }
        }
    }

    private fun isFresh(sample: LocationSample, nowMs: Long, maxAgeMs: Long, maxAccuracyM: Double): Boolean =
        abs(nowMs - sample.timestampMs) <= maxAgeMs &&
            sample.horizontalAccuracy.isFinite() &&
            sample.horizontalAccuracy in 0.0..maxAccuracyM

    companion object {
        const val RIDING_MPS = 3.0
        const val WALKING_MPS = 2.2
    }
}
