package com.clusternav.android.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Looper
import androidx.core.content.ContextCompat
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.RideClock
import com.clusternav.core.guidance.AdmittedFix
import com.clusternav.core.guidance.LocationAdmission
import com.clusternav.core.guidance.LocationAdmissionResult
import com.clusternav.core.guidance.LocationSample
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

enum class LocationOwner {
    RIDE_TAB,
    PLANNING,
    NAVIGATION,
    FREE_RIDE,
    GROUP,
    GOOGLE_MAPS,
    PARKED_LOCATE
}

class AndroidLocationSource(
    private val context: Context,
    private val clock: RideClock
) {
    private val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val admission = LocationAdmission()
    private var running = false
    private var legacyStarted = false

    private val _activeOwners = MutableStateFlow<Set<LocationOwner>>(emptySet())
    val activeOwnersFlow: StateFlow<Set<LocationOwner>> = _activeOwners.asStateFlow()
    val activeOwners: Set<LocationOwner>
        get() = _activeOwners.value

    private val _permissionGranted = MutableStateFlow(hasFinePermission())
    val permissionGranted: StateFlow<Boolean> = _permissionGranted.asStateFlow()

    private val _latestSample = MutableStateFlow<LocationSample?>(null)
    val latestSample: StateFlow<LocationSample?> = _latestSample.asStateFlow()

    private val _latestFix = MutableStateFlow<AdmittedFix?>(null)
    val latestFix: StateFlow<AdmittedFix?> = _latestFix.asStateFlow()

    private val sampleListeners = LinkedHashMap<UUID, (LocationSample) -> Unit>()
    private val admittedFixListeners = LinkedHashMap<UUID, (AdmittedFix) -> Unit>()

    var onAdmittedFix: ((AdmittedFix) -> Unit)? = null
    var onSample: ((LocationSample) -> Unit)? = null

    private val listener = LocationListener { location -> handle(location) }

    fun addSampleListener(block: (LocationSample) -> Unit): UUID {
        val id = UUID.randomUUID()
        sampleListeners[id] = block
        return id
    }

    fun removeSampleListener(id: UUID) {
        sampleListeners.remove(id)
    }

    fun addAdmittedFixListener(block: (AdmittedFix) -> Unit): UUID {
        val id = UUID.randomUUID()
        admittedFixListeners[id] = block
        return id
    }

    fun removeAdmittedFixListener(id: UUID) {
        admittedFixListeners.remove(id)
    }

    fun hasFinePermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    fun hasAnyLocationPermission(): Boolean =
        hasFinePermission() ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    fun hasNotificationPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    fun hasBackgroundPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    fun refreshPermission() {
        _permissionGranted.value = hasFinePermission()
        if (_permissionGranted.value && (_activeOwners.value.isNotEmpty() || legacyStarted)) {
            startUpdatesIfNeeded()
        } else if (!_permissionGranted.value && running) {
            stopUpdatesInternal()
        }
    }

    fun acquire(owner: LocationOwner) {
        val updated = _activeOwners.value + owner
        _activeOwners.value = updated
        refreshPermission()
        if (_permissionGranted.value) {
            startUpdatesIfNeeded()
        }
    }

    fun release(owner: LocationOwner) {
        val updated = _activeOwners.value - owner
        _activeOwners.value = updated
        if (updated.isEmpty() && !legacyStarted) {
            stopUpdatesInternal()
        }
    }

    @SuppressLint("MissingPermission")
    fun start(includeNetworkFallback: Boolean = false) {
        legacyStarted = true
        refreshPermission()
        if (_permissionGranted.value) {
            startUpdatesIfNeeded()
        }
    }

    fun stop() {
        legacyStarted = false
        if (_activeOwners.value.isEmpty()) {
            stopUpdatesInternal()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startUpdatesIfNeeded() {
        if (!_permissionGranted.value || running) return
        running = true
        try {
            if (manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                manager.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    1_000L,
                    0f,
                    listener,
                    Looper.getMainLooper()
                )
            }
            val lastGps = runCatching { manager.getLastKnownLocation(LocationManager.GPS_PROVIDER) }.getOrNull()
            val initial = lastGps ?: if (_latestSample.value == null) {
                runCatching { manager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) }.getOrNull()
            } else {
                null
            }
            if (initial != null) {
                sampleOf(initial)?.let { s ->
                    // Raw last-known fix may help initial map centring only; never mark it admitted for guidance/health.
                    _latestSample.value = s
                    notifySample(s)
                }
            }
        } catch (_: SecurityException) {
            running = false
        } catch (_: IllegalArgumentException) {
            running = false
        }
    }

    private fun stopUpdatesInternal() {
        if (!running) return
        running = false
        try {
            manager.removeUpdates(listener)
        } catch (_: SecurityException) {
        }
    }

    fun resetAdmission() {
        admission.reset()
        _latestFix.value = null
    }

    private fun handle(location: Location) {
        val sample = sampleOf(location) ?: return
        val result = admission.admit(sample, clock.wallNowMs, clock.now)
        if (result is LocationAdmissionResult.Accepted) {
            _latestSample.value = sample
            _latestFix.value = result.admitted
            notifySample(sample)
            notifyAdmittedFix(result.admitted)
        }
    }

    private fun notifySample(sample: LocationSample) {
        onSample?.invoke(sample)
        sampleListeners.values.toList().forEach { it(sample) }
    }

    private fun notifyAdmittedFix(admitted: AdmittedFix) {
        onAdmittedFix?.invoke(admitted)
        admittedFixListeners.values.toList().forEach { it(admitted) }
    }

    private fun sampleOf(location: Location): LocationSample? {
        val coord = Coordinate.of(location.latitude, location.longitude) ?: return null
        val accuracy = if (location.hasAccuracy()) location.accuracy.toDouble() else -1.0
        val verticalAccuracy = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && location.hasVerticalAccuracy()) {
            location.verticalAccuracyMeters.toDouble()
        } else {
            null
        }
        val speedAccuracy = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && location.hasSpeedAccuracy()) {
            location.speedAccuracyMetersPerSecond.toDouble()
        } else {
            null
        }
        val courseAccuracy = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && location.hasBearingAccuracy()) {
            location.bearingAccuracyDegrees.toDouble()
        } else {
            null
        }
        return LocationSample(
            coordinate = coord,
            horizontalAccuracy = accuracy,
            timestampMs = location.time,
            altitude = if (location.hasAltitude()) location.altitude else null,
            verticalAccuracy = verticalAccuracy,
            speed = if (location.hasSpeed()) location.speed.toDouble() else null,
            speedAccuracy = speedAccuracy,
            course = if (location.hasBearing()) location.bearing.toDouble() else null,
            courseAccuracy = courseAccuracy
        )
    }
}
