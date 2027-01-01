package com.clusternav.android.ble

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.clusternav.core.domain.BikeLinkState
import com.clusternav.core.domain.BluetoothUnavailableReason
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.session.SessionCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class AndroidBleReconnectTests {

    @Test
    fun connectRememberedSkipsDuplicateConnectResetsRetriesOnlyAfterValidationAndFollowsBtPower() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN
        )
        val btManager = app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter = btManager.adapter
        shadowOf(adapter).setEnabled(true)

        val prefs = app.getSharedPreferences("ble-reconnect-test", Context.MODE_PRIVATE)
        val bikeMac = "AA:BB:CC:DD:EE:FF"
        prefs.edit().putString("bike_id", bikeMac).putString("bike_name", "Pulsar N250").apply()

        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val scope = TestScope(StandardTestDispatcher())
        var connectCalls = 0
        var lastCallback: BluetoothGattCallback? = null
        var lastGatt: BluetoothGatt? = null

        val link = AndroidBleLink(
            context = app,
            scope = scope,
            clock = clock,
            coordinator = coordinator,
            prefs = prefs,
            hondaKeyStore = HondaKeyStore(app),
            gattConnector = { device, callback ->
                connectCalls++
                lastCallback = callback
                device.connectGatt(app, false, callback, BluetoothDevice.TRANSPORT_LE).also { lastGatt = it }
            }
        )
        try {
            // Auto-connect remembered bike.
            link.connectRemembered(automatically = true)
            assertEquals(1, connectCalls)
            assertEquals(BikeLinkState.Connecting, link.state.value)

            // Duplicate connect / connectRemembered while already connecting must NOT open a second GATT.
            link.connect(bikeMac)
            link.connectRemembered(automatically = true)
            assertEquals(1, connectCalls)

            // Simulate failed connect -> Reconnecting(1).
            val firstGatt = lastGatt!!
            lastCallback!!.onConnectionStateChange(firstGatt, 133, BluetoothProfile.STATE_DISCONNECTED)
            scope.runCurrent()
            assertEquals(BikeLinkState.Reconnecting(1), link.state.value)

            // Wait for retry timer -> second connectGatt keeps Reconnecting(1).
            scope.advanceTimeBy(15_000L)
            scope.runCurrent()
            assertEquals(2, connectCalls)
            assertEquals(BikeLinkState.Reconnecting(1), link.state.value)

            // STATE_CONNECTED WITHOUT validation followed by drop must advance to Reconnecting(2), NOT reset to 1!
            val secondGatt = checkNotNull(lastGatt)
            val secondCb = checkNotNull(lastCallback)
            secondCb.onConnectionStateChange(secondGatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
            scope.runCurrent()
            secondCb.onConnectionStateChange(secondGatt, 133, BluetoothProfile.STATE_DISCONNECTED)
            scope.runCurrent()
            assertEquals(BikeLinkState.Reconnecting(2), link.state.value)

            // Bluetooth turned OFF -> Unavailable(POWERED_OFF).
            shadowOf(adapter).setEnabled(false)
            app.sendBroadcast(
                Intent(BluetoothAdapter.ACTION_STATE_CHANGED)
                    .putExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.STATE_OFF)
            )
            shadowOf(Looper.getMainLooper()).idle()
            scope.runCurrent()
            assertEquals(BikeLinkState.Unavailable(BluetoothUnavailableReason.POWERED_OFF), link.state.value)

            // Bluetooth turned ON -> automatically reconnects remembered bike.
            shadowOf(adapter).setEnabled(true)
            app.sendBroadcast(
                Intent(BluetoothAdapter.ACTION_STATE_CHANGED)
                    .putExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.STATE_ON)
            )
            shadowOf(Looper.getMainLooper()).idle()
            scope.runCurrent()
            assertEquals(3, connectCalls)
            assertTrue(link.state.value is BikeLinkState.Reconnecting || link.state.value == BikeLinkState.Connecting)
        } finally {
            link.close()
        }
    }

    @Test
    fun disconnectClearsTargetSoStopScanReturnsToIdleAndBondBroadcastIsIgnored() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_SCAN
        )
        val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        shadowOf(adapter).setEnabled(true)
        val prefs = app.getSharedPreferences("ble-disconnect-target-test", Context.MODE_PRIVATE).apply { edit().clear().commit() }
        val bikeMac = "DE:AD:BE:EF:00:01"
        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val scope = TestScope(StandardTestDispatcher())
        var discoverCalls = 0
        val link = AndroidBleLink(
            context = app,
            scope = scope,
            clock = clock,
            coordinator = coordinator,
            prefs = prefs,
            hondaKeyStore = HondaKeyStore(app),
            gattConnector = { device, callback ->
                device.connectGatt(app, false, callback, BluetoothDevice.TRANSPORT_LE)
            },
            serviceDiscoverer = {
                discoverCalls += 1
                true
            }
        )
        try {
            link.connect(bikeMac)
            assertEquals(BikeLinkState.Connecting, link.state.value)
            link.disconnect()
            assertEquals(BikeLinkState.Idle, link.state.value)

            // Scan then stopScan must return to Idle (NOT Connecting!) so subsequent scans work.
            link.startScan()
            assertEquals(BikeLinkState.Scanning, link.state.value)
            link.stopScan()
            assertEquals("stopScan after disconnect must return to Idle, not Connecting", BikeLinkState.Idle, link.state.value)
            link.startScan()
            assertEquals("Must be able to scan again after stopScan", BikeLinkState.Scanning, link.state.value)
            link.stopScan()
            assertEquals(BikeLinkState.Idle, link.state.value)

            // Late bond-state broadcast for disconnected bike must be ignored.
            app.sendBroadcast(
                Intent(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
                    .putExtra(BluetoothDevice.EXTRA_DEVICE, adapter.getRemoteDevice(bikeMac))
                    .putExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_BONDED)
            )
            shadowOf(Looper.getMainLooper()).idle()
            scope.runCurrent()
            assertEquals(0, discoverCalls)
        } finally {
            link.close()
        }
    }

    @Test
    fun connectDuringDisconnectGraceWindowReachesReadyWithoutWedging() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        shadowOf(adapter).setEnabled(true)
        val prefs = app.getSharedPreferences("ble-grace-window-test", Context.MODE_PRIVATE).apply { edit().clear().commit() }
        val bikeA = "AA:00:00:00:00:01"
        val bikeB = "AA:00:00:00:00:02"
        val svc = android.bluetooth.BluetoothGattService(
            java.util.UUID.fromString(com.clusternav.core.domain.ClusterGATT.SERVICE),
            android.bluetooth.BluetoothGattService.SERVICE_TYPE_PRIMARY
        ).apply {
            addCharacteristic(
                android.bluetooth.BluetoothGattCharacteristic(
                    java.util.UUID.fromString(com.clusternav.core.domain.ClusterGATT.NAVIGATION),
                    android.bluetooth.BluetoothGattCharacteristic.PROPERTY_WRITE,
                    android.bluetooth.BluetoothGattCharacteristic.PERMISSION_WRITE
                )
            )
        }
        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val scope = TestScope(StandardTestDispatcher())
        val gatts = mutableListOf<BluetoothGatt>()
        val callbacks = mutableListOf<BluetoothGattCallback>()
        val link = AndroidBleLink(
            context = app,
            scope = scope,
            clock = clock,
            coordinator = coordinator,
            prefs = prefs,
            hondaKeyStore = HondaKeyStore(app),
            gattConnector = { device, callback ->
                callbacks.add(callback)
                device.connectGatt(app, false, callback, BluetoothDevice.TRANSPORT_LE).also { gatts.add(it) }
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
            link.connect(bikeA)
            callbacks.last().onConnectionStateChange(gatts.last(), BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
            scope.runCurrent()
            callbacks.last().onMtuChanged(gatts.last(), 185, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            callbacks.last().onServicesDiscovered(gatts.last(), BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            assertTrue("Expected Bike A Ready, got ${link.state.value}", link.state.value.isReady)

            // Disconnect enters clearForLinkRelease grace window; immediately connect Bike B.
            link.disconnect()
            link.connect(bikeB)
            assertEquals(BikeLinkState.Connecting, link.state.value)
            callbacks.last().onConnectionStateChange(gatts.last(), BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
            scope.runCurrent()
            callbacks.last().onMtuChanged(gatts.last(), 185, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            callbacks.last().onServicesDiscovered(gatts.last(), BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            assertTrue("Expected Bike B Ready, got ${link.state.value}", link.state.value.isReady)
            assertEquals(bikeB, link.connectedBike.value?.id)
        } finally {
            link.close()
        }
    }

    @Test
    fun tripperRequestPairingCodeAgainResetsValidationAndAllowsReenteringNeedsCode() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        shadowOf(adapter).setEnabled(true)
        val mac = "44:55:66:77:88:AA"
        shadowOf(adapter.getRemoteDevice(mac)).setName("RE_DISP")
        val prefs = app.getSharedPreferences("ble-tripper-repair-test", Context.MODE_PRIVATE).apply {
            edit().clear().putBoolean("tripper_paired_$mac", true).commit()
        }
        val svc = android.bluetooth.BluetoothGattService(
            java.util.UUID.fromString(com.clusternav.core.drivers.ClusterProfile.tripper.service),
            android.bluetooth.BluetoothGattService.SERVICE_TYPE_PRIMARY
        ).apply {
            addCharacteristic(
                android.bluetooth.BluetoothGattCharacteristic(
                    java.util.UUID.fromString(com.clusternav.core.drivers.ClusterProfile.tripper.write),
                    android.bluetooth.BluetoothGattCharacteristic.PROPERTY_WRITE,
                    android.bluetooth.BluetoothGattCharacteristic.PERMISSION_WRITE
                )
            )
        }
        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val scope = TestScope(StandardTestDispatcher())
        var gatt: BluetoothGatt? = null
        var cb: BluetoothGattCallback? = null
        val link = AndroidBleLink(
            context = app,
            scope = scope,
            clock = clock,
            coordinator = coordinator,
            prefs = prefs,
            hondaKeyStore = HondaKeyStore(app),
            gattConnector = { device, callback ->
                cb = callback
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
            assertTrue("Expected paired Tripper Ready, got ${link.state.value}", link.state.value.isReady)

            link.requestPairingCodeAgain()
            assertEquals(BikeLinkState.NeedsCode(wasWrong = false), link.state.value)
            val lifecycleField = AndroidBleLink::class.java.getDeclaredField("lifecycle").apply { isAccessible = true }
            val lifecycle = lifecycleField.get(link) as com.clusternav.core.link.BikeLinkLifecycle
            assertEquals("resetValidation must clear validatedEpoch so re-pairing can mark Ready", null, lifecycle.validatedEpoch)
        } finally {
            link.close()
        }
    }
}
