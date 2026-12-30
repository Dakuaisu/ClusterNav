package com.clusternav.android.parked

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.location.LocationOwner
import com.clusternav.android.navigation.makeGpsLocation
import com.clusternav.android.persistence.ParkedBikeStore
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.guidance.LocationSample
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.io.path.createTempDirectory
import kotlin.time.Duration.Companion.seconds

private class FakeParkingLocator(
    var result: LocationSample? = null,
    var completeImmediately: Boolean = true
) : ParkingLocator {
    var calls = 0
    var lastInBackground = false
    var cancelled = false
    private var pending: ((LocationSample?) -> Unit)? = null

    override fun locate(inBackground: Boolean, onResult: (LocationSample?) -> Unit) {
        calls++
        lastInBackground = inBackground
        cancelled = false
        if (completeImmediately) {
            onResult(result)
        } else {
            pending = onResult
        }
    }

    override fun cancel() {
        cancelled = true
        pending = null
    }

    fun deliver(sample: LocationSample?) {
        pending?.invoke(sample)
        pending = null
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class ParkedBikeWiringTests {

    private fun sample(lat: Double, lon: Double, wallMs: Long, acc: Double = 10.0, speed: Double? = 0.0) =
        LocationSample(
            coordinate = Coordinate.of(lat, lon)!!,
            horizontalAccuracy = acc,
            timestampMs = wallMs,
            speed = speed
        )

    @Test
    fun disconnectSavesOrWaitsForStopPreservesManualPinAndMarksConnectedSince() {
        val dir = createTempDirectory("parked-test").toFile()
        try {
            val clock = ManualClock(initialWallMs = 1_767_000_000_000L)
            val store = ParkedBikeStore(dir)
            val locator = FakeParkingLocator()
            var autoSave = true
            var hasPerm = true
            var hasBg = true
            var inBg = false
            val coord = ParkedBikeCoordinator(
                store = store,
                locator = locator,
                clock = clock,
                autoSaveEnabled = { autoSave },
                hasLocationPermission = { hasPerm },
                hasBackgroundPermission = { hasBg },
                isInBackground = { inBg }
            )

            // 1. Manual pin is preserved if auto-disconnect happens within 150 m before reconnecting.
            locator.result = sample(28.6000, 77.2000, clock.wallNowMs, acc = 8.0)
            coord.saveHere()
            assertEquals(false, store.parked.value?.automatic)
            assertEquals(28.6000, store.parked.value!!.coordinate.latitude, 0.0001)

            // Disconnect ~55 m away -> keeps manual pin!
            coord.bikeLeft(sample(28.6005, 77.2000, clock.wallNowMs, acc = 8.0), duringRide = false)
            assertEquals(false, store.parked.value?.automatic)
            assertEquals(28.6000, store.parked.value!!.coordinate.latitude, 0.0001)

            // Reconnecting marks connectedSince = true.
            coord.bikeConnected()
            assertTrue(store.parked.value!!.connectedSince)

            // 2. Disconnect at riding speed during a ride waits until rider stops.
            coord.bikeLeft(sample(28.6010, 77.2000, clock.wallNowMs, acc = 10.0, speed = 12.0), duringRide = true)
            assertTrue(coord.isOnTheMove)
            assertEquals(28.6000, store.parked.value!!.coordinate.latitude, 0.0001)

            // Still moving: nothing saved yet.
            coord.moved(sample(28.6050, 77.2000, clock.wallNowMs, acc = 10.0, speed = 5.0))
            assertEquals(28.6000, store.parked.value!!.coordinate.latitude, 0.0001)

            // Stops -> saves automatically!
            coord.moved(sample(28.6100, 77.2000, clock.wallNowMs, acc = 8.0, speed = 0.0))
            assertEquals(28.6100, store.parked.value!!.coordinate.latitude, 0.0001)
            assertEquals(true, store.parked.value?.automatic)
            assertFalse(store.parked.value!!.connectedSince)

            // 3. Auto-save off ignores disconnect.
            autoSave = false
            coord.bikeLeft(sample(28.6200, 77.2000, clock.wallNowMs, acc = 8.0, speed = 0.0), duringRide = false)
            assertEquals(28.6100, store.parked.value!!.coordinate.latitude, 0.0001)

            // 4. Background disconnect without background permission reports clear problem when locate yields null.
            autoSave = true
            hasBg = false
            inBg = true
            locator.result = null
            coord.bikeLeft(null, duringRide = false)
            assertNotNull(store.problem.value)
            assertTrue(store.problem.value!!.contains("locked", ignoreCase = true))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun androidParkingLocatorAcquiresOwnerStopsEarlyOnGoodFixAndReleasesOnFinish() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val clock = ManualClock(initialWallMs = 1_767_000_000_000L)
        val location = AndroidLocationSource(app, clock)
        val scope = TestScope(StandardTestDispatcher())
        val locator = AndroidParkingLocator(app, location, clock, scope)

        var got: LocationSample? = null
        locator.locate(inBackground = false) { got = it }
        assertTrue(location.activeOwners.contains(LocationOwner.PARKED_LOCATE))

        val baseNanos = SystemClock.elapsedRealtimeNanos() + 2_000_000_000L
        lm.simulateLocation(makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 12f, elapsedNanos = baseNanos))
        shadowOf(Looper.getMainLooper()).idle()
        assertNotNull(got)
        assertEquals(28.6000, got!!.coordinate.latitude, 0.0001)
        assertFalse(location.activeOwners.contains(LocationOwner.PARKED_LOCATE))
    }

    @Test
    fun androidParkingLocatorTimesOutAfterTenSecondsAndReleasesOwner() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val clock = ManualClock(initialWallMs = 1_767_000_000_000L)
        val location = AndroidLocationSource(app, clock)
        val scope = TestScope(StandardTestDispatcher())
        val locator = AndroidParkingLocator(app, location, clock, scope)

        var timedOut = false
        locator.locate(inBackground = true) { timedOut = (it == null) }
        assertTrue(location.activeOwners.contains(LocationOwner.PARKED_LOCATE))
        clock.advance(10.seconds)
        scope.advanceTimeBy(10_500L)
        scope.runCurrent()
        assertTrue(timedOut)
        assertFalse(location.activeOwners.contains(LocationOwner.PARKED_LOCATE))
    }

    @Test
    fun backgroundDisconnectHonoursParkedBackgroundSwitchEvenWhenPermissionGranted() {
        val dir = createTempDirectory("parked-switch-").toFile()
        try {
            val clock = ManualClock(initialWallMs = 1_767_000_000_000L)
            val store = ParkedBikeStore(dir)
            val locator = FakeParkingLocator(result = sample(28.6100, 77.2100, clock.wallNowMs, acc = 8.0))
            var bgSwitch = false
            val coord = ParkedBikeCoordinator(
                store = store,
                locator = locator,
                clock = clock,
                autoSaveEnabled = { true },
                hasLocationPermission = { true },
                hasBackgroundPermission = { true },
                isInBackground = { true },
                backgroundSaveEnabled = { bgSwitch }
            )

            // Switch OFF in background -> MUST NOT call locator.locate even with permission granted.
            coord.bikeLeft(null, duringRide = false)
            assertEquals("locator must not be invoked when parkedBackgroundSave is off", 0, locator.calls)
            assertNotNull(store.problem.value)

            // Switch ON in background -> invokes locator.locate and saves spot.
            bgSwitch = true
            coord.bikeLeft(null, duringRide = false)
            assertEquals(1, locator.calls)
            assertNotNull(store.parked.value)
        } finally {
            dir.deleteRecursively()
        }
    }
}
