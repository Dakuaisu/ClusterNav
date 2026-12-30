package com.clusternav.android.ble

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.clusternav.core.domain.ClusterGATT
import com.clusternav.core.domain.GuidanceStep
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.SessionId
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.protocol.TbtFrame
import com.clusternav.core.session.DashboardDelivery
import com.clusternav.core.session.SessionCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class AndroidBlePumpQueueTests {

    private class BajajHarness(
        val app: Application,
        val prefsName: String
    ) {
        val mac = "22:33:44:55:66:77"
        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val scope = TestScope(StandardTestDispatcher())
        val svc = BluetoothGattService(UUID.fromString(ClusterGATT.SERVICE), BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val navCh = BluetoothGattCharacteristic(
            UUID.fromString(ClusterGATT.NAVIGATION),
            BluetoothGattCharacteristic.PROPERTY_WRITE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        val statusCh = BluetoothGattCharacteristic(
            UUID.fromString(ClusterGATT.GENERAL_STATUS),
            BluetoothGattCharacteristic.PROPERTY_WRITE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        val writtenFrames = mutableListOf<Pair<String, ByteArray>>()
        var acceptWrite: (BluetoothGattCharacteristic, ByteArray, Int) -> Boolean = { _, _, _ -> true }
        var rssiReads = 0
        lateinit var gatt: BluetoothGatt
        lateinit var cb: BluetoothGattCallback
        val link: AndroidBleLink

        init {
            shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
            val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
            shadowOf(adapter).setEnabled(true)
            shadowOf(adapter.getRemoteDevice(mac)).setName("N250")
            svc.addCharacteristic(navCh)
            svc.addCharacteristic(statusCh)
            val prefs = app.getSharedPreferences(prefsName, Context.MODE_PRIVATE).apply {
                edit().clear().putBoolean(AndroidBleLink.KEY_STATUS_DISABLED_BY_USER, true).commit()
            }
            link = AndroidBleLink(
                context = app,
                scope = scope,
                clock = clock,
                coordinator = coordinator,
                prefs = prefs,
                hondaKeyStore = HondaKeyStore(app),
                gattConnector = { device, callback ->
                    cb = callback
                    @Suppress("DEPRECATION")
                    device.connectGatt(app, false, callback, BluetoothDevice.TRANSPORT_LE).also { gatt = it }
                },
                characteristicWriter = { _, ch, payload, writeType ->
                    if (!acceptWrite(ch, payload, writeType)) {
                        false
                    } else {
                        writtenFrames.add(ch.uuid.toString().uppercase() to payload.copyOf())
                        true
                    }
                },
                servicesProvider = { listOf(svc) },
                rssiReader = {
                    rssiReads += 1
                    true
                },
                mtuRequester = { _, _ -> true },
                serviceDiscoverer = { true }
            )
        }

        fun connectToReadyWithRssiInFlight() {
            link.connect(mac)
            cb.onConnectionStateChange(gatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
            scope.runCurrent()
            cb.onMtuChanged(gatt, 185, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            cb.onServicesDiscovered(gatt, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            assertTrue("Expected link to be Ready", link.state.value.isReady)
            // Initial connect clear is in flight; complete it so ReadRemoteRssi becomes inFlight in gattQueue.
            cb.onCharacteristicWrite(gatt, navCh, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            assertTrue("Expected ReadRemoteRssi to be in flight", rssiReads == 1)
        }

        fun close() {
            link.close()
        }
    }

    @Test
    fun oldTurnSubmittedWhileRssiInFlightIsNeverSentAfterStop() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val h = BajajHarness(app, "pump-queue-stop")
        try {
            h.connectToReadyWithRssiInFlight()
            h.writtenFrames.clear()

            val sessionId = SessionId()
            h.coordinator.beginSession(sessionId)
            h.coordinator.receive(
                NavigationSnapshot(
                    session = sessionId,
                    generation = h.coordinator.generation,
                    observedAt = h.clock.now,
                    state = NavigationState.Active,
                    step = GuidanceStep(maneuver = Maneuver.TURN_LEFT, distanceMetres = 250, roadText = "MG Rd"),
                    remainingMetres = 2_000,
                    remainingSeconds = 180
                )
            )
            // Stop arrives while ReadRemoteRssi is still in flight.
            h.coordinator.endSession()

            // Now RSSI finishes.
            h.cb.onReadRemoteRssi(h.gatt, -60, BluetoothGatt.GATT_SUCCESS)
            h.scope.runCurrent()

            val stopFrame = TbtFrame.stop()
            val navWrites = h.writtenFrames.filter { it.first == ClusterGATT.NAVIGATION }
            assertTrue(
                "Expected Stop clear frame after RSSI finishes, got all=${h.writtenFrames.map { it.first + ':' + it.second.size }}",
                navWrites.any { it.second.contentEquals(stopFrame) }
            )
            assertFalse(
                "Old TURN_LEFT frame must NEVER be written after Stop was pressed",
                navWrites.any { !it.second.contentEquals(stopFrame) }
            )
        } finally {
            h.close()
        }
    }

    @Test
    fun newerTurnSupersedesOlderTurnQueuedBehindRssi() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val h = BajajHarness(app, "pump-queue-supersede")
        try {
            h.connectToReadyWithRssiInFlight()
            h.writtenFrames.clear()

            val sessionId = SessionId()
            h.coordinator.beginSession(sessionId)
            h.coordinator.receive(
                NavigationSnapshot(
                    session = sessionId,
                    generation = h.coordinator.generation,
                    observedAt = h.clock.now,
                    state = NavigationState.Active,
                    step = GuidanceStep(maneuver = Maneuver.TURN_LEFT, distanceMetres = 400, roadText = "First Rd"),
                    remainingMetres = 2_000,
                    remainingSeconds = 180
                )
            )
            h.coordinator.receive(
                NavigationSnapshot(
                    session = sessionId,
                    generation = h.coordinator.generation,
                    observedAt = h.clock.now,
                    state = NavigationState.Active,
                    step = GuidanceStep(maneuver = Maneuver.TURN_RIGHT, distanceMetres = 120, roadText = "Second Rd"),
                    remainingMetres = 1_500,
                    remainingSeconds = 120
                )
            )

            h.cb.onReadRemoteRssi(h.gatt, -60, BluetoothGatt.GATT_SUCCESS)
            h.scope.runCurrent()

            // Drain any subsequent acknowledged writes (e.g. TbtFrame.start() followed by the turn frame).
            repeat(3) {
                h.cb.onCharacteristicWrite(h.gatt, h.navCh, BluetoothGatt.GATT_SUCCESS)
                h.scope.runCurrent()
            }

            val navWrites = h.writtenFrames.filter { it.first == ClusterGATT.NAVIGATION }
            assertTrue(
                "Expected Second Rd to be written, got ${navWrites.map { String(it.second, Charsets.UTF_8) }}",
                navWrites.any { String(it.second, Charsets.UTF_8).contains("Second Rd") }
            )
            assertFalse(
                "Stale First Rd must not be written",
                navWrites.any { String(it.second, Charsets.UTF_8).contains("First Rd") }
            )
        } finally {
            h.close()
        }
    }

    @Test
    fun refusedClearRetriesAutomaticallyViaDeadline() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val h = BajajHarness(app, "pump-queue-retry-clear")
        try {
            h.connectToReadyWithRssiInFlight()
            h.cb.onReadRemoteRssi(h.gatt, -60, BluetoothGatt.GATT_SUCCESS)
            h.scope.runCurrent()
            h.writtenFrames.clear()

            val sessionId = SessionId()
            h.coordinator.beginSession(sessionId)
            h.coordinator.receive(
                NavigationSnapshot(
                    session = sessionId,
                    generation = h.coordinator.generation,
                    observedAt = h.clock.now,
                    state = NavigationState.Active,
                    step = GuidanceStep(maneuver = Maneuver.TURN_LEFT, distanceMetres = 200, roadText = "MG Rd"),
                    remainingMetres = 1_500,
                    remainingSeconds = 120
                )
            )
            // Drain initial start() and TURN_LEFT writes so endSession() issues a fresh clear on an idle bus.
            repeat(3) {
                h.cb.onCharacteristicWrite(h.gatt, h.navCh, BluetoothGatt.GATT_SUCCESS)
                h.scope.runCurrent()
            }
            h.writtenFrames.clear()

            var refuseNextClear = true
            h.acceptWrite = { _, payload, _ ->
                if (refuseNextClear && payload.contentEquals(TbtFrame.stop())) {
                    refuseNextClear = false
                    false
                } else {
                    true
                }
            }
            h.coordinator.endSession()
            assertTrue("Expected clear to be refused once", !refuseNextClear)
            assertFalse(
                "Refused clear must not have been written yet",
                h.writtenFrames.any { it.second.contentEquals(TbtFrame.stop()) }
            )
            // Advance past retry deadline without manually waking the pump.
            h.clock.advance(300.milliseconds)
            h.scope.advanceTimeBy(300L)
            h.scope.runCurrent()
            assertTrue(
                "Expected refused clear to retry automatically when deadline fires",
                h.writtenFrames.any { it.second.contentEquals(TbtFrame.stop()) }
            )
        } finally {
            h.close()
        }
    }

    @Test
    fun lostRssiCallbackTimesOutAndUnblocksSubsequentTurnWrite() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val h = BajajHarness(app, "pump-queue-lost-rssi")
        try {
            h.connectToReadyWithRssiInFlight()
            h.writtenFrames.clear()

            val sessionId = SessionId()
            h.coordinator.beginSession(sessionId)
            h.coordinator.receive(
                NavigationSnapshot(
                    session = sessionId,
                    generation = h.coordinator.generation,
                    observedAt = h.clock.now,
                    state = NavigationState.Active,
                    step = GuidanceStep(maneuver = Maneuver.TURN_LEFT, distanceMetres = 200, roadText = "MG Rd"),
                    remainingMetres = 1_500,
                    remainingSeconds = 120
                )
            )
            // Never deliver onReadRemoteRssi; advance past 3 s op timeout.
            h.clock.advance(3_100.milliseconds)
            h.scope.advanceTimeBy(3_100L)
            h.scope.runCurrent()

            val navWrites = h.writtenFrames.filter { it.first == ClusterGATT.NAVIGATION }
            assertTrue(
                "Expected lost ReadRemoteRssi to time out and unblock navigation write",
                navWrites.isNotEmpty()
            )
        } finally {
            h.close()
        }
    }

    @Test
    fun spuriousWrongUuidWriteCallbackDoesNotCompletePumpWrite() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val h = BajajHarness(app, "pump-queue-wrong-uuid")
        try {
            h.link.connect(h.mac)
            h.cb.onConnectionStateChange(h.gatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
            h.scope.runCurrent()
            h.cb.onMtuChanged(h.gatt, 185, BluetoothGatt.GATT_SUCCESS)
            h.scope.runCurrent()
            h.cb.onServicesDiscovered(h.gatt, BluetoothGatt.GATT_SUCCESS)
            h.scope.runCurrent()
            assertTrue(h.link.state.value.isReady)
            assertFalse("Initial clear must still be pending", h.coordinator.clearAcknowledged)

            // Spurious callback arrives for STATUS characteristic while NAVIGATION clear is in flight.
            h.cb.onCharacteristicWrite(h.gatt, h.statusCh, BluetoothGatt.GATT_SUCCESS)
            h.scope.runCurrent()
            assertFalse(
                "Wrong-UUID write callback must NOT complete pump's NAVIGATION clear",
                h.coordinator.clearAcknowledged
            )
            assertTrue(h.coordinator.delivery == DashboardDelivery.CLEAR_PENDING)
            // Matching UUID callback still completes the in-flight NAVIGATION clear (proving wrong-UUID didn't pop it).
            h.cb.onCharacteristicWrite(h.gatt, h.navCh, BluetoothGatt.GATT_SUCCESS)
            h.scope.runCurrent()
            assertTrue(h.coordinator.clearAcknowledged)
        } finally {
            h.close()
        }
    }

    @Test
    fun rawWriteWithoutResponseCallbackDoesNotTouchPumpOrRouter() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val h = BajajHarness(app, "pump-queue-raw-wwr")
        try {
            h.connectToReadyWithRssiInFlight()
            h.cb.onReadRemoteRssi(h.gatt, -60, BluetoothGatt.GATT_SUCCESS)
            h.scope.runCurrent()
            // Start a fresh session + clear so coordinator is waiting for CLEAR_PENDING?
            // Actually send raw WWR on NAV while coordinator clearAcknowledged is true; clear must NOT fire again.
            val events = mutableListOf<com.clusternav.core.link.ClusterWriteEvent>()
            h.link.onWriteEvent = { events.add(it) }
            val sessionId = SessionId()
            h.coordinator.beginSession(sessionId)
            h.coordinator.receive(
                NavigationSnapshot(
                    session = sessionId,
                    generation = h.coordinator.generation,
                    observedAt = h.clock.now,
                    state = NavigationState.Active,
                    step = GuidanceStep(maneuver = Maneuver.TURN_LEFT, distanceMetres = 200, roadText = "MG Rd"),
                    remainingMetres = 1_500,
                    remainingSeconds = 120
                )
            )
            // Complete start(), leave turn frame in flight? No, test while raw WWR is inFlight in gattQueue!
            h.cb.onCharacteristicWrite(h.gatt, h.navCh, BluetoothGatt.GATT_SUCCESS)
            h.scope.runCurrent()
            h.cb.onCharacteristicWrite(h.gatt, h.navCh, BluetoothGatt.GATT_SUCCESS)
            h.scope.runCurrent()
            // Now bus is idle; enqueue a raw WWR to NAVIGATION, then submit Clear (held by busy queue), then complete raw WWR.
            val err = h.link.rawWrite(byteArrayOf(0x01, 0x02), ClusterGATT.NAVIGATION, withResponse = false)
            assertTrue("Expected raw WWR write to succeed, got $err", err == null)
            events.clear()
            h.coordinator.endSession()
            assertFalse("Clear must not be acknowledged before it is even sent", h.coordinator.clearAcknowledged)
            h.cb.onCharacteristicWrite(h.gatt, h.navCh, BluetoothGatt.GATT_SUCCESS)
            h.scope.runCurrent()
            assertFalse(
                "RAW WWR completion callback must NOT falsely acknowledge pump's clear",
                h.coordinator.clearAcknowledged
            )
            assertFalse(
                "RAW WWR completion callback must NOT emit ClearAcknowledged",
                events.contains(com.clusternav.core.link.ClusterWriteEvent.ClearAcknowledged)
            )
        } finally {
            h.close()
        }
    }
}
