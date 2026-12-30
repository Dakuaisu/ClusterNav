package com.clusternav.android.ble

import com.clusternav.core.domain.BikeLinkState
import com.clusternav.core.domain.ClusterGATT
import com.clusternav.core.domain.ClusterLinkInfo
import com.clusternav.core.domain.RideClock
import com.clusternav.core.domain.WriteMode
import com.clusternav.core.drivers.ClusterProfile
import com.clusternav.core.drivers.TVSModel
import com.clusternav.core.input.HandlebarEvent
import com.clusternav.core.link.ClusterChannel
import com.clusternav.core.link.ClusterWritePump
import com.clusternav.core.link.ClusterWriteTransport
import com.clusternav.core.protocol.TbtFrameSummary
import com.clusternav.core.session.SessionCoordinator
import com.clusternav.core.setup.DashboardReport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

class ScriptedBikeTransport(
    private val clock: RideClock,
    private val coordinator: SessionCoordinator,
    private val maxWriteLength: Int = 185,
    private val navWriteMode: WriteMode = WriteMode.WITH_RESPONSE,
    private val statusWriteMode: WriteMode? = WriteMode.WITHOUT_RESPONSE,
    private val autoAcknowledge: Boolean = true,
    private val isColourBajaj: Boolean = false
) : BikeLinkController, ClusterWriteTransport {

    private val _state = MutableStateFlow<BikeLinkState>(BikeLinkState.Idle)
    override val state: StateFlow<BikeLinkState> = _state.asStateFlow()

    private val _discovered = MutableStateFlow<List<DiscoveredBike>>(emptyList())
    override val discovered: StateFlow<List<DiscoveredBike>> = _discovered.asStateFlow()

    private val _connectedBike = MutableStateFlow<ConnectedBikeInfo?>(null)
    override val connectedBike: StateFlow<ConnectedBikeInfo?> = _connectedBike.asStateFlow()

    private val _rememberedBikeId = MutableStateFlow<String?>(null)
    override val rememberedBikeId: StateFlow<String?> = _rememberedBikeId.asStateFlow()

    private val _rememberedBikeName = MutableStateFlow<String?>(null)
    override val rememberedBikeName: StateFlow<String?> = _rememberedBikeName.asStateFlow()

    private val _recentFrames = MutableStateFlow<List<SentFrameRecord>>(emptyList())
    override val recentFrames: StateFlow<List<SentFrameRecord>> = _recentFrames.asStateFlow()

    private val _gattServices = MutableStateFlow<List<GattServiceInfo>>(emptyList())
    override val gattServices: StateFlow<List<GattServiceInfo>> = _gattServices.asStateFlow()

    private val _selectedTvsModel = MutableStateFlow<TVSModel?>(null)
    override val selectedTvsModel: StateFlow<TVSModel?> = _selectedTvsModel.asStateFlow()

    override var onConsoleEvent: ((ConsoleLinkEvent) -> Unit)? = null
    override var onDashboardButton: ((HandlebarEvent) -> Unit)? = null
    override var onLinkActivity: (() -> Unit)? = null
    override var onBikeForgotten: ((String) -> Unit)? = null

    val writtenPackets = mutableListOf<Pair<ClusterChannel, ByteArray>>()
    private val frameIds = AtomicLong(0)
    private var pump: ClusterWritePump? = null
    private var rememberedId: String? = null
    private var availableBikes: List<DiscoveredBike> = listOf(
        DiscoveredBike(
            id = "00:00:00:00:00:01",
            name = "Pulsar N250 (Scripted)",
            rssi = -54,
            serviceUuids = setOf(ClusterGATT.SERVICE),
            guessedProfile = ClusterProfile.bajaj
        )
    )

    override var canSendWriteWithoutResponse: Boolean = true

    override fun maximumWriteLength(mode: WriteMode): Int = maxWriteLength

    override fun write(bytes: ByteArray, channel: ClusterChannel, mode: WriteMode): Boolean {
        if (mode == WriteMode.WITHOUT_RESPONSE && !canSendWriteWithoutResponse) return false
        val copy = bytes.copyOf()
        writtenPackets.add(channel to copy)
        val record = SentFrameRecord(
            id = frameIds.incrementAndGet(),
            timestampMs = clock.wallNowMs,
            channel = channel,
            bytes = copy,
            summary = if (channel == ClusterChannel.NAVIGATION) TbtFrameSummary.decode(copy) else null
        )
        _recentFrames.value = (listOf(record) + _recentFrames.value).take(40)
        if (autoAcknowledge && mode == WriteMode.WITH_RESPONSE) {
            pump?.didCompleteWrite(channel, true)
        }
        onLinkActivity?.invoke()
        return true
    }

    fun acknowledge(channel: ClusterChannel, success: Boolean) {
        pump?.didCompleteWrite(channel, success)
        onLinkActivity?.invoke()
    }

    fun seedBikes(bikes: List<DiscoveredBike>) {
        availableBikes = bikes
    }

    override fun refreshAvailability() = Unit

    override fun startScan() {
        _state.value = BikeLinkState.Scanning
        _discovered.value = availableBikes
    }

    override fun stopScan() {
        if (_state.value == BikeLinkState.Scanning) {
            _state.value = BikeLinkState.Idle
        }
    }

    override fun connect(deviceId: String) {
        val bike = availableBikes.firstOrNull { it.id == deviceId } ?: return
        rememberedId = bike.id
        _rememberedBikeId.value = bike.id
        _rememberedBikeName.value = bike.name
        val info = ClusterLinkInfo(navWriteMode, statusWriteMode, maxWriteLength)
        val createdPump = ClusterWritePump(this, clock, info)
        pump = createdPump
        _connectedBike.value = ConnectedBikeInfo(bike.id, bike.name, bike.rssi, bike.guessedProfile, isColourBajaj)
        _state.value = BikeLinkState.Ready(info)
        coordinator.blinksCloseTurns = !isColourBajaj
        coordinator.linkReady(createdPump)
        onLinkActivity?.invoke()
    }

    override fun reconnectRemembered() {
        rememberedId?.let { connect(it) }
    }

    override fun disconnect() {
        coordinator.clearForLinkRelease {
            coordinator.linkLost()
            pump = null
            _connectedBike.value = null
            _state.value = BikeLinkState.Idle
            onLinkActivity?.invoke()
        }
    }

    fun dropLinkImmediately() {
        coordinator.linkLost()
        pump = null
        _connectedBike.value = null
        _state.value = BikeLinkState.Idle
        onLinkActivity?.invoke()
    }

    override fun forgetBike() {
        val old = rememberedId
        disconnect()
        rememberedId = null
        _rememberedBikeId.value = null
        _rememberedBikeName.value = null
        _selectedTvsModel.value = null
        old?.let { onBikeForgotten?.invoke(it) }
    }

    override fun clearRecentFrames() {
        _recentFrames.value = emptyList()
        writtenPackets.clear()
    }

    override fun selectTvsModel(model: TVSModel) {
        _selectedTvsModel.value = model
    }

    override fun submitPairingCode(digits: String) = Unit

    override fun requestPairingCodeAgain() = Unit

    override fun exploreGatt() {
        onConsoleEvent?.invoke(ConsoleLinkEvent.Explored(_gattServices.value))
    }

    override fun rawRead(uuid: String): String? {
        if (!_state.value.isReady) return "Bike not connected."
        onConsoleEvent?.invoke(ConsoleLinkEvent.Read(uuid, ByteArray(0), null))
        return null
    }

    override fun rawWrite(bytes: ByteArray, uuid: String, withResponse: Boolean): String? {
        if (!_state.value.isReady) return "Bike not connected."
        if (DashboardReport.isBlockedFirmwareUuid(uuid, null)) return "Firmware-update channel is blocked."
        if (withResponse) {
            onConsoleEvent?.invoke(ConsoleLinkEvent.Wrote(uuid, null))
        } else {
            onConsoleEvent?.invoke(ConsoleLinkEvent.Submitted(uuid))
        }
        return null
    }
}
