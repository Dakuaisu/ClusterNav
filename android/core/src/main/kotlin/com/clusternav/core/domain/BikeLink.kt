package com.clusternav.core.domain

import com.clusternav.core.protocol.GeneralStatusProfile
import com.clusternav.core.protocol.TbtFrame
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

sealed class BikeLinkState {
    data class Unavailable(val reason: BluetoothUnavailableReason) : BikeLinkState()
    data object Idle : BikeLinkState()
    data object Scanning : BikeLinkState()
    data object Connecting : BikeLinkState()
    data object Discovering : BikeLinkState()
    data class NeedsCode(val wasWrong: Boolean) : BikeLinkState()
    data object CheckingCode : BikeLinkState()
    data object NeedsModel : BikeLinkState()
    data class Ready(val info: ClusterLinkInfo) : BikeLinkState()
    data class Reconnecting(val attempt: Int) : BikeLinkState()
    data class Failed(val failure: BikeLinkFailure) : BikeLinkState()

    val isReady: Boolean
        get() = this is Ready
}

enum class BluetoothUnavailableReason {
    POWERED_OFF,
    UNAUTHORIZED,
    UNSUPPORTED,
    RESETTING
}

sealed class BikeLinkFailure : Exception() {
    data object ServiceNotFound : BikeLinkFailure()
    data class CharacteristicNotFound(val uuid: String) : BikeLinkFailure()
    data class CharacteristicNotWritable(val uuid: String) : BikeLinkFailure()
    data class WriteLengthTooSmall(val required: Int, val available: Int) : BikeLinkFailure()
    data object ConnectTimeout : BikeLinkFailure()
    data class Refused(val reason: String) : BikeLinkFailure()
    data class GaveUp(val attempts: Int) : BikeLinkFailure()
}

enum class WriteMode {
    WITH_RESPONSE,
    WITHOUT_RESPONSE
}

data class ClusterLinkInfo(
    val navigationWriteMode: WriteMode,
    val statusWriteMode: WriteMode?,
    val maximumWriteLength: Int
)

@JvmInline
value class CharacteristicProperties(val rawValue: Int) {
    operator fun contains(other: CharacteristicProperties): Boolean =
        (rawValue and other.rawValue) == other.rawValue

    infix fun or(other: CharacteristicProperties): CharacteristicProperties =
        CharacteristicProperties(rawValue or other.rawValue)

    val preferredWriteMode: WriteMode?
        get() = when {
            WRITE in this -> WriteMode.WITH_RESPONSE
            WRITE_WITHOUT_RESPONSE in this -> WriteMode.WITHOUT_RESPONSE
            else -> null
        }

    companion object {
        val NONE = CharacteristicProperties(0)
        val READ = CharacteristicProperties(1 shl 0)
        val WRITE = CharacteristicProperties(1 shl 1)
        val WRITE_WITHOUT_RESPONSE = CharacteristicProperties(1 shl 2)
        val NOTIFY = CharacteristicProperties(1 shl 3)
    }
}

sealed class LinkValidationResult {
    data class Ok(val info: ClusterLinkInfo) : LinkValidationResult()
    data class Err(val failure: BikeLinkFailure) : LinkValidationResult()
}

object ClusterGATT {
    const val SERVICE = "0010676E-6972-6565-6E69-676E4543544F"
    const val NAVIGATION = "0110676E-6972-6565-6E69-676E4543544F"
    const val GENERAL_STATUS = "0210676E-6972-6565-6E69-676E4543544F"
    const val PLAYLIST = "0510676E-6972-6565-6E69-676E4543544F"
    const val FAVOURITES = "0910676E-6972-6565-6E69-676E4543544F"
    const val CONTROL = "0A10676E-6972-6565-6E69-676E4543544F"
    const val RECENT_CALLS = "0B10676E-6972-6565-6E69-676E4543544F"

    fun validate(
        serviceFound: Boolean,
        navigation: CharacteristicProperties?,
        status: CharacteristicProperties?,
        maximumWriteLength: (WriteMode) -> Int
    ): LinkValidationResult {
        if (!serviceFound) return LinkValidationResult.Err(BikeLinkFailure.ServiceNotFound)
        if (navigation == null) {
            return LinkValidationResult.Err(BikeLinkFailure.CharacteristicNotFound(NAVIGATION))
        }
        val navMode = navigation.preferredWriteMode
            ?: return LinkValidationResult.Err(BikeLinkFailure.CharacteristicNotWritable(NAVIGATION))
        val available = maximumWriteLength(navMode)
        if (available < TbtFrame.LENGTH) {
            return LinkValidationResult.Err(
                BikeLinkFailure.WriteLengthTooSmall(TbtFrame.LENGTH, available)
            )
        }
        val statusMode = status?.preferredWriteMode?.takeIf {
            maximumWriteLength(it) >= GeneralStatusProfile.LEGACY_55.length
        }
        return LinkValidationResult.Ok(
            ClusterLinkInfo(
                navigationWriteMode = navMode,
                statusWriteMode = statusMode,
                maximumWriteLength = available
            )
        )
    }

    // Only favourites (0910) and recent calls (0B10) indicate a colour Bajaj cluster;
    // mono N160 also exposes playlist (0510).
    fun isColourBajajCluster(characteristicUuids: Set<String>): Boolean {
        val upper = characteristicUuids.map { BluetoothUuid.canonical(it) }.toSet()
        return FAVOURITES in upper || RECENT_CALLS in upper
    }
}

enum class ClusterOpening {
    SESSION,
    LISTEN,
    POD_CODE,
    UNDEFINED
}

data class ReconnectPolicy(
    val step: Duration = 1.seconds,
    val cap: Duration = 5.seconds,
    val maxAttempts: Int = 300
) {
    fun delayBeforeAttempt(attempt: Int): Duration? {
        if (attempt < 1 || attempt > maxAttempts) return null
        val candidate = step * attempt
        return if (candidate < cap) candidate else cap
    }
}
