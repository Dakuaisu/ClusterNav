package com.clusternav.android.ble

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
class DashboardInspectorTests {

    @Test
    fun staleCallbacksForPreviousDeviceCannotCloseOrFailCurrentRead() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        shadowOf(adapter).setEnabled(true)

        val scope = TestScope(StandardTestDispatcher())
        val gatts = mutableListOf<BluetoothGatt>()
        val callbacks = mutableListOf<BluetoothGattCallback>()

        val inspector = DashboardInspector(
            context = app,
            scope = scope,
            gattConnector = { device, cb ->
                callbacks.add(cb)
                @Suppress("DEPRECATION")
                device.connectGatt(app, false, cb, BluetoothDevice.TRANSPORT_LE).also { gatts.add(it) }
            }
        )
        try {
            val devA = DashboardInspector.Device("11:22:33:44:55:AA", "Bike A", emptyList(), -60)
            val devB = DashboardInspector.Device("11:22:33:44:55:BB", "Bike B", emptyList(), -55)

            inspector.read(devA)
            assertEquals(DashboardInspector.Step.Reading, inspector.step.value)
            val gattA = gatts[0]
            val cbA = callbacks[0]

            // Switch immediately to reading Bike B.
            inspector.read(devB)
            assertEquals(DashboardInspector.Step.Reading, inspector.step.value)
            val gattB = gatts[1]
            val cbB = callbacks[1]

            // Late callbacks from Bike A must NOT close or fail Bike B!
            cbA.onConnectionStateChange(gattA, BluetoothGatt.GATT_FAILURE, BluetoothProfile.STATE_DISCONNECTED)
            cbA.onMtuChanged(gattA, 185, BluetoothGatt.GATT_SUCCESS)
            cbA.onServicesDiscovered(gattA, BluetoothGatt.GATT_FAILURE)
            scope.runCurrent()
            assertEquals(
                "Late callback from Device A must not fail or cancel Device B read",
                DashboardInspector.Step.Reading,
                inspector.step.value
            )

            // Valid discovery on Bike B still completes cleanly.
            cbB.onServicesDiscovered(gattB, BluetoothGatt.GATT_SUCCESS)
            scope.runCurrent()
            assertTrue("Expected Done for Device B, got ${inspector.step.value}", inspector.step.value is DashboardInspector.Step.Done)
        } finally {
            inspector.stop()
        }
    }
}
