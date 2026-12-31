package com.clusternav.android.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
    private var gpsRegistered = false
    private var networkRegistered = false
    private var providersReceiverRegistered = false
    private var networkFallbackRequested = false
    private var legacyStarted = false
    private var inForeground = false
    var parkedBackgroundAllowed: () -> Boolean = { false }

    private val providersReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            _locationEnabled.value = isLocationEnabled()
            if (shouldRunUpdates()) {
                startUpdatesIfNeeded()
            }
        }
    }

    private val _activeOwners = MutableStateFlow<Set<LocationOwner>>(emptySet())
    val activeOwnersFlow: StateFlow<Set<LocationOwner>> = _activeOwners.asStateFlow()
    val activeOwners: Set<LocationOwner>
        get() = _activeOwners.value

    private val _permissionGranted = MutableStateFlow(hasFinePermission())
    val permissionGranted: StateFlow<Boolean> = _permissionGranted.asStateFlow()

    private val _locationEnabled = MutableStateFlow(isLocationEnabled())
    val locationEnabled: StateFlow<Boolean> = _locationEnabled.asStateFlow()

    fun isLocationEnabled(): Boolean = runCatching { manager.isLocationEnabled }.getOrDefault(false)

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
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    fun setForeground(foreground: Boolean) {
        if (inForeground == foreground) return
        inForeground = foreground
        if (shouldRunUpdates()) {
            startUpdatesIfNeeded()
        } else {
            stopUpdatesInternal()
        }
    }

    private fun shouldRunUpdates(): Boolean {
        if (!_permissionGranted.value) return false
        if (legacyStarted) return true
        val owners = _activeOwners.value
        if (owners.isEmpty()) return false
        if (inForeground) return true
        return owners.any { owner ->
            when (owner) {
                LocationOwner.NAVIGATION,
                LocationOwner.FREE_RIDE,
                LocationOwner.GROUP,
                LocationOwner.GOOGLE_MAPS -> true
                LocationOwner.PARKED_LOCATE -> parkedBackgroundAllowed() && hasBackgroundPermission()
                LocationOwner.RIDE_TAB,
                LocationOwner.PLANNING -> false
            }
        }
    }

    fun refreshPermission() {
        _permissionGranted.value = hasFinePermission()
        _locationEnabled.value = isLocationEnabled()
        if (shouldRunUpdates()) {
            startUpdatesIfNeeded()
        } else if (running || providersReceiverRegistered) {
            stopUpdatesInternal()
        }
    }

    fun acquire(owner: LocationOwner) {
        val updated = _activeOwners.value + owner
        _activeOwners.value = updated
        refreshPermission()
    }

    fun release(owner: LocationOwner) {
        val updated = _activeOwners.value - owner
        _activeOwners.value = updated
        if (!shouldRunUpdates()) {
            stopUpdatesInternal()
        }
    }

    @SuppressLint("MissingPermission")
    fun start(includeNetworkFallback: Boolean = false) {
        legacyStarted = true
        networkFallbackRequested = includeNetworkFallback
        refreshPermission()
    }

    fun stop() {
        legacyStarted = false
        networkFallbackRequested = false
        if (!shouldRunUpdates()) {
            stopUpdatesInternal()
        }
    }

    private fun registerProvidersReceiverIfNeeded() {
        if (providersReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(LocationManager.PROVIDERS_CHANGED_ACTION)
            addAction(LocationManager.MODE_CHANGED_ACTION)
        }
        runCatching {
            ContextCompat.registerReceiver(context, providersReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
            providersReceiverRegistered = true
        }
    }

    private fun unregisterProvidersReceiver() {
        if (!providersReceiverRegistered) return
        providersReceiverRegistered = false
        runCatching { context.unregisterReceiver(providersReceiver) }
    }

    @SuppressLint("MissingPermission")
    private fun startUpdatesIfNeeded() {
        if (!_permissionGranted.value) return
        registerProvidersReceiverIfNeeded()
        try {
            if (!gpsRegistered && runCatching { manager.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)) {
                manager.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    1_000L,
                    0f,
                    listener,
                    Looper.getMainLooper()
                )
                gpsRegistered = true
            }
            if (networkFallbackRequested && !networkRegistered) {
                val fusedAvailable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    runCatching { manager.isProviderEnabled(LocationManager.FUSED_PROVIDER) }.getOrDefault(false)
                val fallbackProvider = when {
                    fusedAvailable -> LocationManager.FUSED_PROVIDER
                    runCatching { manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) }.getOrDefault(false) -> LocationManager.NETWORK_PROVIDER
                    else -> null
                }
                if (fallbackProvider != null) {
                    manager.requestLocationUpdates(
                        fallbackProvider,
                        1_000L,
                        0f,
                        listener,
                        Looper.getMainLooper()
                    )
                    networkRegistered = true
                }
            }
            running = gpsRegistered || networkRegistered
            if (_latestSample.value == null && inForeground) {
                val lastGps = runCatching { manager.getLastKnownLocation(LocationManager.GPS_PROVIDER) }.getOrNull()
                val initial = lastGps ?: runCatching { manager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) }.getOrNull()
                if (initial != null) {
                    sampleOf(initial)?.let { s ->
                        // Raw last-known fix may help initial map centring only; never mark it admitted for guidance/health.
                        _latestSample.value = s
                        notifySample(s)
                    }
                }
            }
        } catch (_: SecurityException) {
            running = gpsRegistered || networkRegistered
        } catch (_: IllegalArgumentException) {
            running = gpsRegistered || networkRegistered
        }
    }

    private fun stopUpdatesInternal() {
        unregisterProvidersReceiver()
        if (!running && !gpsRegistered && !networkRegistered) return
        running = false
        gpsRegistered = false
        networkRegistered = false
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
        } else if (sample.horizontalAccuracy.isFinite() &&
            sample.horizontalAccuracy in 0.0..150.0 &&
            kotlin.math.abs(clock.wallNowMs - sample.timestampMs) <= 30_000L
        ) {
            _latestSample.value = sample
            notifySample(sample)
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
        val verticalAccuracy = if (location.hasVerticalAccuracy()) {
            location.verticalAccuracyMeters.toDouble()
        } else {
            null
        }
        val speedAccuracy = if (location.hasSpeedAccuracy()) {
            location.speedAccuracyMetersPerSecond.toDouble()
        } else {
            null
        }
        val courseAccuracy = if (location.hasBearingAccuracy()) {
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
