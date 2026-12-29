package com.clusternav.android.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.content.Context
import java.util.UUID

// Opened only while connecting to a Royal Enfield Tripper Pod so the Pod can write
// its pairing reply back to the phone without advertising.
class TripperGattServer(
    private val context: Context,
    private val onWrite: (ByteArray) -> Unit
) {
    private var server: BluetoothGattServer? = null

    @SuppressLint("MissingPermission")
    fun open() {
        if (server != null) return
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return
        val gattServer = manager.openGattServer(context, object : BluetoothGattServerCallback() {
            override fun onCharacteristicWriteRequest(
                device: BluetoothDevice,
                requestId: Int,
                characteristic: BluetoothGattCharacteristic,
                preparedWrite: Boolean,
                responseNeeded: Boolean,
                offset: Int,
                value: ByteArray?
            ) {
                if (value != null && characteristic.uuid.toString().equals(ANSWER_CHARACTERISTIC, ignoreCase = true)) {
                    onWrite(value.copyOf())
                }
                if (responseNeeded) {
                    runCatching {
                        server?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
                    }
                }
            }
        }) ?: return
        val service = BluetoothGattService(UUID.fromString(SERVICE_UUID), BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val characteristic = BluetoothGattCharacteristic(
            UUID.fromString(ANSWER_CHARACTERISTIC),
            BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        service.addCharacteristic(characteristic)
        gattServer.addService(service)
        server = gattServer
    }

    @SuppressLint("MissingPermission")
    fun close() {
        val existing = server
        server = null
        if (existing != null) {
            runCatching { existing.clearServices() }
            runCatching { existing.close() }
        }
    }

    companion object {
        const val SERVICE_UUID = "01FF0100-BA5E-F4EE-5CA1-EB1E5E4B1CE0"
        const val ANSWER_CHARACTERISTIC = "01FF0101-BA5E-F4EE-5CA1-EB1E5E4B1CE0"
    }
}
