package com.clusternav.android.ble

import com.clusternav.core.domain.BikeLinkState
import com.clusternav.core.domain.CharacteristicProperties
import com.clusternav.core.domain.WriteMode
import com.clusternav.core.drivers.ClusterProfile
import com.clusternav.core.drivers.TVSModel
import com.clusternav.core.input.HandlebarEvent
import com.clusternav.core.link.ClusterChannel
import com.clusternav.core.link.ClusterWriteEvent
import com.clusternav.core.protocol.TbtFrameSummary
import kotlinx.coroutines.flow.StateFlow

data class GattCharacteristicInfo(
    val id: String,
    val serviceId: String,
    val properties: CharacteristicProperties
)

data class GattServiceInfo(
    val id: String,
    val characteristics: List<GattCharacteristicInfo>
)

sealed class ConsoleLinkEvent {
    data class Wrote(val channel: String, val error: String?) : ConsoleLinkEvent()
    data class Submitted(val channel: String) : ConsoleLinkEvent()
    data class Read(val channel: String, val bytes: ByteArray?, val error: String?) : ConsoleLinkEvent()
    data class Explored(val services: List<GattServiceInfo>) : ConsoleLinkEvent()
}

data class DiscoveredBike(
    val id: String,
    val name: String,
    val rssi: Int,
    val serviceUuids: Set<String> = emptySet(),
    val guessedProfile: ClusterProfile = ClusterProfile.bajaj
)

data class SentFrameRecord(
    val id: Long,
    val timestampMs: Long,
    val channel: ClusterChannel,
    val bytes: ByteArray,
    val summary: TbtFrameSummary?
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SentFrameRecord) return false
        return id == other.id &&
            timestampMs == other.timestampMs &&
            channel == other.channel &&
            bytes.contentEquals(other.bytes) &&
            summary == other.summary
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + timestampMs.hashCode()
        result = 31 * result + channel.hashCode()
        result = 31 * result + bytes.contentHashCode()
        result = 31 * result + (summary?.hashCode() ?: 0)
        return result
    }
}

data class ConnectedBikeInfo(
    val id: String,
    val name: String,
    val rssi: Int?,
    val profile: ClusterProfile,
    val isColourBajaj: Boolean = false,
    val modelName: String? = null
)

interface BikeLinkController {
    val state: StateFlow<BikeLinkState>
    val discovered: StateFlow<List<DiscoveredBike>>
    val connectedBike: StateFlow<ConnectedBikeInfo?>
    val rememberedBikeId: StateFlow<String?>
    val rememberedBikeName: StateFlow<String?>
    val recentFrames: StateFlow<List<SentFrameRecord>>
    val gattServices: StateFlow<List<GattServiceInfo>>
    val selectedTvsModel: StateFlow<TVSModel?>
    var onConsoleEvent: ((ConsoleLinkEvent) -> Unit)?
    var onDashboardButton: ((HandlebarEvent) -> Unit)?
    var onLinkActivity: (() -> Unit)?
    var onWriteEvent: ((ClusterWriteEvent) -> Unit)?
        get() = null
        set(_) {}
    var onWriteAnswered: ((Int) -> Unit)?
        get() = null
        set(_) {}
    var onBikeForgotten: ((String) -> Unit)?
        get() = null
        set(_) {}

    fun refreshAvailability()
    fun startScan()
    fun stopScan()
    fun connect(deviceId: String)
    fun reconnectRemembered()
    fun connectRemembered(automatically: Boolean = true) {
        reconnectRemembered()
    }
    fun disconnect()
    fun forgetBike()
    fun clearRecentFrames()
    fun selectTvsModel(model: TVSModel)
    fun submitPairingCode(digits: String)
    fun requestPairingCodeAgain()
    fun exploreGatt()
    fun rawRead(uuid: String): String?
    fun rawWrite(bytes: ByteArray, uuid: String, withResponse: Boolean): String?
}

interface GattWriteCallback {
    fun onCharacteristicWrite(uuid: String, success: Boolean)
}

fun writeModeLabel(mode: WriteMode): String = when (mode) {
    WriteMode.WITH_RESPONSE -> "Acknowledged"
    WriteMode.WITHOUT_RESPONSE -> "Without response"
}
