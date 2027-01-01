package com.clusternav.android.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import com.clusternav.core.setup.DashboardReport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.seconds

// Strictly read-only scanner for unknown dashboards: never writes or subscribes.
class DashboardInspector(
    private val context: Context,
    private val scope: CoroutineScope,
    private val gattConnector: (BluetoothDevice, BluetoothGattCallback) -> BluetoothGatt? = { device, callback ->
        @Suppress("MissingPermission")
        device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
    }
) {
    data class Device(
        val id: String,
        val name: String,
        val services: List<String>,
        val rssi: Int
    )

    sealed class Step {
        data object Idle : Step()
        data object Scanning : Step()
        data object Reading : Step()
        data class Done(val reportJson: String) : Step()
        data class Failed(val reason: String) : Step()
    }

    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter?
        get() = bluetoothManager?.adapter

    private val _devices = MutableStateFlow<List<Device>>(emptyList())
    val devices: StateFlow<List<Device>> = _devices.asStateFlow()

    private val _step = MutableStateFlow<Step>(Step.Idle)
    val step: StateFlow<Step> = _step.asStateFlow()

    private val advertisedMap = LinkedHashMap<String, Device>()
    private var gatt: BluetoothGatt? = null
    private var readEpoch = 0
    private val scanEpoch = AtomicLong(0L)
    private var timeoutJob: Job? = null
    private var mtu = 23

    @SuppressLint("MissingPermission")
    fun scan() {
        stop()
        advertisedMap.clear()
        _devices.value = emptyList()
        val btAdapter = adapter
        if (btAdapter == null || !btAdapter.isEnabled) {
            _step.value = Step.Failed("Turn Bluetooth on and allow it for ClusterNav first.")
            return
        }
        val scanner = btAdapter.bluetoothLeScanner ?: run {
            _step.value = Step.Failed("Bluetooth LE scanner unavailable.")
            return
        }
        _step.value = Step.Scanning
        val activeScanEpoch = scanEpoch.incrementAndGet()
        runCatching {
            scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scanCallback)
        }.onFailure {
            _step.value = Step.Failed("Bluetooth scan permission is needed.")
            return
        }
        timeoutJob = scope.launch {
            delay(30.seconds)
            if (scanEpoch.get() != activeScanEpoch) return@launch
            stopScanOnly()
            if (_devices.value.isEmpty() && _step.value == Step.Scanning) {
                _step.value = Step.Failed("Nothing was found. Turn the ignition on and stay close to the bike.")
            } else if (_step.value == Step.Scanning) {
                _step.value = Step.Idle
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun read(device: Device) {
        stop()
        val btDevice = runCatching { adapter?.getRemoteDevice(device.id) }.getOrNull() ?: run {
            _step.value = Step.Failed("It's out of reach now. Look for it again.")
            return
        }
        mtu = 23
        val epoch = ++readEpoch
        _step.value = Step.Reading
        timeoutJob = scope.launch {
            delay(20.seconds)
            if (epoch == readEpoch && _step.value == Step.Reading) {
                closeGatt()
                _step.value = Step.Failed("It didn't answer. Keep the ignition on and close the bike maker's app, then try again.")
            }
        }
        val connected = runCatching {
            gattConnector(btDevice, object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                scope.launch {
                    val active = this@DashboardInspector.gatt
                    if (epoch != readEpoch || _step.value != Step.Reading || (active != null && g !== active)) {
                        runCatching { g.close() }
                        return@launch
                    }
                    if (active == null) this@DashboardInspector.gatt = g
                    if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                        val mtuOk = runCatching { g.requestMtu(185) }.getOrDefault(false)
                        if (!mtuOk) {
                            val discoverOk = runCatching { g.discoverServices() }.getOrDefault(false)
                            if (!discoverOk) {
                                timeoutJob?.cancel()
                                timeoutJob = null
                                closeGatt()
                                _step.value = Step.Failed("Couldn't read its Bluetooth services.")
                            }
                        }
                    } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                        if (_step.value == Step.Reading) {
                            timeoutJob?.cancel()
                            timeoutJob = null
                            closeGatt()
                            _step.value = Step.Failed("It ended the connection before everything was read.")
                        }
                    }
                }
            }

            override fun onMtuChanged(g: BluetoothGatt, newMtu: Int, status: Int) {
                scope.launch {
                    val active = this@DashboardInspector.gatt
                    if (epoch != readEpoch || _step.value != Step.Reading || (active != null && g !== active)) {
                        runCatching { g.close() }
                        return@launch
                    }
                    if (active == null) this@DashboardInspector.gatt = g
                    if (status == BluetoothGatt.GATT_SUCCESS) mtu = newMtu
                    val discoverOk = runCatching { g.discoverServices() }.getOrDefault(false)
                    if (!discoverOk) {
                        timeoutJob?.cancel()
                        timeoutJob = null
                        closeGatt()
                        _step.value = Step.Failed("Couldn't read its Bluetooth services.")
                    }
                }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                scope.launch {
                    val active = this@DashboardInspector.gatt
                    if (epoch != readEpoch || _step.value != Step.Reading || (active != null && g !== active)) {
                        runCatching { g.close() }
                        return@launch
                    }
                    if (active == null) this@DashboardInspector.gatt = g
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        timeoutJob?.cancel()
                        timeoutJob = null
                        closeGatt()
                        _step.value = Step.Failed("Couldn't read its Bluetooth services.")
                        return@launch
                    }
                    val services = g.services.orEmpty().map { svc ->
                        DashboardReport.Service(
                            id = svc.uuid.toString().uppercase(),
                            characteristics = svc.characteristics.orEmpty().map { ch ->
                                DashboardReport.Characteristic(
                                    id = ch.uuid.toString().uppercase(),
                                    properties = propertyNames(ch.properties)
                                )
                            }
                        )
                    }
                    val maxLen = (mtu - 3).coerceAtLeast(20)
                    val report = DashboardReport.create(
                        rawName = device.name,
                        advertised = device.services,
                        services = services,
                        longestWrite = maxLen,
                        longestUnansweredWrite = maxLen
                    )
                    timeoutJob?.cancel()
                    timeoutJob = null
                    closeGatt()
                    _step.value = Step.Done(report.toPrettyJson())
                }
            }
        })
        }.getOrElse {
            if (epoch == readEpoch) {
                timeoutJob?.cancel()
                timeoutJob = null
                closeGatt()
                _step.value = Step.Failed("Bluetooth permission is needed to read this dashboard.")
            }
            return
        }
        if (connected == null) {
            if (epoch == readEpoch) {
                timeoutJob?.cancel()
                timeoutJob = null
                closeGatt()
                _step.value = Step.Failed("Couldn't connect to this dashboard.")
            }
            return
        }
        if (epoch == readEpoch && _step.value == Step.Reading) {
            gatt = connected
        } else {
            runCatching { connected.close() }
        }
    }

    fun stop() {
        readEpoch += 1
        scanEpoch.incrementAndGet()
        timeoutJob?.cancel()
        timeoutJob = null
        stopScanOnly()
        closeGatt()
        if (_step.value == Step.Scanning || _step.value == Step.Reading) {
            _step.value = Step.Idle
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopScanOnly() {
        runCatching { adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
    }

    @SuppressLint("MissingPermission")
    private fun closeGatt() {
        val existing = gatt
        gatt = null
        if (existing != null) {
            runCatching { existing.disconnect() }
            runCatching { existing.close() }
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanFailed(errorCode: Int) {
            val capturedEpoch = scanEpoch.get()
            scope.launch {
                if (capturedEpoch != scanEpoch.get() || _step.value != Step.Scanning) return@launch
                timeoutJob?.cancel()
                timeoutJob = null
                stopScanOnly()
                _step.value = Step.Failed("Couldn't start scanning for dashboards (error $errorCode).")
            }
        }

        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val capturedEpoch = scanEpoch.get()
            val device = result.device ?: return
            val name = result.scanRecord?.deviceName ?: runCatching { device.name }.getOrNull() ?: return
            val services = result.scanRecord?.serviceUuids?.map(ParcelUuid::toString)?.map { it.uppercase() }.orEmpty()
            scope.launch {
                if (capturedEpoch != scanEpoch.get() || _step.value != Step.Scanning) return@launch
                val existing = advertisedMap[device.address]
                val merged = (existing?.services.orEmpty() + services).distinct()
                advertisedMap[device.address] = Device(device.address, name, merged, result.rssi)
                _devices.value = advertisedMap.values.sortedBy { it.name.lowercase() }
            }
        }
    }

    private fun propertyNames(p: Int): List<String> = buildList {
        if ((p and BluetoothGattCharacteristic.PROPERTY_READ) != 0) add("read")
        if ((p and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) add("write")
        if ((p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) add("writeWithoutResponse")
        if ((p and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) add("notify")
        if ((p and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0) add("indicate")
    }
}
