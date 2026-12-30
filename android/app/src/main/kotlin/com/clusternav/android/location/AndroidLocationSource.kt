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

class AndroidLocationSource(
    private val context: Context,
    private val clock: RideClock
) {
    private val manager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private val admission = LocationAdmission()
    private var running = false

    private val _permissionGranted = MutableStateFlow(hasFinePermission())
    val permissionGranted: StateFlow<Boolean> = _permissionGranted.asStateFlow()

    private val _latestSample = MutableStateFlow<LocationSample?>(null)
    val latestSample: StateFlow<LocationSample?> = _latestSample.asStateFlow()

    private val _latestFix = MutableStateFlow<AdmittedFix?>(null)
    val latestFix: StateFlow<AdmittedFix?> = _latestFix.asStateFlow()

    var onAdmittedFix: ((AdmittedFix) -> Unit)? = null
    var onSample: ((LocationSample) -> Unit)? = null

    private val listener = LocationListener { location -> handle(location) }

    fun hasFinePermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    fun hasBackgroundPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    fun refreshPermission() {
        _permissionGranted.value = hasFinePermission()
    }

    @SuppressLint("MissingPermission")
    fun start(includeNetworkFallback: Boolean = false) {
        refreshPermission()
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
            if (includeNetworkFallback && manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                manager.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER,
                    3_000L,
                    5f,
                    listener,
                    Looper.getMainLooper()
                )
            }
            val last = manager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
            if (last != null) {
                sampleOf(last)?.let { s ->
                    // Raw last-known fix may help initial map centring only; never mark it admitted for guidance/health.
                    _latestSample.value = s
                    onSample?.invoke(s)
                }
            }
        } catch (_: SecurityException) {
            running = false
        } catch (_: IllegalArgumentException) {
            running = false
        }
    }

    fun stop() {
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
            onSample?.invoke(sample)
            onAdmittedFix?.invoke(result.admitted)
        }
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
