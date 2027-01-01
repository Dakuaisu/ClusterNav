package com.clusternav.android.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.clusternav.core.domain.BikeLinkFailure
import com.clusternav.core.domain.BikeLinkState
import com.clusternav.core.domain.BluetoothUuid
import com.clusternav.core.domain.BluetoothUnavailableReason
import com.clusternav.core.domain.CharacteristicProperties
import com.clusternav.core.domain.ClusterGATT
import com.clusternav.core.domain.ClusterLinkInfo
import com.clusternav.core.domain.ClusterOpening
import com.clusternav.core.domain.LinkValidationResult
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.ReconnectPolicy
import com.clusternav.core.domain.RideClock
import com.clusternav.core.domain.WriteMode
import com.clusternav.core.drivers.ClusterClock
import com.clusternav.core.drivers.ClusterDriver
import com.clusternav.core.drivers.ClusterDriverId
import com.clusternav.core.drivers.ClusterProfile
import com.clusternav.core.drivers.ClusterSession
import com.clusternav.core.drivers.ClusterStep
import com.clusternav.core.drivers.SuzukiDriver
import com.clusternav.core.drivers.TVSModel
import com.clusternav.core.drivers.TripperHandshake
import com.clusternav.core.input.HandlebarEvent
import com.clusternav.core.link.BikeLinkLifecycle
import com.clusternav.core.link.ClusterChannel
import com.clusternav.core.link.ClusterWriteEvent
import com.clusternav.core.link.ClusterWritePump
import com.clusternav.core.link.ClusterWriteTransport
import com.clusternav.core.link.WriteCompletionRouter
import com.clusternav.core.protocol.GeneralStatusProfile
import com.clusternav.core.protocol.TbtFrameSummary
import com.clusternav.core.session.SessionCoordinator
import com.clusternav.core.setup.DashboardReport
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class AndroidBleLink(
    private val context: Context,
    private val scope: CoroutineScope,
    private val clock: RideClock,
    private val coordinator: SessionCoordinator,
    private val prefs: SharedPreferences,
    private val hondaKeyStore: HondaKeyStore,
    private val onRefreshPhoneStatus: () -> Unit = {},
    private val reconnectPolicy: ReconnectPolicy = ReconnectPolicy(),
    private val gattConnector: (BluetoothDevice, BluetoothGattCallback) -> BluetoothGatt? = { device, callback ->
        @Suppress("MissingPermission")
        device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
    },
    private val characteristicWriter: (BluetoothGatt, BluetoothGattCharacteristic, ByteArray, Int) -> Boolean = { activeGatt, ch, payload, writeType ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            @Suppress("MissingPermission")
            activeGatt.writeCharacteristic(ch, payload, writeType) == android.bluetooth.BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            ch.writeType = writeType
            @Suppress("DEPRECATION")
            ch.value = payload
            @Suppress("DEPRECATION", "MissingPermission")
            activeGatt.writeCharacteristic(ch)
        }
    },
    private val descriptorWriter: (BluetoothGatt, BluetoothGattDescriptor, ByteArray) -> Boolean = { activeGatt, cccd, value ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            @Suppress("MissingPermission")
            activeGatt.writeDescriptor(cccd, value) == android.bluetooth.BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            cccd.value = value
            @Suppress("DEPRECATION", "MissingPermission")
            activeGatt.writeDescriptor(cccd)
        }
    },
    private val servicesProvider: (BluetoothGatt) -> List<android.bluetooth.BluetoothGattService> = {
        it.services.orEmpty()
    },
    private val rssiReader: (BluetoothGatt) -> Boolean = {
        @Suppress("MissingPermission")
        runCatching { it.readRemoteRssi() }.getOrDefault(false)
    },
    private val mtuRequester: (BluetoothGatt, Int) -> Boolean = { activeGatt, mtu ->
        @Suppress("MissingPermission")
        runCatching { activeGatt.requestMtu(mtu) }.getOrDefault(false)
    },
    private val serviceDiscoverer: (BluetoothGatt) -> Boolean = { activeGatt ->
        @Suppress("MissingPermission")
        runCatching { activeGatt.discoverServices() }.getOrDefault(false)
    },
    private val notificationSetter: (BluetoothGatt, BluetoothGattCharacteristic, Boolean) -> Boolean = { activeGatt, ch, enabled ->
        @Suppress("MissingPermission")
        runCatching { activeGatt.setCharacteristicNotification(ch, enabled) }.getOrDefault(false)
    },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val tripperServerFactory: (Context, (ByteArray) -> Unit, (Int) -> Unit) -> TripperServerHandle = { ctx, onWrite, onFail ->
        TripperGattServer(ctx, onWrite, onFail)
    }
) : BikeLinkController, ClusterWriteTransport {

    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter?
        get() = bluetoothManager?.adapter

    private val _state = MutableStateFlow<BikeLinkState>(BikeLinkState.Idle)
    override val state: StateFlow<BikeLinkState> = _state.asStateFlow()

    private val _discovered = MutableStateFlow<List<DiscoveredBike>>(emptyList())
    override val discovered: StateFlow<List<DiscoveredBike>> = _discovered.asStateFlow()

    private val _connectedBike = MutableStateFlow<ConnectedBikeInfo?>(null)
    override val connectedBike: StateFlow<ConnectedBikeInfo?> = _connectedBike.asStateFlow()

    private val _rememberedBikeId = MutableStateFlow(prefs.getString(KEY_BIKE_ID, null))
    override val rememberedBikeId: StateFlow<String?> = _rememberedBikeId.asStateFlow()

    private val _rememberedBikeName = MutableStateFlow(prefs.getString(KEY_BIKE_NAME, null))
    override val rememberedBikeName: StateFlow<String?> = _rememberedBikeName.asStateFlow()

    private val _recentFrames = MutableStateFlow<List<SentFrameRecord>>(emptyList())
    override val recentFrames: StateFlow<List<SentFrameRecord>> = _recentFrames.asStateFlow()

    private val _gattServices = MutableStateFlow<List<GattServiceInfo>>(emptyList())
    override val gattServices: StateFlow<List<GattServiceInfo>> = _gattServices.asStateFlow()

    private val _selectedTvsModel = MutableStateFlow(
        prefs.getString(KEY_TVS_MODEL, null)?.let { raw -> TVSModel.entries.firstOrNull { it.name == raw } }
    )
    override val selectedTvsModel: StateFlow<TVSModel?> = _selectedTvsModel.asStateFlow()

    override var onConsoleEvent: ((ConsoleLinkEvent) -> Unit)? = null
    override var onDashboardButton: ((HandlebarEvent) -> Unit)? = null
    override var onLinkActivity: (() -> Unit)? = null
    override var onWriteEvent: ((ClusterWriteEvent) -> Unit)? = null
    override var onWriteAnswered: ((Int) -> Unit)? = null
    override var onBikeForgotten: ((String) -> Unit)? = null
    private var lastPumpAckWriteAt: MonotonicInstant? = null

    private val lifecycle = BikeLinkLifecycle()
    private var router = WriteCompletionRouter()
    private val frameIds = AtomicLong(0)
    private val discoveredMap = LinkedHashMap<String, DiscoveredBike>()
    private val charCache = HashMap<String, BluetoothGattCharacteristic>()

    private var gatt: BluetoothGatt? = null
    private var navChar: BluetoothGattCharacteristic? = null
    private var statusChar: BluetoothGattCharacteristic? = null
    private var pump: ClusterWritePump? = null
    private var activeProfile: ClusterProfile = ClusterProfile.bajaj
    private var activeDriver: ClusterDriver? = null
    private var sessionRunner: ClusterSessionRunner? = null
    private var activeLinkInfo: ClusterLinkInfo? = null
    private var tripperHandshake: TripperHandshake? = null
    private var tripperServer: TripperServerHandle? = null
    private var tripperServerOwner: Pair<String, Int>? = null
    private var negotiatedMtu: Int = 23
    private var currentDeviceName: String = "Motorcycle"
    private var currentAdvertisedName: String? = null
    private var currentRssi: Int? = null
    private var disconnectRequestedByUser = false
    private var reconnectJob: Job? = null
    private var scanJob: Job? = null
    private var scanEmitJob: Job? = null
    private var connectTimeoutJob: Job? = null
    private var discoveryTimeoutJob: Job? = null
    private var sessionTimeoutJob: Job? = null
    private var tripperKeepaliveJob: Job? = null
    private var tripperPinTimeoutJob: Job? = null
    private var pendingSetupJob: Job? = null
    private var releasingLink = false
    private var forgetPendingInRelease = false
    private var releaseCancelToken = 0L
    private val scanEpoch = AtomicLong(0L)
    private var connectedEpoch: Int? = null
    private var ticking = false
    private var pendingListen: Triple<String, Int, String>? = null
    private var pendingGreetingPackets = ArrayDeque<ByteArray>()
    private var inFlightIsGreeting = false
    private var tickJob: Job? = null
    private var scanning = false
    private val gattQueue = GattOperationQueue(
        clock = clock,
        onIdle = {
            if (lifecycle.target != null && pump != null) {
                pump?.transportReadyForWriteWithoutResponse()
            }
        },
        onDeferredFailure = { op ->
            val dev = lifecycle.target
            val ep = lifecycle.epoch
            scope.launch {
                if (dev != null && lifecycle.owns(dev, ep)) {
                    handleDeferredGattFailure(op)
                }
            }
        },
        onTimeout = { op ->
            handleGattTimeout(op)
        },
        onOpStarted = {
            scheduleNextTick()
        }
    )

    override val reportsWithoutResponseCompletion: Boolean = true

    override val canSendWriteWithoutResponse: Boolean
        get() = gatt != null && !gattQueue.isBusy

    override fun canWrite(mode: WriteMode): Boolean =
        gatt != null && !gattQueue.isBusy

    override fun maximumWriteLength(mode: WriteMode): Int =
        (negotiatedMtu - 3).coerceAtLeast(20)

    private val bondReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != BluetoothDevice.ACTION_BOND_STATE_CHANGED) return
            val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            } ?: return
            val bondState = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)
            if (lifecycle.isCurrent(device.address) && bondState == BluetoothDevice.BOND_BONDED) {
                scope.launch { discoverServicesIfCurrent(device.address, lifecycle.epoch) }
            }
        }
    }

    private val btStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_OFF, BluetoothAdapter.STATE_TURNING_OFF -> {
                    scope.launch {
                        releaseCancelToken += 1L
                        releasingLink = false
                        reconnectJob?.cancel()
                        connectTimeoutJob?.cancel()
                        teardownLink()
                        lifecycle.retire()
                        _state.value = BikeLinkState.Unavailable(BluetoothUnavailableReason.POWERED_OFF)
                    }
                }
                BluetoothAdapter.STATE_ON -> {
                    scope.launch {
                        refreshAvailability()
                        if (!disconnectRequestedByUser) {
                            connectRemembered(automatically = true)
                        }
                    }
                }
            }
        }
    }

    init {
        coordinator.onActivity = {
            scheduleNextTick()
            onLinkActivity?.invoke()
        }
        coordinator.onWriteEvent = { event ->
            onWriteEvent?.invoke(event)
            if (event is ClusterWriteEvent.TimedOut || event is ClusterWriteEvent.Unhealthy) {
                val id = lifecycle.target
                val epoch = lifecycle.epoch
                if (id != null) {
                    scope.launch {
                        if (lifecycle.owns(id, epoch)) {
                            handleLinkEnd(id, BikeLinkLifecycle.EndReason.Interrupted)
                        }
                    }
                }
            }
        }
        ContextCompat.registerReceiver(
            context,
            bondReceiver,
            IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED
        )
        ContextCompat.registerReceiver(
            context,
            btStateReceiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED
        )
        refreshAvailability()
    }

    override fun refreshAvailability() {
        val reason = unavailabilityReason()
        if (reason != null) {
            _state.value = BikeLinkState.Unavailable(reason)
        } else if (_state.value is BikeLinkState.Unavailable) {
            _state.value = BikeLinkState.Idle
        }
    }

    private fun unavailabilityReason(): BluetoothUnavailableReason? {
        val btAdapter = adapter ?: return BluetoothUnavailableReason.UNSUPPORTED
        if (!hasConnectPermission()) return BluetoothUnavailableReason.UNAUTHORIZED
        if (!btAdapter.isEnabled) return BluetoothUnavailableReason.POWERED_OFF
        return null
    }

    private fun hasScanPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        }

    private fun hasConnectPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    private fun isConnectionActive(): Boolean = when (_state.value) {
        BikeLinkState.Connecting,
        is BikeLinkState.Reconnecting,
        BikeLinkState.Discovering,
        is BikeLinkState.Ready,
        is BikeLinkState.NeedsCode,
        BikeLinkState.CheckingCode,
        BikeLinkState.NeedsModel -> true
        else -> false
    }

    private fun hasActiveConnectionAttempt(): Boolean =
        !disconnectRequestedByUser && ((gatt != null && lifecycle.isActive) || reconnectJob?.isActive == true)

    private fun connectionAttemptState(): BikeLinkState = when {
        discoveryTimeoutJob?.isActive == true || sessionTimeoutJob?.isActive == true -> BikeLinkState.Discovering
        lifecycle.retryAttempt > 0 -> BikeLinkState.Reconnecting(lifecycle.retryAttempt)
        else -> BikeLinkState.Connecting
    }

    @SuppressLint("MissingPermission")
    override fun startScan() {
        if (isConnectionActive()) return
        refreshAvailability()
        if (adapter == null) {
            _state.value = BikeLinkState.Unavailable(BluetoothUnavailableReason.UNSUPPORTED)
            return
        }
        if (!hasScanPermission() || !hasConnectPermission()) {
            _state.value = BikeLinkState.Unavailable(BluetoothUnavailableReason.UNAUTHORIZED)
            return
        }
        if (adapter?.isEnabled != true) {
            _state.value = BikeLinkState.Unavailable(BluetoothUnavailableReason.POWERED_OFF)
            return
        }
        stopScan()
        val epochAtStart = scanEpoch.incrementAndGet()
        discoveredMap.clear()
        _discovered.value = emptyList()
        val scanner = adapter?.bluetoothLeScanner ?: return
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        scanning = true
        _state.value = BikeLinkState.Scanning
        val started = runCatching {
            scanner.startScan(null, settings, scanCallback)
        }.onFailure { err ->
            scanning = false
            _state.value = if (err is SecurityException) {
                BikeLinkState.Unavailable(BluetoothUnavailableReason.UNAUTHORIZED)
            } else {
                BikeLinkState.Idle
            }
        }.isSuccess
        if (!started) return
        scanJob = scope.launch {
            delay(25.seconds)
            if (scanEpoch.get() == epochAtStart) stopScan()
        }
    }

    @SuppressLint("MissingPermission")
    override fun stopScan() {
        scanEpoch.incrementAndGet()
        scanJob?.cancel()
        scanJob = null
        scanEmitJob?.cancel()
        scanEmitJob = null
        if (scanning && hasScanPermission()) {
            runCatching { adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
        }
        scanning = false
        if (_state.value == BikeLinkState.Scanning) {
            _state.value = if (hasActiveConnectionAttempt()) {
                connectionAttemptState()
            } else {
                BikeLinkState.Idle
            }
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanFailed(errorCode: Int) {
            val capturedEpoch = scanEpoch.get()
            scope.launch {
                if (capturedEpoch != scanEpoch.get() || !scanning) return@launch
                scanJob?.cancel()
                scanJob = null
                scanning = false
                if (_state.value == BikeLinkState.Scanning) {
                    _state.value = if (hasActiveConnectionAttempt()) {
                        connectionAttemptState()
                    } else {
                        BikeLinkState.Idle
                    }
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            val capturedEpoch = scanEpoch.get()
            val name = result.scanRecord?.deviceName ?: runCatching { device.name }.getOrNull().orEmpty()
            val services = result.scanRecord?.serviceUuids
                ?.map(ParcelUuid::toString)
                ?.map { it.uppercase() }
                ?.toSet()
                .orEmpty()
            if (name.isNotBlank() || services.isNotEmpty()) {
                scope.launch {
                    if (capturedEpoch != scanEpoch.get() || !scanning) return@launch
                    val existing = discoveredMap[device.address]
                    val mergedServices = existing?.serviceUuids.orEmpty() + services
                    val effectiveName = name.ifBlank { existing?.name.orEmpty() }
                    val matchedProfile = ClusterProfile.all.firstOrNull { profile ->
                        mergedServices.any { uuidMatches(it, profile.service) }
                    } ?: ClusterProfile.likely(effectiveName)
                    if (matchedProfile == null && effectiveName.isBlank()) return@launch
                    val bike = DiscoveredBike(
                        id = device.address,
                        name = effectiveName.ifBlank { matchedProfile?.name ?: "Motorcycle" },
                        rssi = result.rssi,
                        serviceUuids = mergedServices,
                        guessedProfile = matchedProfile ?: existing?.guessedProfile ?: ClusterProfile.bajaj
                    )
                    if (existing == null && discoveredMap.size >= MAX_DISCOVERED_BIKES) {
                        val evictKey = discoveredMap.entries
                            .filter { (_, entry) ->
                                ClusterProfile.all.none { p -> entry.serviceUuids.any { uuidMatches(it, p.service) } } &&
                                    ClusterProfile.likely(entry.name) == null
                            }
                            .minByOrNull { it.value.rssi }?.key
                            ?: discoveredMap.keys.firstOrNull()
                        if (evictKey != null) discoveredMap.remove(evictKey)
                    }
                    discoveredMap[bike.id] = bike
                    val urgentEmit = _discovered.value.isEmpty() ||
                        (matchedProfile != null && (existing == null || existing.guessedProfile != matchedProfile))
                    if (urgentEmit) {
                        scanEmitJob?.cancel()
                        scanEmitJob = null
                        emitDiscoveredSorted()
                    } else if (scanEmitJob?.isActive != true) {
                        scanEmitJob = scope.launch {
                            delay(250L)
                            scanEmitJob = null
                            emitDiscoveredSorted()
                        }
                    }
                }
            }
        }
    }

    private fun emitDiscoveredSorted() {
        _discovered.value = discoveredMap.values.sortedWith(
            compareByDescending<DiscoveredBike> { d ->
                ClusterProfile.all.any { p -> d.serviceUuids.any { uuidMatches(it, p.service) } }
            }
                .thenByDescending { ClusterProfile.likely(it.name) != null }
                .thenByDescending { it.rssi }
        )
    }

    @SuppressLint("MissingPermission")
    override fun connect(deviceId: String) {
        val reason = unavailabilityReason()
        if (reason != null) {
            stopScan()
            _state.value = BikeLinkState.Unavailable(reason)
            return
        }
        val device = runCatching { adapter?.getRemoteDevice(deviceId) }.getOrNull() ?: return
        stopScan()
        releaseCancelToken += 1L
        if (releasingLink) {
            val wasForget = forgetPendingInRelease
            releasingLink = false
            forgetPendingInRelease = false
            teardownLink()
            lifecycle.forget()
            if (wasForget) coordinator.forgetDriver()
        }
        if (lifecycle.isCurrent(deviceId)) return
        disconnectRequestedByUser = false
        reconnectJob?.cancel()
        pendingSetupJob?.cancel()
        pendingSetupJob = null
        val begin = lifecycle.begin(deviceId)
        if (begin.replaced != null) {
            teardownLink()
        }
        currentAdvertisedName = discoveredMap[deviceId]?.name
        currentDeviceName = currentAdvertisedName
            ?: runCatching { device.name }.getOrNull()
            ?: prefs.getString(KEY_BIKE_NAME, null)
            ?: "Motorcycle"
        prefs.edit {
            putString(KEY_BIKE_ID, deviceId)
            putString(KEY_BIKE_NAME, currentDeviceName)
        }
        _rememberedBikeId.value = deviceId
        _rememberedBikeName.value = currentDeviceName
        negotiatedMtu = 23
        _state.value = if (lifecycle.retryAttempt > 0) {
            BikeLinkState.Reconnecting(lifecycle.retryAttempt)
        } else {
            BikeLinkState.Connecting
        }
        val epoch = begin.epoch
        connectTimeoutJob?.cancel()
        connectTimeoutJob = scope.launch {
            delay(15.seconds)
            if (lifecycle.owns(deviceId, epoch) && _state.value !is BikeLinkState.Discovering &&
                !_state.value.isReady &&
                _state.value !is BikeLinkState.NeedsCode && _state.value !is BikeLinkState.NeedsModel
            ) {
                handleLinkEnd(deviceId, BikeLinkLifecycle.EndReason.Interrupted)
            }
        }
        val connectResult = runCatching {
            gattConnector(device, gattCallback(deviceId, epoch))
        }
        val connectedGatt = connectResult.getOrElse { err ->
            if (err is SecurityException) {
                connectTimeoutJob?.cancel()
                teardownLink()
                lifecycle.retire()
                _state.value = BikeLinkState.Unavailable(BluetoothUnavailableReason.UNAUTHORIZED)
            } else {
                handleLinkEnd(deviceId, BikeLinkLifecycle.EndReason.Interrupted)
            }
            return
        }
        if (connectedGatt == null) {
            handleLinkEnd(deviceId, BikeLinkLifecycle.EndReason.Interrupted)
            return
        }
        if (lifecycle.owns(deviceId, epoch)) {
            gatt = connectedGatt
        } else {
            runCatching { connectedGatt.close() }
        }
    }

    override fun reconnectRemembered() {
        connectRemembered(automatically = false)
    }

    override fun connectRemembered(automatically: Boolean) {
        val id = prefs.getString(KEY_BIKE_ID, null) ?: return
        if (automatically && (disconnectRequestedByUser || _state.value.isReady || lifecycle.isCurrent(id))) {
            return
        }
        val reason = unavailabilityReason()
        if (reason != null) {
            _state.value = BikeLinkState.Unavailable(reason)
            return
        }
        connect(id)
    }

    override fun disconnect() {
        stopScan()
        disconnectRequestedByUser = true
        reconnectJob?.cancel()
        connectTimeoutJob?.cancel()
        forgetPendingInRelease = false
        releasingLink = true
        val token = ++releaseCancelToken
        coordinator.clearForLinkRelease {
            if (token != releaseCancelToken) return@clearForLinkRelease
            releasingLink = false
            forgetPendingInRelease = false
            teardownLink()
            lifecycle.forget()
            _state.value = BikeLinkState.Idle
        }
    }

    override fun forgetBike() {
        stopScan()
        disconnectRequestedByUser = true
        reconnectJob?.cancel()
        connectTimeoutJob?.cancel()
        val oldId = prefs.getString(KEY_BIKE_ID, null)
        // Clear persisted pairing state immediately so link loss or BT off cannot drop forgetBike().
        oldId?.let {
            hondaKeyStore.delete(it)
            setKnowsThisPhone(it, false)
            prefs.edit { remove(tripperPairedKey(it)) }
            onBikeForgotten?.invoke(it)
        }
        prefs.edit { remove(KEY_BIKE_ID).remove(KEY_BIKE_NAME).remove(KEY_TVS_MODEL) }
        _rememberedBikeId.value = null
        _rememberedBikeName.value = null
        _selectedTvsModel.value = null
        forgetPendingInRelease = true
        releasingLink = true
        val token = ++releaseCancelToken
        coordinator.clearForLinkRelease {
            if (token != releaseCancelToken) return@clearForLinkRelease
            releasingLink = false
            forgetPendingInRelease = false
            teardownLink()
            lifecycle.forget()
            coordinator.forgetDriver()
            _state.value = BikeLinkState.Idle
        }
    }

    override fun clearRecentFrames() {
        _recentFrames.value = emptyList()
    }

    override fun selectTvsModel(model: TVSModel) {
        _selectedTvsModel.value = model
        prefs.edit { putString(KEY_TVS_MODEL, model.name) }
        val deviceId = lifecycle.target ?: return
        val activeGatt = gatt ?: return
        if (_state.value == BikeLinkState.NeedsModel) {
            scope.launch {
                val names = listOfNotNull(currentAdvertisedName, currentDeviceName).distinct()
                val driver = ClusterProfile.tvs.driver(names, tvsModel = model) ?: return@launch
                activeDriver = driver
                _state.value = BikeLinkState.Discovering
                startDiscoveryTimeout(deviceId, lifecycle.epoch)
                finishNonBajajSetup(activeGatt, deviceId, lifecycle.epoch, ClusterProfile.tvs, driver, activeLinkInfo ?: return@launch)
            }
        }
    }

    override fun submitPairingCode(digits: String) {
        val deviceId = lifecycle.target ?: return
        val epoch = lifecycle.epoch
        val hs = tripperHandshake ?: return
        val packet = hs.enter(digits) ?: return
        _state.value = BikeLinkState.CheckingCode
        tripperPinTimeoutJob?.cancel()
        tripperPinTimeoutJob = scope.launch {
            delay(8.seconds)
            if (lifecycle.owns(deviceId, epoch) && tripperHandshake === hs && hs.step == TripperHandshake.Step.CheckingPin) {
                hs.gaveNoAnswer()
                _state.value = BikeLinkState.NeedsCode(wasWrong = false)
            }
        }
        writeRawToNav(packet)
    }

    override fun requestPairingCodeAgain() {
        if (releasingLink || disconnectRequestedByUser) return
        if (activeProfile.id != com.clusternav.core.drivers.ClusterDriverId.TRIPPER_POD) return
        val deviceId = lifecycle.target ?: return
        val activeGatt = gatt ?: return
        val info = activeLinkInfo ?: return
        val driver = activeDriver ?: return
        val epoch = lifecycle.epoch
        if (!lifecycle.isCurrent(deviceId)) return
        _connectedBike.value = null
        lifecycle.resetValidation(deviceId, epoch)
        coordinator.linkLost()
        pump = null
        lastPumpAckWriteAt = null
        router.reset()
        pendingGreetingPackets.clear()
        inFlightIsGreeting = false
        tripperPinTimeoutJob?.cancel()
        tripperPinTimeoutJob = null
        tripperKeepaliveJob?.cancel()
        tripperKeepaliveJob = null
        startSessionTimeout(deviceId, epoch)
        setKnowsThisPhone(deviceId, false)
        prefs.edit { remove(tripperPairedKey(deviceId)) }
        if (!ensureTripperServer(activeGatt, deviceId, epoch, activeProfile, driver, info)) {
            handleLinkEnd(deviceId, BikeLinkLifecycle.EndReason.Interrupted)
            return
        }
        val clk = ClusterClock.fromEpochMs(clock.wallNowMs, TimeZone.getDefault())
        val (hs, initial) = TripperHandshake.begin(paired = false, clock = clk)
        tripperHandshake = hs
        if (initial.any { !writeRawToNav(it) }) return
        _state.value = BikeLinkState.NeedsCode(wasWrong = false)
        startTripperKeepalive(deviceId, epoch)
    }

    override fun exploreGatt() {
        onConsoleEvent?.invoke(ConsoleLinkEvent.Explored(_gattServices.value))
    }

    @SuppressLint("MissingPermission")
    override fun rawRead(uuid: String): String? {
        val activeGatt = gatt ?: return "Bike not connected."
        if (!_state.value.isReady) return "Bike not connected."
        val ch = findCharacteristic(uuid) ?: return "Characteristic not found."
        val op = GattOperationQueue.GattOp.ReadCharacteristic(
            uuid = uuid.uppercase(),
            isSession = false,
            start = { runCatching { activeGatt.readCharacteristic(ch) }.getOrDefault(false) }
        )
        val ok = gattQueue.enqueue(op)
        return if (ok) null else "Couldn't start Bluetooth read."
    }

    @SuppressLint("MissingPermission")
    override fun rawWrite(bytes: ByteArray, uuid: String, withResponse: Boolean): String? {
        val activeGatt = gatt ?: return "Bike not connected."
        if (!_state.value.isReady) return "Bike not connected."
        val ch = findCharacteristic(uuid) ?: return "Characteristic not found."
        if (DashboardReport.isBlockedFirmwareUuid(uuid, ch.service?.uuid?.toString())) {
            return "Firmware-update channel is blocked."
        }
        val maxLen = maximumWriteLength(if (withResponse) WriteMode.WITH_RESPONSE else WriteMode.WITHOUT_RESPONSE)
        if (bytes.size > maxLen) return "Payload (${bytes.size} B) exceeds max write ($maxLen B)."
        val rawId = if (withResponse) {
            val reg = router.beginRaw(uuid, pump?.inFlightChannel)
            if (reg is WriteCompletionRouter.BeginResult.ChannelBusy) {
                return "Wait for the active write on this channel to finish."
            }
            (reg as WriteCompletionRouter.BeginResult.Registered).id
        } else {
            null
        }
        val payload = bytes.copyOf()
        val writeType = if (withResponse) {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
        val mode = if (withResponse) WriteMode.WITH_RESPONSE else WriteMode.WITHOUT_RESPONSE
        val op = GattOperationQueue.GattOp.WriteCharacteristic(
            uuid = uuid.uppercase(),
            channel = null,
            mode = mode,
            source = GattOperationQueue.WriteSource.RAW,
            rawId = rawId,
            start = { dispatchWrite(activeGatt, ch, payload, writeType) }
        )
        val dispatched = gattQueue.enqueue(op)
        if (!dispatched) {
            if (rawId != null) router.cancelRaw(rawId)
            return "Bluetooth rejected the write."
        }
        if (!withResponse) {
            onConsoleEvent?.invoke(ConsoleLinkEvent.Submitted(uuid))
        }
        return null
    }

    fun close() {
        releaseCancelToken += 1L
        releasingLink = false
        tickJob?.cancel()
        reconnectJob?.cancel()
        connectTimeoutJob?.cancel()
        stopScan()
        teardownLink()
        runCatching { context.unregisterReceiver(bondReceiver) }
        runCatching { context.unregisterReceiver(btStateReceiver) }
    }

    @SuppressLint("MissingPermission")
    override fun write(bytes: ByteArray, channel: ClusterChannel, mode: WriteMode): Boolean {
        val activeGatt = gatt ?: return false
        val characteristic = when (channel) {
            ClusterChannel.NAVIGATION -> navChar
            ClusterChannel.STATUS -> statusChar
        } ?: return false
        val copy = bytes.copyOf()
        val writeType = when (mode) {
            WriteMode.WITH_RESPONSE -> BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            WriteMode.WITHOUT_RESPONSE -> BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
        val op = GattOperationQueue.GattOp.WriteCharacteristic(
            uuid = characteristic.uuid.toString().uppercase(),
            channel = channel,
            mode = mode,
            source = GattOperationQueue.WriteSource.PUMP,
            start = { dispatchWrite(activeGatt, characteristic, copy, writeType) }
        )
        val accepted = gattQueue.tryDispatchImmediate(op)
        if (!accepted) return false
        if (mode == WriteMode.WITH_RESPONSE) {
            lastPumpAckWriteAt = clock.now
            if (channel == ClusterChannel.NAVIGATION && pendingGreetingPackets.firstOrNull()?.contentEquals(copy) == true) {
                inFlightIsGreeting = true
            } else if (channel == ClusterChannel.NAVIGATION) {
                inFlightIsGreeting = false
            }
        }
        val record = SentFrameRecord(
            id = frameIds.incrementAndGet(),
            timestampMs = clock.wallNowMs,
            channel = channel,
            bytes = copy,
            summary = if (activeProfile.id == ClusterDriverId.BAJAJ_OTC && channel == ClusterChannel.NAVIGATION) {
                TbtFrameSummary.decode(copy)
            } else {
                null
            }
        )
        _recentFrames.value = (listOf(record) + _recentFrames.value).take(40)
        return true
    }

    @SuppressLint("MissingPermission")
    private fun writeRawToNav(
        bytes: ByteArray,
        mode: WriteMode = activeLinkInfo?.navigationWriteMode ?: WriteMode.WITH_RESPONSE
    ): Boolean {
        val activeGatt = gatt ?: return false
        val ch = navChar ?: return false
        val payload = bytes.copyOf()
        val writeType = if (mode == WriteMode.WITH_RESPONSE) {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
        val accepted = gattQueue.enqueue(
            GattOperationQueue.GattOp.WriteCharacteristic(
                uuid = ch.uuid.toString().uppercase(),
                channel = null,
                mode = mode,
                source = GattOperationQueue.WriteSource.TRIPPER,
                start = { dispatchWrite(activeGatt, ch, payload, writeType) }
            )
        )
        if (!accepted) {
            lifecycle.target?.let { handleLinkEnd(it, BikeLinkLifecycle.EndReason.Interrupted) }
            return false
        }
        return true
    }

    private fun handleDeferredGattFailure(op: GattOperationQueue.GattOp) {
        when (op) {
            is GattOperationQueue.GattOp.WriteCharacteristic -> when (op.source) {
                GattOperationQueue.WriteSource.PUMP -> {
                    if (op.channel != null) {
                        pump?.didCompleteWrite(op.channel, false)
                    }
                }
                GattOperationQueue.WriteSource.RAW -> {
                    if (op.mode == WriteMode.WITH_RESPONSE) {
                        op.rawId?.let { router.cancelRaw(it) }
                        onConsoleEvent?.invoke(ConsoleLinkEvent.Wrote(op.uuid, "Bluetooth rejected the write."))
                        pump?.channelReleased()
                    }
                }
                GattOperationQueue.WriteSource.SESSION -> {
                    sessionRunner?.onWriteCompleted(op.uuid, success = false)
                    if (sessionRunner == null) {
                        lifecycle.target?.let { handleLinkEnd(it, BikeLinkLifecycle.EndReason.Interrupted) }
                    }
                }
                GattOperationQueue.WriteSource.TRIPPER -> {
                    lifecycle.target?.let { handleLinkEnd(it, BikeLinkLifecycle.EndReason.Interrupted) }
                }
            }
            is GattOperationQueue.GattOp.ReadCharacteristic -> {
                if (op.isSession) {
                    sessionRunner?.onReadCompleted(op.uuid, bytes = null, success = false)
                } else {
                    onConsoleEvent?.invoke(ConsoleLinkEvent.Read(op.uuid, null, "Couldn't start Bluetooth read."))
                }
            }
            is GattOperationQueue.GattOp.WriteDescriptor -> {
                if (sessionRunner?.isActive == true) {
                    sessionRunner?.onDescriptorWrite(op.uuid, success = false)
                } else {
                    pendingListen = null
                    lifecycle.target?.let { handleLinkEnd(it, BikeLinkLifecycle.EndReason.Interrupted) }
                }
            }
            is GattOperationQueue.GattOp.RequestMtu,
            is GattOperationQueue.GattOp.DiscoverServices -> {
                lifecycle.target?.let { handleLinkEnd(it, BikeLinkLifecycle.EndReason.Interrupted) }
            }
            is GattOperationQueue.GattOp.ReadRemoteRssi -> Unit
        }
    }

    @SuppressLint("MissingPermission")
    private fun handleGattTimeout(op: GattOperationQueue.GattOp) {
        when (op) {
            is GattOperationQueue.GattOp.ReadRemoteRssi -> Unit
            is GattOperationQueue.GattOp.RequestMtu -> {
                lifecycle.target?.let { handleLinkEnd(it, BikeLinkLifecycle.EndReason.Interrupted) }
            }
            is GattOperationQueue.GattOp.DiscoverServices -> {
                lifecycle.target?.let { handleLinkEnd(it, BikeLinkLifecycle.EndReason.Interrupted) }
            }
            is GattOperationQueue.GattOp.WriteDescriptor -> {
                if (sessionRunner?.isActive == true) {
                    sessionRunner?.onDescriptorWrite(op.uuid, success = false)
                } else {
                    pendingListen = null
                    lifecycle.target?.let { handleLinkEnd(it, BikeLinkLifecycle.EndReason.Interrupted) }
                }
            }
            is GattOperationQueue.GattOp.ReadCharacteristic -> {
                if (op.isSession) {
                    sessionRunner?.onReadCompleted(op.uuid, bytes = null, success = false)
                } else {
                    onConsoleEvent?.invoke(ConsoleLinkEvent.Read(op.uuid, null, "Bluetooth read timed out."))
                }
            }
            is GattOperationQueue.GattOp.WriteCharacteristic -> when (op.source) {
                GattOperationQueue.WriteSource.PUMP -> {
                    val id = lifecycle.target
                    val epoch = lifecycle.epoch
                    if (op.channel != null) {
                        pump?.tick()
                        if (pump?.hasWriteInFlight == true) {
                            pump?.didCompleteWrite(op.channel, false)
                        }
                    }
                    if (id != null && lifecycle.owns(id, epoch)) {
                        handleLinkEnd(id, BikeLinkLifecycle.EndReason.Interrupted)
                    }
                }
                GattOperationQueue.WriteSource.RAW -> {
                    op.rawId?.let { router.cancelRaw(it) }
                    onConsoleEvent?.invoke(ConsoleLinkEvent.Wrote(op.uuid, "Bluetooth write timed out."))
                    lifecycle.target?.let { handleLinkEnd(it, BikeLinkLifecycle.EndReason.Interrupted) }
                }
                GattOperationQueue.WriteSource.SESSION -> {
                    sessionRunner?.onWriteCompleted(op.uuid, success = false)
                    lifecycle.target?.let { handleLinkEnd(it, BikeLinkLifecycle.EndReason.Interrupted) }
                }
                GattOperationQueue.WriteSource.TRIPPER -> {
                    lifecycle.target?.let { handleLinkEnd(it, BikeLinkLifecycle.EndReason.Interrupted) }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun dispatchWrite(
        activeGatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        payload: ByteArray,
        writeType: Int
    ): Boolean = characteristicWriter(activeGatt, characteristic, payload, writeType)

    private fun gattCallback(deviceId: String, epoch: Int) = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            scope.launch {
                val activeGatt = this@AndroidBleLink.gatt
                if (!lifecycle.owns(deviceId, epoch) || (activeGatt != null && gatt !== activeGatt)) {
                    runCatching { gatt.close() }
                    return@launch
                }
                if (activeGatt == null) this@AndroidBleLink.gatt = gatt
                when {
                    status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED -> {
                        if (connectedEpoch == epoch ||
                            lifecycle.validatedEpoch == epoch ||
                            _state.value == BikeLinkState.Discovering ||
                            _state.value.isReady ||
                            _state.value is BikeLinkState.NeedsCode ||
                            _state.value == BikeLinkState.CheckingCode ||
                            _state.value == BikeLinkState.NeedsModel
                        ) {
                            return@launch
                        }
                        connectedEpoch = epoch
                        connectTimeoutJob?.cancel()
                        _state.value = BikeLinkState.Discovering
                        startDiscoveryTimeout(deviceId, epoch)
                        val mtuRequested = gattQueue.enqueue(
                            GattOperationQueue.GattOp.RequestMtu { mtuRequester(gatt, 185) }
                        )
                        if (!mtuRequested) {
                            handleLinkEnd(deviceId, BikeLinkLifecycle.EndReason.Interrupted)
                        }
                    }
                    newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS -> {
                        handleLinkEnd(deviceId, BikeLinkLifecycle.EndReason.Interrupted)
                    }
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            scope.launch {
                if (gatt !== this@AndroidBleLink.gatt || !lifecycle.owns(deviceId, epoch)) return@launch
                if (gattQueue.completeMtu(drain = false) == null) return@launch
                try {
                    if (status == BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED) {
                        negotiatedMtu = 23
                    } else if (status != BluetoothGatt.GATT_SUCCESS) {
                        handleLinkEnd(deviceId, BikeLinkLifecycle.EndReason.Interrupted)
                        return@launch
                    } else {
                        negotiatedMtu = mtu
                    }
                    val queued = gattQueue.enqueue(
                        GattOperationQueue.GattOp.DiscoverServices { serviceDiscoverer(gatt) }
                    )
                    if (!queued) {
                        handleLinkEnd(deviceId, BikeLinkLifecycle.EndReason.Interrupted)
                    }
                } finally {
                    if (lifecycle.owns(deviceId, epoch) && gatt === this@AndroidBleLink.gatt) {
                        gattQueue.advance()
                    }
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            scope.launch {
                if (gatt !== this@AndroidBleLink.gatt || !lifecycle.owns(deviceId, epoch)) return@launch
                if (gattQueue.completeDiscoverServices(drain = false) == null) return@launch
                try {
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        handleLinkEnd(deviceId, BikeLinkLifecycle.EndReason.Interrupted)
                        return@launch
                    }
                    cacheDiscoveredServices(gatt)
                    validateDiscoveredServices(gatt, deviceId, epoch)
                } finally {
                    if (lifecycle.owns(deviceId, epoch) && gatt === this@AndroidBleLink.gatt) {
                        gattQueue.advance()
                    }
                }
            }
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            scope.launch {
                if (gatt !== this@AndroidBleLink.gatt || !lifecycle.owns(deviceId, epoch)) return@launch
                val uuid = characteristic.uuid.toString().uppercase()
                val completed = gattQueue.completeWrite(uuid, drain = false) ?: return@launch
                val ok = status == BluetoothGatt.GATT_SUCCESS
                try {
                    when (completed.source) {
                        GattOperationQueue.WriteSource.TRIPPER -> {
                            if (!ok) {
                                handleLinkEnd(deviceId, BikeLinkLifecycle.EndReason.Interrupted)
                            }
                        }
                        GattOperationQueue.WriteSource.SESSION -> {
                            sessionRunner?.onWriteCompleted(uuid, ok)
                        }
                        GattOperationQueue.WriteSource.RAW -> {
                            if (completed.mode == WriteMode.WITH_RESPONSE) {
                                completed.rawId?.let { router.cancelRaw(it) }
                                onConsoleEvent?.invoke(
                                    ConsoleLinkEvent.Wrote(uuid, if (ok) null else "GATT status $status")
                                )
                                pump?.channelReleased()
                            }
                        }
                        GattOperationQueue.WriteSource.PUMP -> {
                            val channel = completed.channel ?: return@launch
                            if (completed.mode == WriteMode.WITH_RESPONSE) {
                                if (channel == ClusterChannel.NAVIGATION && inFlightIsGreeting) {
                                    inFlightIsGreeting = false
                                    if (ok && pendingGreetingPackets.isNotEmpty()) {
                                        pendingGreetingPackets.removeFirst()
                                        if (pendingGreetingPackets.isEmpty()) {
                                            setKnowsThisPhone(deviceId, true)
                                        }
                                    } else if (!ok) {
                                        pendingGreetingPackets.clear()
                                    }
                                }
                                if (ok) {
                                    lastPumpAckWriteAt?.let { sentAt ->
                                        val ms = (clock.now - sentAt).inWholeMilliseconds.toInt().coerceAtLeast(0)
                                        onWriteAnswered?.invoke(ms)
                                    }
                                    lastPumpAckWriteAt = null
                                }
                            }
                            pump?.didCompleteWrite(channel, ok)
                        }
                    }
                } finally {
                    if (lifecycle.owns(deviceId, epoch) && gatt === this@AndroidBleLink.gatt) {
                        gattQueue.advance()
                    }
                }
            }
        }

        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int
        ) {
            handleRead(gatt, deviceId, epoch, characteristic.uuid.toString().uppercase(), value.copyOf(), status)
        }

        @Deprecated("API < 33")
        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
            @Suppress("DEPRECATION")
            val value = characteristic.value?.copyOf() ?: ByteArray(0)
            handleRead(gatt, deviceId, epoch, characteristic.uuid.toString().uppercase(), value, status)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            handleNotify(gatt, deviceId, epoch, characteristic.uuid.toString().uppercase(), value.copyOf())
        }

        @Deprecated("API < 33")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
            @Suppress("DEPRECATION")
            val value = characteristic.value?.copyOf() ?: return
            handleNotify(gatt, deviceId, epoch, characteristic.uuid.toString().uppercase(), value)
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            scope.launch {
                if (gatt !== this@AndroidBleLink.gatt || !lifecycle.owns(deviceId, epoch)) return@launch
                val uuid = descriptor.characteristic?.uuid?.toString().orEmpty()
                val completed = gattQueue.completeDescriptorWrite(uuid, drain = false) ?: return@launch
                val resolvedUuid = uuid.ifEmpty { completed.uuid }
                val ok = status == BluetoothGatt.GATT_SUCCESS
                try {
                    if (sessionRunner?.isActive == true) {
                        sessionRunner?.onDescriptorWrite(resolvedUuid, ok)
                        return@launch
                    }
                    val awaiting = pendingListen
                    if (awaiting != null && awaiting.first == deviceId && awaiting.second == epoch &&
                        BluetoothUuid.matches(awaiting.third, resolvedUuid)
                    ) {
                        pendingListen = null
                        if (!ok) {
                            handleLinkEnd(deviceId, BikeLinkLifecycle.EndReason.Interrupted)
                        } else {
                            val driver = activeDriver ?: return@launch
                            val info = activeLinkInfo ?: return@launch
                            markNonBajajReady(gatt, deviceId, epoch, activeProfile, driver, info)
                        }
                    }
                } finally {
                    if (lifecycle.owns(deviceId, epoch) && gatt === this@AndroidBleLink.gatt) {
                        gattQueue.advance()
                    }
                }
            }
        }

        override fun onReadRemoteRssi(gatt: BluetoothGatt, rssi: Int, status: Int) {
            scope.launch {
                if (gatt !== this@AndroidBleLink.gatt || !lifecycle.owns(deviceId, epoch)) return@launch
                if (gattQueue.completeReadRssi(drain = false) == null) return@launch
                try {
                    if (status == BluetoothGatt.GATT_SUCCESS) {
                        currentRssi = rssi
                        _connectedBike.value = _connectedBike.value?.copy(rssi = rssi)
                    }
                } finally {
                    if (lifecycle.owns(deviceId, epoch) && gatt === this@AndroidBleLink.gatt) {
                        gattQueue.advance()
                    }
                }
            }
        }
    }

    private fun handleRead(
        gatt: BluetoothGatt,
        deviceId: String,
        epoch: Int,
        uuid: String,
        value: ByteArray,
        status: Int
    ) {
        scope.launch {
            if (gatt !== this@AndroidBleLink.gatt || !lifecycle.owns(deviceId, epoch)) return@launch
            val completed = gattQueue.completeRead(uuid, drain = false) ?: return@launch
            val ok = status == BluetoothGatt.GATT_SUCCESS
            try {
                if (completed.isSession) {
                    sessionRunner?.takeIf { it.isActive }?.onReadCompleted(uuid, if (ok) value else null, ok)
                } else {
                    onConsoleEvent?.invoke(
                        ConsoleLinkEvent.Read(uuid, if (ok) value else null, if (ok) null else "GATT status $status")
                    )
                }
            } finally {
                if (lifecycle.owns(deviceId, epoch) && gatt === this@AndroidBleLink.gatt) {
                    gattQueue.advance()
                }
            }
        }
    }

    private fun handleNotify(
        gatt: BluetoothGatt,
        deviceId: String,
        epoch: Int,
        uuid: String,
        value: ByteArray
    ) {
        scope.launch {
            if (gatt !== this@AndroidBleLink.gatt || !lifecycle.owns(deviceId, epoch)) return@launch
            val runner = sessionRunner
            if (runner?.isActive == true) {
                runner.onReceived(value, uuid)
                return@launch
            }
            val refusal = activeDriver?.refusal(value)
            if (refusal != null) {
                handleLinkEnd(deviceId, BikeLinkLifecycle.EndReason.Incompatible(BikeLinkFailure.Refused(refusal)))
            }
        }
    }

    private fun cacheDiscoveredServices(gatt: BluetoothGatt) {
        charCache.clear()
        val infos = servicesProvider(gatt).map { svc ->
            val svcId = BluetoothUuid.canonical(svc.uuid.toString())
            val chars = svc.characteristics.orEmpty().map { ch ->
                val chId = BluetoothUuid.canonical(ch.uuid.toString())
                charCache[chId] = ch
                GattCharacteristicInfo(chId, svcId, mapProperties(ch))
            }
            GattServiceInfo(svcId, chars)
        }
        _gattServices.value = infos
    }

    @SuppressLint("MissingPermission")
    private fun discoverServicesIfCurrent(deviceId: String, epoch: Int) {
        if (!lifecycle.owns(deviceId, epoch) ||
            lifecycle.validatedEpoch != null ||
            _state.value != BikeLinkState.Discovering ||
            sessionRunner != null ||
            pendingSetupJob?.isActive == true ||
            tripperHandshake != null ||
            pendingListen != null ||
            gattQueue.hasActiveOrQueued(GattOperationQueue.GattOp.Kind.MTU) ||
            gattQueue.hasActiveOrQueued(GattOperationQueue.GattOp.Kind.DISCOVER_SERVICES)
        ) {
            return
        }
        val activeGatt = gatt ?: return
        gattQueue.enqueue(
            GattOperationQueue.GattOp.DiscoverServices { serviceDiscoverer(activeGatt) }
        )
    }

    @SuppressLint("MissingPermission")
    private fun validateDiscoveredServices(gatt: BluetoothGatt, deviceId: String, epoch: Int) {
        if (lifecycle.validatedEpoch == epoch ||
            sessionRunner?.isActive == true ||
            tripperHandshake != null ||
            pendingListen != null
        ) {
            return
        }
        val allServices = servicesProvider(gatt)
        val bajajService = allServices.firstOrNull { uuidMatches(it.uuid.toString(), ClusterGATT.SERVICE) }
        if (bajajService != null) {
            validateBajajServices(gatt, deviceId, epoch, bajajService)
            return
        }
        val matched = ClusterProfile.all
            .filter { it.id != ClusterDriverId.BAJAJ_OTC }
            .firstNotNullOfOrNull { profile ->
                val svc = allServices.firstOrNull { uuidMatches(it.uuid.toString(), profile.service) }
                if (svc != null) profile to svc else null
            }
        if (matched == null) {
            handleLinkEnd(deviceId, BikeLinkLifecycle.EndReason.Incompatible(BikeLinkFailure.ServiceNotFound))
            return
        }
        val (matchingProfile, matchingService) = matched
        val hasAllOtherServices = matchingProfile.otherServices.all { required ->
            allServices.any { uuidMatches(it.uuid.toString(), required) }
        }
        if (!hasAllOtherServices) {
            handleLinkEnd(deviceId, BikeLinkLifecycle.EndReason.Incompatible(BikeLinkFailure.ServiceNotFound))
            return
        }
        val names = listOfNotNull(currentAdvertisedName, currentDeviceName).distinct()
        if (!matchingProfile.accepts(names)) {
            handleLinkEnd(
                deviceId,
                BikeLinkLifecycle.EndReason.Incompatible(
                    BikeLinkFailure.Refused("This ${matchingProfile.name} model is not supported.")
                )
            )
            return
        }
        val serviceChars = matchingService.characteristics.orEmpty()
        val writeChar = serviceChars.firstOrNull { uuidMatches(it.uuid.toString(), matchingProfile.write) }
        val notifyChar = matchingProfile.notify?.let { target ->
            serviceChars.firstOrNull { uuidMatches(it.uuid.toString(), target) }
        }
        val validation = matchingProfile.validate(
            write = writeChar?.let(::mapProperties),
            notify = notifyChar?.let(::mapProperties),
            maximumWriteLength = { maximumWriteLength(it) }
        )
        when (validation) {
            is LinkValidationResult.Err -> {
                handleLinkEnd(deviceId, BikeLinkLifecycle.EndReason.Incompatible(validation.failure))
            }
            is LinkValidationResult.Ok -> {
                activeProfile = matchingProfile
                activeLinkInfo = validation.info
                navChar = writeChar
                statusChar = null
                router = WriteCompletionRouter(mapOf(BluetoothUuid.canonical(matchingProfile.write) to ClusterChannel.NAVIGATION))

                val driver = matchingProfile.driver(names, tvsModel = _selectedTvsModel.value)
                if (matchingProfile.id == ClusterDriverId.TVS_NTORQ && driver == null) {
                    discoveryTimeoutJob?.cancel()
                    _state.value = BikeLinkState.NeedsModel
                    return
                }
                if (driver == null) {
                    handleLinkEnd(
                        deviceId,
                        BikeLinkLifecycle.EndReason.Incompatible(
                            BikeLinkFailure.Refused("No compatible driver for ${matchingProfile.name}.")
                        )
                    )
                    return
                }
                activeDriver = driver
                finishNonBajajSetup(gatt, deviceId, epoch, matchingProfile, driver, validation.info)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun validateBajajServices(
        gatt: BluetoothGatt,
        deviceId: String,
        epoch: Int,
        service: android.bluetooth.BluetoothGattService
    ) {
        val nav = service.getCharacteristic(UUID.fromString(ClusterGATT.NAVIGATION))
        val status = service.getCharacteristic(UUID.fromString(ClusterGATT.GENERAL_STATUS))
        val allCharUuids = service.characteristics?.map { it.uuid.toString() }?.toSet().orEmpty()
        val isColour = ClusterGATT.isColourBajajCluster(allCharUuids)

        val result = ClusterGATT.validate(
            serviceFound = true,
            navigation = nav?.let(::mapProperties),
            status = status?.let(::mapProperties),
            maximumWriteLength = { maximumWriteLength(it) }
        )
        when (result) {
            is LinkValidationResult.Err -> {
                handleLinkEnd(deviceId, BikeLinkLifecycle.EndReason.Incompatible(result.failure))
            }
            is LinkValidationResult.Ok -> {
                if (!lifecycle.validated(deviceId, epoch)) return
                lifecycle.resetRetryBudget()
                connectTimeoutJob?.cancel()
                discoveryTimeoutJob?.cancel()
                sessionTimeoutJob?.cancel()
                activeProfile = ClusterProfile.bajaj
                activeDriver = null
                sessionRunner?.stop()
                sessionRunner = null
                activeLinkInfo = result.info
                navChar = nav
                statusChar = status
                router = WriteCompletionRouter()
                val createdPump = ClusterWritePump(this, clock, result.info).apply {
                    isChannelHeld = { router.holds(it) }
                }
                pump = createdPump
                coordinator.blinksCloseTurns = !isColour
                if (isColour && coordinator.statusProfile == GeneralStatusProfile.LEGACY_55) {
                    coordinator.statusProfile = null
                } else if (!isColour && coordinator.statusProfile == null && !prefs.getBoolean(KEY_STATUS_DISABLED_BY_USER, false)) {
                    coordinator.statusProfile = GeneralStatusProfile.LEGACY_55
                }
                _connectedBike.value = ConnectedBikeInfo(
                    id = deviceId,
                    name = currentDeviceName,
                    rssi = currentRssi,
                    profile = ClusterProfile.bajaj,
                    isColourBajaj = isColour,
                    modelName = if (isColour) "Colour Bajaj" else "One-colour Bajaj"
                )
                onRefreshPhoneStatus()
                coordinator.linkReady(createdPump)
                _state.value = BikeLinkState.Ready(result.info)
                gattQueue.enqueue(
                    GattOperationQueue.GattOp.ReadRemoteRssi { rssiReader(gatt) }
                )
                scheduleNextTick()
            }
        }
    }

    private fun finishNonBajajSetup(
        gatt: BluetoothGatt,
        deviceId: String,
        epoch: Int,
        profile: ClusterProfile,
        driver: ClusterDriver,
        info: ClusterLinkInfo
    ) {
        pendingSetupJob?.cancel()
        pendingSetupJob = null
        if (profile.id == ClusterDriverId.HONDA) {
            val keyGen = hondaKeyStore.currentGeneration(deviceId)
            pendingSetupJob = scope.launch {
                val savedKey = withContext(ioDispatcher) { hondaKeyStore.load(deviceId) }
                pendingSetupJob = null
                if (!lifecycle.owns(deviceId, epoch) || gatt !== this@AndroidBleLink.gatt) return@launch
                beginNonBajajOpening(gatt, deviceId, epoch, profile, driver, info, savedKey, hondaKeyGeneration = keyGen)
            }
            return
        }
        beginNonBajajOpening(gatt, deviceId, epoch, profile, driver, info, savedKey = null, hondaKeyGeneration = null)
    }

    private fun beginNonBajajOpening(
        gatt: BluetoothGatt,
        deviceId: String,
        epoch: Int,
        profile: ClusterProfile,
        driver: ClusterDriver,
        info: ClusterLinkInfo,
        savedKey: ByteArray?,
        hondaKeyGeneration: Long?
    ) {
        val session = driver.session(savedKey)
        sessionRunner?.stop()
        sessionRunner = null

        when (profile.opening(hasSession = session != null)) {
            ClusterOpening.SESSION -> {
                discoveryTimeoutJob?.cancel()
                startSessionTimeout(deviceId, epoch)
                val port = object : ClusterSessionRunner.Port {
                    override fun characteristicProperties(uuid: String): CharacteristicProperties? =
                        findCharacteristic(uuid)?.let(::mapProperties)

                    override fun enableNotify(uuid: String): Boolean =
                        this@AndroidBleLink.enableNotify(gatt, uuid)

                    @SuppressLint("MissingPermission")
                    override fun read(uuid: String): Boolean {
                        val ch = findCharacteristic(uuid) ?: return false
                        return gattQueue.enqueue(
                            GattOperationQueue.GattOp.ReadCharacteristic(
                                uuid = BluetoothUuid.canonical(uuid),
                                isSession = true,
                                start = { runCatching { gatt.readCharacteristic(ch) }.getOrDefault(false) }
                            )
                        )
                    }

                    override fun write(bytes: ByteArray, uuid: String, mode: WriteMode): Boolean {
                        val ch = findCharacteristic(uuid) ?: return false
                        val payload = bytes.copyOf()
                        val type = if (mode == WriteMode.WITH_RESPONSE) {
                            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                        } else {
                            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                        }
                        return gattQueue.enqueue(
                            GattOperationQueue.GattOp.WriteCharacteristic(
                                uuid = BluetoothUuid.canonical(uuid),
                                channel = null,
                                mode = mode,
                                source = GattOperationQueue.WriteSource.SESSION,
                                start = { dispatchWrite(gatt, ch, payload, type) }
                            )
                        )
                    }
                }
                val runner = ClusterSessionRunner(
                    scope = scope,
                    port = port,
                    onReady = {
                        if (lifecycle.owns(deviceId, epoch)) {
                            markNonBajajReady(gatt, deviceId, epoch, profile, driver, info)
                        }
                    },
                    onRemember = { key ->
                        val copy = key.copyOf()
                        scope.launch(ioDispatcher) {
                            hondaKeyStore.save(deviceId, copy, expectedGeneration = hondaKeyGeneration)
                        }
                    },
                    onButton = { event -> onDashboardButton?.invoke(event) },
                    onIncompatible = { failure ->
                        if (lifecycle.owns(deviceId, epoch)) {
                            handleLinkEnd(deviceId, BikeLinkLifecycle.EndReason.Incompatible(failure))
                        }
                    },
                    onInterrupted = {
                        if (lifecycle.owns(deviceId, epoch)) {
                            handleLinkEnd(deviceId, BikeLinkLifecycle.EndReason.Interrupted)
                        }
                    }
                )
                sessionRunner = runner
                runner.start(session!!)
            }
            ClusterOpening.LISTEN -> {
                val notifyUuid = profile.notify
                if (notifyUuid != null) {
                    pendingListen = Triple(deviceId, epoch, BluetoothUuid.canonical(notifyUuid))
                    if (!enableNotify(gatt, notifyUuid)) {
                        pendingListen = null
                        handleLinkEnd(deviceId, BikeLinkLifecycle.EndReason.Interrupted)
                    }
                } else {
                    markNonBajajReady(gatt, deviceId, epoch, profile, driver, info)
                }
            }
            ClusterOpening.POD_CODE -> {
                discoveryTimeoutJob?.cancel()
                startSessionTimeout(deviceId, epoch)
                startTripperFlow(gatt, deviceId, epoch, profile, driver, info)
            }
            ClusterOpening.UNDEFINED -> {
                handleLinkEnd(
                    deviceId,
                    BikeLinkLifecycle.EndReason.Incompatible(BikeLinkFailure.Refused("Unsupported opening for ${profile.name}."))
                )
            }
        }
    }

    private fun ensureTripperServer(
        gatt: BluetoothGatt,
        deviceId: String,
        epoch: Int,
        profile: ClusterProfile,
        driver: ClusterDriver,
        info: ClusterLinkInfo
    ): Boolean {
        val owner = deviceId to epoch
        if (tripperServer?.isOpen == true && tripperServerOwner == owner) return true
        tripperServer?.close()
        tripperServer = null
        tripperServerOwner = null
        val created = tripperServerFactory(
            context,
            { bytes ->
                scope.launch {
                    if (!lifecycle.owns(deviceId, epoch)) return@launch
                    val hs = tripperHandshake ?: return@launch
                    val clk = ClusterClock.fromEpochMs(clock.wallNowMs, TimeZone.getDefault())
                    val replies = hs.received(bytes, clk)
                    when (val s = hs.step) {
                        is TripperHandshake.Step.NeedsPin -> {
                            tripperPinTimeoutJob?.cancel()
                            tripperPinTimeoutJob = null
                            _state.value = BikeLinkState.NeedsCode(s.wasWrong)
                        }
                        TripperHandshake.Step.CheckingPin -> _state.value = BikeLinkState.CheckingCode
                        TripperHandshake.Step.Done -> {
                            tripperPinTimeoutJob?.cancel()
                            tripperPinTimeoutJob = null
                            tripperKeepaliveJob?.cancel()
                            tripperKeepaliveJob = null
                            tripperServer?.close()
                            tripperServer = null
                            tripperServerOwner = null
                            if (replies.any { !writeRawToNav(it) }) return@launch
                            setKnowsThisPhone(deviceId, true)
                            prefs.edit { putBoolean(tripperPairedKey(deviceId), true) }
                            markNonBajajReady(gatt, deviceId, epoch, profile, driver, info)
                            return@launch
                        }
                    }
                    replies.forEach { writeRawToNav(it) }
                }
            },
            {
                scope.launch {
                    if (lifecycle.owns(deviceId, epoch)) {
                        handleLinkEnd(deviceId, BikeLinkLifecycle.EndReason.Interrupted)
                    }
                }
            }
        )
        return if (created.open()) {
            tripperServer = created
            tripperServerOwner = owner
            true
        } else {
            false
        }
    }

    private fun startTripperKeepalive(deviceId: String, epoch: Int) {
        tripperKeepaliveJob?.cancel()
        tripperKeepaliveJob = scope.launch {
            repeat(45) {
                if (!lifecycle.owns(deviceId, epoch)) return@launch
                if (_state.value !is BikeLinkState.NeedsCode && _state.value != BikeLinkState.CheckingCode) {
                    return@launch
                }
                delay(2.seconds)
                if (!lifecycle.owns(deviceId, epoch)) return@launch
                if (_state.value is BikeLinkState.NeedsCode || _state.value == BikeLinkState.CheckingCode) {
                    writeRawToNav(TripperHandshake.keepOpen)
                }
            }
        }
    }

    private fun startTripperFlow(
        gatt: BluetoothGatt,
        deviceId: String,
        epoch: Int,
        profile: ClusterProfile,
        driver: ClusterDriver,
        info: ClusterLinkInfo
    ) {
        tripperServer?.close()
        tripperServer = null
        tripperServerOwner = null
        tripperKeepaliveJob?.cancel()
        tripperPinTimeoutJob?.cancel()
        val paired = knowsThisPhone(deviceId) || prefs.getBoolean(tripperPairedKey(deviceId), false)
        if (!paired) {
            if (!ensureTripperServer(gatt, deviceId, epoch, profile, driver, info)) {
                handleLinkEnd(deviceId, BikeLinkLifecycle.EndReason.Interrupted)
                return
            }
        }
        val clk = ClusterClock.fromEpochMs(clock.wallNowMs, TimeZone.getDefault())
        val (hs, initial) = TripperHandshake.begin(paired = paired, clock = clk)
        tripperHandshake = hs
        if (initial.any { !writeRawToNav(it) }) return
        if (paired) {
            markNonBajajReady(gatt, deviceId, epoch, profile, driver, info)
        } else {
            _state.value = BikeLinkState.NeedsCode(wasWrong = false)
            startTripperKeepalive(deviceId, epoch)
        }
    }

    @SuppressLint("MissingPermission")
    private fun markNonBajajReady(
        gatt: BluetoothGatt,
        deviceId: String,
        epoch: Int,
        profile: ClusterProfile,
        driver: ClusterDriver,
        info: ClusterLinkInfo
    ) {
        if (!lifecycle.validated(deviceId, epoch)) return
        lifecycle.resetRetryBudget()
        connectTimeoutJob?.cancel()
        discoveryTimeoutJob?.cancel()
        sessionTimeoutJob?.cancel()
        tripperKeepaliveJob?.cancel()
        tripperKeepaliveJob = null
        tripperPinTimeoutJob?.cancel()
        tripperPinTimeoutJob = null
        tripperServer?.close()
        tripperServer = null
        val createdPump = ClusterWritePump(
            transport = this,
            clock = clock,
            link = info,
            clearPackets = driver.clear,
            numbered = { bytes, count -> driver.numbered(bytes, count) }
        ).apply {
            isChannelHeld = { router.holds(it) }
        }
        pump = createdPump
        val modelName = when (profile.id) {
            ClusterDriverId.SUZUKI_CONNECT -> (driver as? SuzukiDriver)?.model?.name
            ClusterDriverId.TVS_NTORQ -> _selectedTvsModel.value?.displayName
            else -> null
        }
        _connectedBike.value = ConnectedBikeInfo(
            id = deviceId,
            name = currentDeviceName,
            rssi = currentRssi,
            profile = profile,
            isColourBajaj = false,
            modelName = modelName
        )
        val clk = ClusterClock.fromEpochMs(clock.wallNowMs, TimeZone.getDefault())
        val firstTime = !knowsThisPhone(deviceId)
        val greeting = driver.greeting(firstTime = firstTime, clk)
        pendingGreetingPackets.clear()
        inFlightIsGreeting = false
        if (info.navigationWriteMode == WriteMode.WITH_RESPONSE && greeting.isNotEmpty()) {
            greeting.forEach { pendingGreetingPackets.addLast(it.copyOf()) }
        } else {
            setKnowsThisPhone(deviceId, true)
        }
        coordinator.linkReady(createdPump, driver = driver, greeting = greeting)
        _state.value = BikeLinkState.Ready(info)
        gattQueue.enqueue(
            GattOperationQueue.GattOp.ReadRemoteRssi { rssiReader(gatt) }
        )
        scheduleNextTick()
    }

    @SuppressLint("MissingPermission")
    private fun enableNotify(gatt: BluetoothGatt, uuid: String): Boolean {
        val ch = findCharacteristic(uuid) ?: return false
        if (!notificationSetter(gatt, ch, true)) return false
        val cccd = ch.getDescriptor(UUID.fromString(CCCD_UUID)) ?: return false
        val value = if ((ch.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0) {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        } else {
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        }
        return gattQueue.enqueue(
            GattOperationQueue.GattOp.WriteDescriptor(BluetoothUuid.canonical(uuid)) {
                descriptorWriter(gatt, cccd, value)
            }
        )
    }

    private fun findCharacteristic(uuid: String): BluetoothGattCharacteristic? {
        val target = BluetoothUuid.canonical(uuid)
        charCache[target]?.let { return it }
        return charCache.entries.firstOrNull { BluetoothUuid.matches(it.key, target) }?.value
    }

    private fun uuidMatches(full: String, shortOrFull: String): Boolean =
        BluetoothUuid.matches(full, shortOrFull)

    private var handlingLinkEnd = false

    private fun handleLinkEnd(deviceId: String, reason: BikeLinkLifecycle.EndReason) {
        if (handlingLinkEnd) return
        handlingLinkEnd = true
        try {
            connectTimeoutJob?.cancel()
            val wasForget = forgetPendingInRelease
            releaseCancelToken += 1L
            releasingLink = false
            forgetPendingInRelease = false
            teardownLink()
            if (disconnectRequestedByUser) {
                lifecycle.forget()
                if (wasForget) coordinator.forgetDriver()
                _state.value = BikeLinkState.Idle
                return
            }
            val unavail = unavailabilityReason()
            if (unavail == BluetoothUnavailableReason.POWERED_OFF ||
                unavail == BluetoothUnavailableReason.UNAUTHORIZED
            ) {
                lifecycle.retire()
                _state.value = BikeLinkState.Unavailable(unavail)
                return
            }
            val action = lifecycle.end(deviceId, reason, reconnectPolicy) ?: return
            when (action) {
                is BikeLinkLifecycle.EndAction.Fail -> _state.value = BikeLinkState.Failed(action.failure)
                is BikeLinkLifecycle.EndAction.Retry -> {
                    _state.value = BikeLinkState.Reconnecting(action.attempt)
                    reconnectJob?.cancel()
                    reconnectJob = scope.launch {
                        delay(action.delay)
                        if (!disconnectRequestedByUser) {
                            connect(deviceId)
                        }
                    }
                }
            }
        } finally {
            handlingLinkEnd = false
        }
    }

    private fun startDiscoveryTimeout(deviceId: String, epoch: Int) {
        discoveryTimeoutJob?.cancel()
        discoveryTimeoutJob = scope.launch {
            delay(15.seconds)
            if (lifecycle.owns(deviceId, epoch) && _state.value == BikeLinkState.Discovering) {
                handleLinkEnd(deviceId, BikeLinkLifecycle.EndReason.Interrupted)
            }
        }
    }

    private fun startSessionTimeout(deviceId: String, epoch: Int) {
        sessionTimeoutJob?.cancel()
        sessionTimeoutJob = scope.launch {
            delay(90.seconds)
            if (lifecycle.owns(deviceId, epoch) && !_state.value.isReady) {
                handleLinkEnd(deviceId, BikeLinkLifecycle.EndReason.Interrupted)
            }
        }
    }

    private fun knowsThisPhone(deviceId: String): Boolean =
        prefs.getStringSet(KEY_KNOWN_BIKES, emptySet()).orEmpty().contains(deviceId.uppercase(java.util.Locale.ROOT))

    private fun setKnowsThisPhone(deviceId: String, known: Boolean) {
        val updated = prefs.getStringSet(KEY_KNOWN_BIKES, emptySet()).orEmpty().toMutableSet()
        val key = deviceId.uppercase(java.util.Locale.ROOT)
        if (known) updated.add(key) else updated.remove(key)
        prefs.edit { putStringSet(KEY_KNOWN_BIKES, updated) }
    }

    private fun teardownLink() {
        pendingSetupJob?.cancel()
        pendingSetupJob = null
        discoveryTimeoutJob?.cancel()
        sessionTimeoutJob?.cancel()
        tripperKeepaliveJob?.cancel()
        tripperKeepaliveJob = null
        tripperPinTimeoutJob?.cancel()
        tripperPinTimeoutJob = null
        connectedEpoch = null
        pendingListen = null
        pendingGreetingPackets.clear()
        inFlightIsGreeting = false
        tripperServer?.close()
        tripperServer = null
        tripperServerOwner = null
        tripperHandshake = null
        sessionRunner?.stop()
        sessionRunner = null
        gattQueue.clear()
        coordinator.linkLost()
        router.reset()
        pump = null
        lastPumpAckWriteAt = null
        navChar = null
        statusChar = null
        charCache.clear()
        _gattServices.value = emptyList()
        _connectedBike.value = null
        closeGatt()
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

    private fun scheduleNextTick() {
        if (ticking) return
        tickJob?.cancel()
        val deadline = listOfNotNull(coordinator.nextDeadline, gattQueue.nextDeadline).minOrNull() ?: return
        val waitMs = (deadline - clock.now).inWholeMilliseconds.coerceAtLeast(10L)
        tickJob = scope.launch {
            delay(waitMs)
            ticking = true
            try {
                onRefreshPhoneStatus()
                gattQueue.tick()
                coordinator.tick()
            } finally {
                ticking = false
            }
            scheduleNextTick()
        }
    }

    private fun mapProperties(characteristic: BluetoothGattCharacteristic): CharacteristicProperties {
        val p = characteristic.properties
        var out = CharacteristicProperties.NONE
        if ((p and BluetoothGattCharacteristic.PROPERTY_READ) != 0) out = out or CharacteristicProperties.READ
        if ((p and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0) out = out or CharacteristicProperties.WRITE
        if ((p and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0) out = out or CharacteristicProperties.WRITE_WITHOUT_RESPONSE
        if ((p and (BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_INDICATE)) != 0) {
            out = out or CharacteristicProperties.NOTIFY
        }
        return out
    }

    companion object {
        private const val KEY_BIKE_ID = "bike_id"
        private const val KEY_BIKE_NAME = "bike_name"
        private const val KEY_TVS_MODEL = "tvs_model"
        private const val KEY_KNOWN_BIKES = "bikes_that_know_this_phone"
        private const val CCCD_UUID = "00002902-0000-1000-8000-00805F9B34FB"
        const val KEY_STATUS_DISABLED_BY_USER = "status_disabled_by_user"
        private const val MAX_DISCOVERED_BIKES = 150
        private fun tripperPairedKey(id: String) = "tripper_paired_${id.uppercase()}"
    }
}
