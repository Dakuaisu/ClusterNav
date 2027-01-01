package com.clusternav.android.ble

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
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

    @Test
    fun timedOutRawWithResponseWriteClosesReopensAndIgnoresLateCallback() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val h = BajajHarness(app, "pump-queue-raw-timeout")
        try {
            h.connectToReadyWithRssiInFlight()
            h.cb.onReadRemoteRssi(h.gatt, -60, BluetoothGatt.GATT_SUCCESS)
            h.scope.runCurrent()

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
            repeat(2) {
                h.cb.onCharacteristicWrite(h.gatt, h.navCh, BluetoothGatt.GATT_SUCCESS)
                h.scope.runCurrent()
            }
            val firstGatt = h.gatt
            val firstCb = h.cb
            val err = h.link.rawWrite(byteArrayOf(0x01, 0x02), ClusterGATT.NAVIGATION, withResponse = true)
            assertTrue("Expected raw write to dispatch, got $err", err == null)
            h.writtenFrames.clear()
            events.clear()
            h.coordinator.endSession()

            // Raw write times out after 3 s; link must close and schedule reconnect (not send Clear on stale GATT).
            h.clock.advance(3_100.milliseconds)
            h.scope.advanceTimeBy(3_100L)
            h.scope.runCurrent()

            assertTrue(
                "Timed-out RAW write must close and reconnect, got state=${h.link.state.value}",
                h.link.state.value is com.clusternav.core.domain.BikeLinkState.Reconnecting
            )
            assertTrue(
                "Must not dispatch queued Clear on timed-out GATT connection",
                h.writtenFrames.isEmpty()
            )
            // Late callback from old GATT must never confirm a clear.
            firstCb.onCharacteristicWrite(firstGatt, h.navCh, BluetoothGatt.GATT_SUCCESS)
            h.scope.runCurrent()
            assertFalse(h.coordinator.clearAcknowledged)
            assertFalse(events.contains(com.clusternav.core.link.ClusterWriteEvent.ClearAcknowledged))

            // Reconnect opens a fresh GATT and sends a fresh Clear.
            h.scope.advanceTimeBy(1_500L)
            h.scope.runCurrent()
            assertTrue("Expected fresh GATT after reconnect", h.gatt !== firstGatt)
            h.cb.onConnectionStateChange(h.gatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
            h.scope.runCurrent()
            h.cb.onMtuChanged(h.gatt, 185, BluetoothGatt.GATT_SUCCESS)
            h.scope.runCurrent()
            h.cb.onServicesDiscovered(h.gatt, BluetoothGatt.GATT_SUCCESS)
            h.scope.runCurrent()
            assertTrue(h.writtenFrames.any { it.second.contentEquals(TbtFrame.stop()) })
        } finally {
            h.close()
        }
    }

    @Test
    fun timedOutRawWithoutResponseWriteClosesAndReconnects() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val h = BajajHarness(app, "pump-queue-raw-wwr-timeout")
        try {
            h.connectToReadyWithRssiInFlight()
            h.cb.onReadRemoteRssi(h.gatt, -60, BluetoothGatt.GATT_SUCCESS)
            h.scope.runCurrent()

            val err = h.link.rawWrite(byteArrayOf(0x01, 0x02), ClusterGATT.NAVIGATION, withResponse = false)
            assertTrue("Expected raw WWR write to dispatch, got $err", err == null)

            h.clock.advance(3_100.milliseconds)
            h.scope.advanceTimeBy(3_100L)
            h.scope.runCurrent()

            assertTrue(
                "Timed-out RAW WWR write must close and reconnect, got state=${h.link.state.value}",
                h.link.state.value is com.clusternav.core.domain.BikeLinkState.Reconnecting
            )
        } finally {
            h.close()
        }
    }

    @Test
    fun timedOutSessionWriteClosesAndReconnects() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        shadowOf(adapter).setEnabled(true)
        val mac = "33:44:55:66:77:88"
        shadowOf(adapter.getRemoteDevice(mac)).setName("MDL010001")
        val svc = BluetoothGattService(
            UUID.fromString(com.clusternav.core.drivers.ClusterProfile.hero.service),
            BluetoothGattService.SERVICE_TYPE_PRIMARY
        )
        val writeCh = BluetoothGattCharacteristic(
            UUID.fromString(com.clusternav.core.drivers.ClusterProfile.hero.write),
            BluetoothGattCharacteristic.PROPERTY_WRITE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        val dataCh = BluetoothGattCharacteristic(
            UUID.fromString(com.clusternav.core.drivers.HeroSession.DATA),
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ
        ).apply {
            addDescriptor(BluetoothGattDescriptor(UUID.fromString("00002902-0000-1000-8000-00805F9B34FB"), BluetoothGattDescriptor.PERMISSION_WRITE))
        }
        val bikeCreditsCh = BluetoothGattCharacteristic(
            UUID.fromString(com.clusternav.core.drivers.HeroSession.BIKE_CREDITS),
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ
        ).apply {
            addDescriptor(BluetoothGattDescriptor(UUID.fromString("00002902-0000-1000-8000-00805F9B34FB"), BluetoothGattDescriptor.PERMISSION_WRITE))
        }
        val creditsCh = BluetoothGattCharacteristic(
            UUID.fromString(com.clusternav.core.drivers.HeroSession.CREDITS),
            BluetoothGattCharacteristic.PROPERTY_WRITE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        svc.addCharacteristic(writeCh)
        svc.addCharacteristic(dataCh)
        svc.addCharacteristic(bikeCreditsCh)
        svc.addCharacteristic(creditsCh)

        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val scope = TestScope(StandardTestDispatcher())
        var gatt: BluetoothGatt? = null
        var cb: BluetoothGattCallback? = null
        val prefs = app.getSharedPreferences("pump-queue-session-timeout", Context.MODE_PRIVATE).apply { edit().clear().commit() }
        val link = AndroidBleLink(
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
            characteristicWriter = { _, _, _, _ -> true },
            descriptorWriter = { _, _, _ -> true },
            servicesProvider = { listOf(svc) },
            mtuRequester = { _, _ -> true },
            serviceDiscoverer = { true },
            notificationSetter = { _, _, _ -> true }
        )
        try {
            link.connect(mac)
            val activeGatt = gatt!!
            val activeCb = cb!!
            activeCb.onConnectionStateChange(activeGatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
            scope.runCurrent()
            activeCb.onMtuChanged(activeGatt, 185, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            activeCb.onServicesDiscovered(activeGatt, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            // Complete the two Listen descriptor writes so Hero's SESSION Write(credits) is in flight.
            activeCb.onDescriptorWrite(activeGatt, bikeCreditsCh.descriptors.first(), BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            activeCb.onDescriptorWrite(activeGatt, dataCh.descriptors.first(), BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            // Do not complete creditsCh write; advance past 3 s write timeout.
            clock.advance(3_100.milliseconds)
            scope.advanceTimeBy(3_100L)
            scope.runCurrent()
            assertTrue(
                "Timed-out SESSION write must close and reconnect, got state=${link.state.value}",
                link.state.value is com.clusternav.core.domain.BikeLinkState.Reconnecting
            )
        } finally {
            link.close()
        }
    }

    @Test
    fun timedOutTripperWriteClosesAndReconnects() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        shadowOf(adapter).setEnabled(true)
        val mac = "44:55:66:77:88:99"
        shadowOf(adapter.getRemoteDevice(mac)).setName("RE_DISP")
        val svc = BluetoothGattService(
            UUID.fromString(com.clusternav.core.drivers.ClusterProfile.tripper.service),
            BluetoothGattService.SERVICE_TYPE_PRIMARY
        )
        val writeCh = BluetoothGattCharacteristic(
            UUID.fromString(com.clusternav.core.drivers.ClusterProfile.tripper.write),
            BluetoothGattCharacteristic.PROPERTY_WRITE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        svc.addCharacteristic(writeCh)
        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val scope = TestScope(StandardTestDispatcher())
        var gatt: BluetoothGatt? = null
        var cb: BluetoothGattCallback? = null
        val prefs = app.getSharedPreferences("pump-queue-tripper-timeout", Context.MODE_PRIVATE).apply { edit().clear().commit() }
        val link = AndroidBleLink(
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
            characteristicWriter = { _, _, _, _ -> true },
            servicesProvider = { listOf(svc) },
            mtuRequester = { _, _ -> true },
            serviceDiscoverer = { true },
            tripperServerFactory = { _, _, _ ->
                object : TripperServerHandle {
                    override var isOpen: Boolean = false
                    override fun open(): Boolean { isOpen = true; return true }
                    override fun close() { isOpen = false }
                }
            }
        )
        try {
            link.connect(mac)
            val activeGatt = gatt!!
            val activeCb = cb!!
            activeCb.onConnectionStateChange(activeGatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
            scope.runCurrent()
            activeCb.onMtuChanged(activeGatt, 185, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            activeCb.onServicesDiscovered(activeGatt, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            // Tripper handshake writes to navChar (WriteSource.TRIPPER); never answer it.
            clock.advance(3_100.milliseconds)
            scope.advanceTimeBy(3_100L)
            scope.runCurrent()
            assertTrue(
                "Timed-out TRIPPER write must close and reconnect, got state=${link.state.value}",
                link.state.value is com.clusternav.core.domain.BikeLinkState.Reconnecting
            )
        } finally {
            link.close()
        }
    }

    @Test
    fun wwrOnlyPumpTimeoutAndClearFailureRetryAndUnhealthyWorkThroughAndroidBleLink() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        shadowOf(adapter).setEnabled(true)
        val mac = "55:66:77:88:99:AA"
        shadowOf(adapter.getRemoteDevice(mac)).setName("SBM210000001")
        val svc = BluetoothGattService(
            UUID.fromString("0000FFF0-0000-1000-8000-00805F9B34FB"),
            BluetoothGattService.SERVICE_TYPE_PRIMARY
        )
        val writeCh = BluetoothGattCharacteristic(
            UUID.fromString("0000FFF1-0000-1000-8000-00805F9B34FB"),
            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        val notifyCh = BluetoothGattCharacteristic(
            UUID.fromString("0000FFF2-0000-1000-8000-00805F9B34FB"),
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ
        ).apply {
            addDescriptor(BluetoothGattDescriptor(UUID.fromString("00002902-0000-1000-8000-00805F9B34FB"), BluetoothGattDescriptor.PERMISSION_WRITE))
        }
        svc.addCharacteristic(writeCh)
        svc.addCharacteristic(notifyCh)

        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val scope = TestScope(StandardTestDispatcher())
        var gatt: BluetoothGatt? = null
        var cb: BluetoothGattCallback? = null
        val writes = mutableListOf<ByteArray>()
        val events = mutableListOf<com.clusternav.core.link.ClusterWriteEvent>()
        val prefs = app.getSharedPreferences("pump-queue-wwr-clear", Context.MODE_PRIVATE).apply { edit().clear().commit() }
        val link = AndroidBleLink(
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
            characteristicWriter = { _, _, payload, _ ->
                writes.add(payload.copyOf())
                true
            },
            descriptorWriter = { _, _, _ -> true },
            servicesProvider = { listOf(svc) },
            mtuRequester = { _, _ -> true },
            serviceDiscoverer = { true },
            notificationSetter = { _, _, _ -> true }
        )
        link.onWriteEvent = { events.add(it) }
        try {
            link.connect(mac)
            val activeGatt = gatt!!
            val activeCb = cb!!
            activeCb.onConnectionStateChange(activeGatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
            scope.runCurrent()
            activeCb.onMtuChanged(activeGatt, 185, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            activeCb.onServicesDiscovered(activeGatt, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            activeCb.onDescriptorWrite(activeGatt, notifyCh.descriptors.first(), BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            assertTrue(link.state.value.isReady)

            // Greeting + 10-packet WWR clear: ClearHandedOff must NOT fire before Android confirms all clear packets.
            assertFalse(
                "WWR clear must NOT emit ClearHandedOff before onCharacteristicWrite confirms it",
                events.contains(com.clusternav.core.link.ClusterWriteEvent.ClearHandedOff)
            )
            // First packet (greeting) succeeds.
            activeCb.onCharacteristicWrite(activeGatt, writeCh, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            // Fail clear packet 1 twice, then succeed on all 10 clear packets.
            activeCb.onCharacteristicWrite(activeGatt, writeCh, BluetoothGatt.GATT_FAILURE)
            scope.runCurrent()
            assertFalse(events.contains(com.clusternav.core.link.ClusterWriteEvent.ClearHandedOff))
            activeCb.onCharacteristicWrite(activeGatt, writeCh, BluetoothGatt.GATT_FAILURE)
            scope.runCurrent()
            assertFalse(events.contains(com.clusternav.core.link.ClusterWriteEvent.ClearHandedOff))
            assertFalse(events.any { it is com.clusternav.core.link.ClusterWriteEvent.Unhealthy })
            repeat(10) {
                assertFalse(
                    "ClearHandedOff must wait for final clear packet #$it",
                    events.contains(com.clusternav.core.link.ClusterWriteEvent.ClearHandedOff)
                )
                activeCb.onCharacteristicWrite(activeGatt, writeCh, BluetoothGatt.GATT_SUCCESS)
                scope.runCurrent()
            }
            assertTrue(
                "ClearHandedOff must emit once final WWR clear packet succeeds",
                events.contains(com.clusternav.core.link.ClusterWriteEvent.ClearHandedOff)
            )

            // Ack the initial Suzuki keepalive queued after connect clear.
            activeCb.onCharacteristicWrite(activeGatt, writeCh, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()

            // Now 3 consecutive WWR clear failures must emit Unhealthy(3) and reconnect.
            events.clear()
            assertTrue("Expected fresh clear request", coordinator.requestFreshClear() != null)
            repeat(3) {
                activeCb.onCharacteristicWrite(activeGatt, writeCh, BluetoothGatt.GATT_FAILURE)
                scope.runCurrent()
            }
            assertTrue(
                "Expected Unhealthy(3) after 3 WWR clear failures, got $events",
                events.contains(com.clusternav.core.link.ClusterWriteEvent.Unhealthy(3))
            )
            assertTrue(
                "Expected reconnect after Unhealthy(3), got state=${link.state.value}",
                link.state.value is com.clusternav.core.domain.BikeLinkState.Reconnecting
            )
        } finally {
            link.close()
        }
    }

    @Test
    fun wwrClearForLinkReleaseWaitsForFinalCallbackAndRetriesOnFailure() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        shadowOf(adapter).setEnabled(true)
        val mac = "77:88:99:AA:BB:CC"
        shadowOf(adapter.getRemoteDevice(mac)).setName("SBM210000003")
        val svc = BluetoothGattService(
            UUID.fromString("0000FFF0-0000-1000-8000-00805F9B34FB"),
            BluetoothGattService.SERVICE_TYPE_PRIMARY
        )
        val writeCh = BluetoothGattCharacteristic(
            UUID.fromString("0000FFF1-0000-1000-8000-00805F9B34FB"),
            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        val notifyCh = BluetoothGattCharacteristic(
            UUID.fromString("0000FFF2-0000-1000-8000-00805F9B34FB"),
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ
        ).apply {
            addDescriptor(BluetoothGattDescriptor(UUID.fromString("00002902-0000-1000-8000-00805F9B34FB"), BluetoothGattDescriptor.PERMISSION_WRITE))
        }
        svc.addCharacteristic(writeCh)
        svc.addCharacteristic(notifyCh)

        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val scope = TestScope(StandardTestDispatcher())
        var gatt: BluetoothGatt? = null
        var cb: BluetoothGattCallback? = null
        val prefs = app.getSharedPreferences("pump-queue-wwr-release", Context.MODE_PRIVATE).apply { edit().clear().commit() }
        val link = AndroidBleLink(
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
            characteristicWriter = { _, _, _, _ -> true },
            descriptorWriter = { _, _, _ -> true },
            servicesProvider = { listOf(svc) },
            mtuRequester = { _, _ -> true },
            serviceDiscoverer = { true },
            notificationSetter = { _, _, _ -> true }
        )
        try {
            link.connect(mac)
            val activeGatt = gatt!!
            val activeCb = cb!!
            activeCb.onConnectionStateChange(activeGatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
            scope.runCurrent()
            activeCb.onMtuChanged(activeGatt, 185, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            activeCb.onServicesDiscovered(activeGatt, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            activeCb.onDescriptorWrite(activeGatt, notifyCh.descriptors.first(), BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            // Drain initial greeting + 10 clears + keepalive.
            repeat(12) {
                activeCb.onCharacteristicWrite(activeGatt, writeCh, BluetoothGatt.GATT_SUCCESS)
                scope.runCurrent()
            }
            var released = false
            coordinator.clearForLinkRelease { released = true }
            assertFalse("clearForLinkRelease must not complete before Android confirms WWR clear", released)
            // Fail first clear packet once so retry restarts the 10-packet clear.
            activeCb.onCharacteristicWrite(activeGatt, writeCh, BluetoothGatt.GATT_FAILURE)
            scope.runCurrent()
            assertFalse(released)
            repeat(10) {
                assertFalse("clearForLinkRelease must wait for packet #$it", released)
                activeCb.onCharacteristicWrite(activeGatt, writeCh, BluetoothGatt.GATT_SUCCESS)
                scope.runCurrent()
            }
            assertTrue("clearForLinkRelease must complete once final WWR clear packet succeeds", released)
        } finally {
            link.close()
        }
    }

    @Test
    fun wwrPumpWriteTimeoutClosesAndReconnects() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        shadowOf(adapter).setEnabled(true)
        val mac = "66:77:88:99:AA:BB"
        shadowOf(adapter.getRemoteDevice(mac)).setName("SBM210000002")
        val svc = BluetoothGattService(
            UUID.fromString("0000FFF0-0000-1000-8000-00805F9B34FB"),
            BluetoothGattService.SERVICE_TYPE_PRIMARY
        )
        val writeCh = BluetoothGattCharacteristic(
            UUID.fromString("0000FFF1-0000-1000-8000-00805F9B34FB"),
            BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        val notifyCh = BluetoothGattCharacteristic(
            UUID.fromString("0000FFF2-0000-1000-8000-00805F9B34FB"),
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ
        ).apply {
            addDescriptor(BluetoothGattDescriptor(UUID.fromString("00002902-0000-1000-8000-00805F9B34FB"), BluetoothGattDescriptor.PERMISSION_WRITE))
        }
        svc.addCharacteristic(writeCh)
        svc.addCharacteristic(notifyCh)

        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val scope = TestScope(StandardTestDispatcher())
        var gatt: BluetoothGatt? = null
        var cb: BluetoothGattCallback? = null
        val prefs = app.getSharedPreferences("pump-queue-wwr-timeout", Context.MODE_PRIVATE).apply { edit().clear().commit() }
        val link = AndroidBleLink(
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
            characteristicWriter = { _, _, _, _ -> true },
            descriptorWriter = { _, _, _ -> true },
            servicesProvider = { listOf(svc) },
            mtuRequester = { _, _ -> true },
            serviceDiscoverer = { true },
            notificationSetter = { _, _, _ -> true }
        )
        try {
            link.connect(mac)
            val activeGatt = gatt!!
            val activeCb = cb!!
            activeCb.onConnectionStateChange(activeGatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
            scope.runCurrent()
            activeCb.onMtuChanged(activeGatt, 185, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            activeCb.onServicesDiscovered(activeGatt, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            activeCb.onDescriptorWrite(activeGatt, notifyCh.descriptors.first(), BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            assertTrue(link.state.value.isReady)

            // Drain greeting + 10 clears + keepalive so strictly one WWR clear packet is in flight.
            repeat(12) {
                activeCb.onCharacteristicWrite(activeGatt, writeCh, BluetoothGatt.GATT_SUCCESS)
                scope.runCurrent()
            }
            assertTrue("Expected fresh clear request", coordinator.requestFreshClear() != null)
            clock.advance(3_100.milliseconds)
            scope.advanceTimeBy(3_100L)
            scope.runCurrent()
            assertTrue(
                "Timed-out WWR PUMP write must close and reconnect, got state=${link.state.value}",
                link.state.value is com.clusternav.core.domain.BikeLinkState.Reconnecting
            )
        } finally {
            link.close()
        }
    }
}
