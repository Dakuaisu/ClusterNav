package com.clusternav.core.drivers

import com.clusternav.core.domain.BikeLinkFailure
import com.clusternav.core.domain.CharacteristicProperties
import com.clusternav.core.domain.ClusterGATT
import com.clusternav.core.domain.ClusterLinkInfo
import com.clusternav.core.domain.ClusterOpening
import com.clusternav.core.domain.LinkValidationResult
import com.clusternav.core.domain.WriteMode
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.protocol.RoundaboutDirection
import com.clusternav.core.protocol.TbtFrame
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.time.Duration

@Serializable
enum class ClusterDriverId(val raw: String) {
    @SerialName("bajaj_otc") BAJAJ_OTC("bajaj_otc"),
    @SerialName("suzuki_connect") SUZUKI_CONNECT("suzuki_connect"),
    @SerialName("tvs_ntorq") TVS_NTORQ("tvs_ntorq"),
    @SerialName("re_tripper_pod") TRIPPER_POD("re_tripper_pod"),
    @SerialName("kawasaki_ble5") KAWASAKI("kawasaki_ble5"),
    @SerialName("hero_xpulse_210") HERO_XPULSE("hero_xpulse_210"),
    @SerialName("honda_roadsync") HONDA("honda_roadsync"),
    @SerialName("mv_agusta") MV_AGUSTA("mv_agusta"),
    @SerialName("open_hud") OPEN_HUD("open_hud")
}

data class ClusterGuidance(
    val phase: Phase = Phase.TURN,
    val maneuver: Maneuver,
    val roundaboutExit: Int? = null,
    val roundaboutDirection: RoundaboutDirection? = null,
    val stepMetres: Int,
    val remainingMetres: Int,
    val remainingMinutes: Int,
    val arrivalHour24: Int,
    val arrivalMinute: Int,
    val roadText: String? = null,
    val bend: Bend? = null,
    val groupNeedsHelp: Boolean = false
) {
    enum class Phase { TURN, REROUTING, ARRIVED }
    data class Bend(val isLeft: Boolean, val isHairpin: Boolean)
}

data class ClusterDisplay(
    val name: String,
    val opening: List<ByteArray> = emptyList(),
    val words: List<ByteArray> = emptyList(),
    val packets: List<ByteArray>
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ClusterDisplay) return false
        return name == other.name &&
            bytesListEquals(opening, other.opening) &&
            bytesListEquals(words, other.words) &&
            bytesListEquals(packets, other.packets)
    }

    override fun hashCode(): Int {
        var result = name.hashCode()
        result = 31 * result + bytesListHash(opening)
        result = 31 * result + bytesListHash(words)
        result = 31 * result + bytesListHash(packets)
        return result
    }
}

private fun bytesListEquals(a: List<ByteArray>, b: List<ByteArray>): Boolean {
    if (a.size != b.size) return false
    for (i in a.indices) if (!a[i].contentEquals(b[i])) return false
    return true
}

private fun bytesListHash(list: List<ByteArray>): Int {
    var result = 1
    for (bytes in list) result = 31 * result + bytes.contentHashCode()
    return result
}

data class ClusterClock(
    val hour24: Int,
    val minute: Int,
    val second: Int,
    val day: Int = 1,
    val month: Int = 1,
    val year: Int = 2026
) {
    val clampedHour24: Int = hour24.coerceIn(0, 23)
    val clampedMinute: Int = minute.coerceIn(0, 59)
    val clampedSecond: Int = second.coerceIn(0, 59)
    val clampedDay: Int = day.coerceIn(1, 31)
    val clampedMonth: Int = month.coerceIn(1, 12)
    val clampedYear: Int = year.coerceIn(0, 9999)

    val hour12: Int
        get() = if (clampedHour24 % 12 == 0) 12 else clampedHour24 % 12
    val isPM: Boolean
        get() = clampedHour24 >= 12

    companion object {
        fun fromEpochMs(epochMs: Long, timeZone: TimeZone): ClusterClock {
            val cal = Calendar.getInstance(timeZone)
            cal.timeInMillis = epochMs
            return ClusterClock(
                hour24 = cal.get(Calendar.HOUR_OF_DAY),
                minute = cal.get(Calendar.MINUTE),
                second = cal.get(Calendar.SECOND),
                day = cal.get(Calendar.DAY_OF_MONTH),
                month = cal.get(Calendar.MONTH) + 1,
                year = cal.get(Calendar.YEAR)
            )
        }
    }
}

@Serializable
enum class TVSModel(val displayName: String) {
    NTORQ("Ntorq 125"),
    JUPITER("Jupiter 125"),
    RAIDER("Raider 125"),
    APACHE_160("Apache RTR 160 2V (2025 on)")
}

data class ClusterProfile(
    val id: ClusterDriverId,
    val name: String,
    val isExperimental: Boolean,
    val service: String,
    val write: String,
    val notify: String?,
    val minimumWriteLength: Int,
    val answersOnPhone: Boolean,
    val otherServices: List<String> = emptyList(),
    val reportsButtons: Boolean = false
) {
    fun validate(
        write: CharacteristicProperties?,
        notify: CharacteristicProperties?,
        maximumWriteLength: (WriteMode) -> Int
    ): LinkValidationResult {
        if (write == null) return LinkValidationResult.Err(BikeLinkFailure.CharacteristicNotFound(this.write))
        val mode = write.preferredWriteMode
            ?: return LinkValidationResult.Err(BikeLinkFailure.CharacteristicNotWritable(this.write))
        val wantedNotify = this.notify
        if (wantedNotify != null && (notify == null || CharacteristicProperties.NOTIFY !in notify)) {
            return LinkValidationResult.Err(BikeLinkFailure.CharacteristicNotFound(wantedNotify))
        }
        val available = maximumWriteLength(mode)
        if (available < minimumWriteLength) {
            return LinkValidationResult.Err(BikeLinkFailure.WriteLengthTooSmall(minimumWriteLength, available))
        }
        return LinkValidationResult.Ok(
            ClusterLinkInfo(
                navigationWriteMode = mode,
                statusWriteMode = null,
                maximumWriteLength = available
            )
        )
    }

    fun opening(hasSession: Boolean): ClusterOpening = when {
        hasSession -> ClusterOpening.SESSION
        notify != null -> ClusterOpening.LISTEN
        answersOnPhone -> ClusterOpening.POD_CODE
        else -> ClusterOpening.UNDEFINED
    }

    companion object {
        val bajaj = ClusterProfile(
            id = ClusterDriverId.BAJAJ_OTC,
            name = "Bajaj Ride Connect",
            isExperimental = false,
            service = ClusterGATT.SERVICE,
            write = ClusterGATT.NAVIGATION,
            notify = null,
            minimumWriteLength = TbtFrame.LENGTH,
            answersOnPhone = false
        )
        val suzuki = ClusterProfile(
            id = ClusterDriverId.SUZUKI_CONNECT,
            name = "Suzuki Ride Connect",
            isExperimental = true,
            service = "FFF0",
            write = "FFF1",
            notify = "FFF2",
            minimumWriteLength = SuzukiFrame.LENGTH,
            answersOnPhone = false
        )
        val tvs = ClusterProfile(
            id = ClusterDriverId.TVS_NTORQ,
            name = "TVS SmartXonnect",
            isExperimental = true,
            service = "5456534D-5647-5341-5342-454E544F5251",
            write = "5352",
            notify = "5354",
            minimumWriteLength = 20,
            answersOnPhone = false
        )
        val tripper = ClusterProfile(
            id = ClusterDriverId.TRIPPER_POD,
            name = "Royal Enfield Tripper Pod",
            isExperimental = true,
            service = "01FF0100-BA5E-F4EE-5CA1-EB1E5E4B1CE0",
            write = "01FF0101-BA5E-F4EE-5CA1-EB1E5E4B1CE0",
            notify = null,
            minimumWriteLength = TripperFrame.LENGTH,
            answersOnPhone = true
        )
        val kawasaki = ClusterProfile(
            id = ClusterDriverId.KAWASAKI,
            name = "Kawasaki Rideology",
            isExperimental = true,
            service = "92FAEC07-C075-4B7C-A6C2-BBD1D1A150F5",
            write = KawasakiFrame.CONTROL,
            notify = null,
            minimumWriteLength = 45,
            answersOnPhone = false
        )
        val hero = ClusterProfile(
            id = ClusterDriverId.HERO_XPULSE,
            name = "Hero Xpulse 210",
            isExperimental = true,
            service = "E837D9A2-9C49-4493-9547-8E6918A59CA8",
            write = "64AECB40-849A-44F1-934F-ADDC4B316423",
            notify = null,
            minimumWriteLength = 50,
            answersOnPhone = false
        )
        val honda = ClusterProfile(
            id = ClusterDriverId.HONDA,
            name = "Honda RoadSync",
            isExperimental = true,
            service = "8536E103-6771-4D4B-9702-287CB5E1340F",
            write = HondaGATT.SCREEN,
            notify = null,
            minimumWriteLength = 60,
            answersOnPhone = false,
            otherServices = listOf(HondaGATT.SECURITY, HondaGATT.ASSIGNMENT),
            reportsButtons = true
        )
        val mvAgusta = ClusterProfile(
            id = ClusterDriverId.MV_AGUSTA,
            name = "MV Agusta",
            isExperimental = true,
            service = "3719",
            write = "2345",
            notify = "1234",
            minimumWriteLength = 120,
            answersOnPhone = false
        )
        val openHUD = ClusterProfile(
            id = ClusterDriverId.OPEN_HUD,
            name = "Open HUD",
            isExperimental = true,
            service = OpenHUD.SERVICE,
            write = OpenHUD.FRAME,
            notify = OpenHUD.EVENTS,
            minimumWriteLength = 20,
            answersOnPhone = false,
            reportsButtons = true
        )

        val all: List<ClusterProfile> = listOf(
            bajaj, suzuki, tvs, tripper, kawasaki, hero, honda, mvAgusta, openHUD
        )

        fun byId(id: ClusterDriverId): ClusterProfile = all.firstOrNull { it.id == id } ?: bajaj

        fun likely(name: String?): ClusterProfile? {
            if (tripper.accepts(name)) return tripper
            if (SuzukiModel.fromName(name) != null) return suzuki
            if (hero.accepts(name)) return hero
            val upper = name?.uppercase(Locale.ROOT).orEmpty()
            if (upper.contains("IQUBE")) return null
            if (upper.startsWith("KAWASAKI")) return kawasaki
            if (upper.startsWith("HONDA BTU")) return honda
            if (upper.contains("BRUTALE") || upper.startsWith("MV AGUSTA")) return mvAgusta
            if (upper.startsWith("OPENHUD")) return openHUD
            return if (upper.startsWith("TVS") || upper.contains("NTORQ")) tvs else null
        }
    }

    fun accepts(name: String?): Boolean = when (id) {
        ClusterDriverId.BAJAJ_OTC, ClusterDriverId.KAWASAKI, ClusterDriverId.HONDA, ClusterDriverId.OPEN_HUD -> true
        ClusterDriverId.TVS_NTORQ -> name?.uppercase(Locale.ROOT)?.contains("IQUBE") != true
        ClusterDriverId.HERO_XPULSE -> name?.uppercase(Locale.ROOT)?.startsWith("MDL01") == true
        ClusterDriverId.MV_AGUSTA -> name?.uppercase(Locale.ROOT)?.let { it.contains("BRUTALE") || it.startsWith("MV") } == true
        ClusterDriverId.SUZUKI_CONNECT -> SuzukiModel.fromName(name) != null
        ClusterDriverId.TRIPPER_POD -> name?.trim()?.uppercase(Locale.ROOT) == "RE_DISP"
    }

    fun accepts(names: List<String>): Boolean =
        if (id == ClusterDriverId.TVS_NTORQ) names.all { accepts(it) }
        else accepts(null) || names.any { accepts(it) }

    fun driver(name: String?, tvsModel: TVSModel? = null): ClusterDriver? {
        if (!accepts(name)) return null
        return when (id) {
            ClusterDriverId.BAJAJ_OTC -> null
            ClusterDriverId.SUZUKI_CONNECT -> SuzukiModel.fromName(name)?.let(::SuzukiDriver)
            ClusterDriverId.TVS_NTORQ -> when (tvsModel) {
                TVSModel.NTORQ, TVSModel.JUPITER, TVSModel.RAIDER -> NtorqDriver()
                TVSModel.APACHE_160 -> ApacheDriver()
                null -> null
            }
            ClusterDriverId.TRIPPER_POD -> TripperDriver()
            ClusterDriverId.KAWASAKI -> KawasakiDriver()
            ClusterDriverId.HERO_XPULSE -> HeroDriver()
            ClusterDriverId.HONDA -> HondaDriver()
            ClusterDriverId.MV_AGUSTA -> MVAgustaDriver()
            ClusterDriverId.OPEN_HUD -> OpenHUDDriver()
        }
    }

    fun driver(names: List<String>, tvsModel: TVSModel? = null): ClusterDriver? =
        if (accepts(names)) driver(names.firstOrNull { accepts(it) }, tvsModel) else null
}

interface ClusterDriver {
    val profile: ClusterProfile
    fun display(guidance: ClusterGuidance): ClusterDisplay?
    val clear: List<ByteArray>
    val clearsOnConnect: Boolean get() = true
    fun greeting(firstTime: Boolean, clock: ClusterClock): List<ByteArray> = emptyList()
    fun keepalive(clock: ClusterClock, batteryBars: Int): ByteArray
    fun keepalive(clock: ClusterClock, batteryBars: Int, groupNeedsHelp: Boolean): ByteArray =
        keepalive(clock, batteryBars)
    val keepaliveInterval: Duration
    val keepaliveOnlyWhenQuiet: Boolean get() = false
    val repeatInterval: Duration
    fun refusal(bytes: ByteArray): String? = null
    fun session(key: ByteArray?): ClusterSession? = null
    fun numbered(packet: ByteArray, count: Int): ByteArray = packet
}
