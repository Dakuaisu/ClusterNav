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

interface TripperServerHandle {
    val isOpen: Boolean
    fun open(): Boolean
    fun close()
}

// Opened only while connecting to a Royal Enfield Tripper Pod so the Pod can write
// its pairing reply back to the phone without advertising.
class TripperGattServer(
    private val context: Context,
    private val onWrite: (ByteArray) -> Unit,
    private val onServiceAddFailed: ((Int) -> Unit)? = null
) : TripperServerHandle {
    private val lock = Any()

    @Volatile
    private var server: BluetoothGattServer? = null

    override val isOpen: Boolean
        get() = synchronized(lock) { server != null }

    @SuppressLint("MissingPermission")
    override fun open(): Boolean {
        synchronized(lock) {
            if (server != null) return true
        }
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager ?: return false
        var createdRef: BluetoothGattServer? = null
        val gattServer = runCatching {
            manager.openGattServer(context, object : BluetoothGattServerCallback() {
                override fun onServiceAdded(status: Int, service: BluetoothGattService?) {
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        val toClose = synchronized(lock) {
                            val existing = createdRef ?: return
                            if (server === existing) {
                                server = null
                                existing
                            } else {
                                null
                            }
                        }
                        if (toClose != null) {
                            runCatching { toClose.clearServices() }
                            runCatching { toClose.close() }
                            onServiceAddFailed?.invoke(status)
                        }
                    }
                }

                override fun onCharacteristicWriteRequest(
                    device: BluetoothDevice,
                    requestId: Int,
                    characteristic: BluetoothGattCharacteristic,
                    preparedWrite: Boolean,
                    responseNeeded: Boolean,
                    offset: Int,
                    value: ByteArray?
                ) {
                    var status = BluetoothGatt.GATT_SUCCESS
                    try {
                        if (value != null && characteristic.uuid.toString().equals(ANSWER_CHARACTERISTIC, ignoreCase = true)) {
                            onWrite(value.copyOf())
                        }
                    } catch (_: Throwable) {
                        status = BluetoothGatt.GATT_FAILURE
                    } finally {
                        if (responseNeeded) {
                            val target = synchronized(lock) { server }
                            runCatching {
                                target?.sendResponse(device, requestId, status, offset, value)
                            }
                        }
                    }
                }
            })
        }.getOrNull() ?: return false
        createdRef = gattServer
        val service = BluetoothGattService(UUID.fromString(SERVICE_UUID), BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val characteristic = BluetoothGattCharacteristic(
            UUID.fromString(ANSWER_CHARACTERISTIC),
            BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        service.addCharacteristic(characteristic)
        // Assign before addService so Binder callbacks arriving immediately can respond.
        val raced = synchronized(lock) {
            if (server != null) {
                true
            } else {
                server = gattServer
                false
            }
        }
        if (raced) {
            runCatching { gattServer.close() }
            return true
        }
        val added = runCatching { gattServer.addService(service) }.getOrDefault(false)
        if (!added) {
            synchronized(lock) {
                if (server === gattServer) server = null
            }
            runCatching { gattServer.clearServices() }
            runCatching { gattServer.close() }
            return false
        }
        return true
    }

    @SuppressLint("MissingPermission")
    override fun close() {
        val existing = synchronized(lock) {
            server.also { server = null }
        }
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
