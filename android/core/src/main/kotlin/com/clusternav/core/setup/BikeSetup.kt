package com.clusternav.core.setup

import com.clusternav.core.protocol.Maneuver
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

@Serializable
enum class SetupObservation(val label: String) {
    @SerialName("notRun") NOT_RUN("Not checked"),
    @SerialName("pass") PASS("Pass"),
    @SerialName("fail") FAIL("Fail"),
    @SerialName("inconclusive") INCONCLUSIVE("Inconclusive")
}

data class BikeSample(
    val id: String,
    val label: String,
    val maneuver: Maneuver,
    val metres: Int
)

object BikeSetupCatalog {
    const val CALIBRATION = "n250-roundabout-2026-11-12"
    const val REPORT_FORM_URL = "https://github.com/Dakuaisu/ClusterNav/issues/new?template=dashboard-report.yml"

    val samples: List<BikeSample> = listOf(
        BikeSample("left", "Left turn, 250 m", Maneuver.TURN_LEFT, 250),
        BikeSample("right", "Right turn, 250 m", Maneuver.TURN_RIGHT, 250),
        BikeSample("straight", "Straight, 1.2 km", Maneuver.STRAIGHT, 1_200),
        BikeSample("arrival", "Destination reached", Maneuver.ARRIVAL, 0)
    )
}

enum class BikeSetupStep(val title: String) {
    PARKED("Park safely"),
    CONNECT("Connect"),
    LINK("Bluetooth check"),
    CLEAR("Clear the dashboard"),
    SAMPLES("Test directions"),
    STOP_FRAME("Navigation off"),
    STATUS("Phone status (optional)"),
    RECONNECT("Reconnect"),
    REPORT("Report")
}

@Serializable
data class BikeCapabilityReport(
    val appVersion: String,
    val calibration: String = BikeSetupCatalog.CALIBRATION,
    val statusProfile: String? = null,
    val dateEpochMs: Long,
    val dashboard: String? = null,
    val model: String? = null,
    val osVersion: String? = null,
    val phone: String? = null,
    val gatt: SetupObservation = SetupObservation.NOT_RUN,
    val writeMode: String = "",
    val maximumWrite: Int = 0,
    val clearTransport: SetupObservation = SetupObservation.NOT_RUN,
    val samples: Map<String, SetupObservation> = emptyMap(),
    val arrowAppeared: SetupObservation = SetupObservation.NOT_RUN,
    val stopFrameVisual: SetupObservation = SetupObservation.NOT_RUN,
    val statusVisual: SetupObservation = SetupObservation.NOT_RUN,
    val reconnect: SetupObservation = SetupObservation.NOT_RUN,
    val lockedPhone: SetupObservation = SetupObservation.NOT_RUN,
    val moving: SetupObservation = SetupObservation.NOT_RUN
) {
    val verdict: String
        get() {
            val visual = samples.values + listOf(arrowAppeared, stopFrameVisual)
            if (gatt == SetupObservation.FAIL || clearTransport == SetupObservation.FAIL || visual.contains(SetupObservation.FAIL)) {
                return "Not compatible as tested"
            }
            if (gatt == SetupObservation.PASS &&
                visual.isNotEmpty() &&
                visual.all { it == SetupObservation.PASS } &&
                samples.size == BikeSetupCatalog.samples.size
            ) {
                return "Works as tested (parked)"
            }
            return "Inconclusive - some checks not done"
        }

    fun isCurrent(currentStatusProfile: String?): Boolean =
        calibration == BikeSetupCatalog.CALIBRATION &&
            (currentStatusProfile == null || statusProfile == currentStatusProfile)

    fun shareText(): String {
        @Serializable
        data class Shared(
            val app: String,
            val arrowSeen: SetupObservation,
            val calibration: String,
            val checked: String,
            val clearBluetooth: SetupObservation,
            val clearSeen: SetupObservation,
            val dashboard: String?,
            val format: Int = 1,
            val largestWrite: Int,
            val link: SetupObservation,
            val lockedPhone: SetupObservation,
            val model: String?,
            val moving: SetupObservation,
            val android: String?,
            val phone: String?,
            val reconnect: SetupObservation,
            val result: String,
            val samples: Map<String, SetupObservation>,
            val statusPacket: String,
            val statusSeen: SetupObservation,
            val writes: String
        )
        val day = DateTimeFormatter.ISO_LOCAL_DATE.withZone(ZoneOffset.UTC)
            .format(Instant.ofEpochMilli(dateEpochMs))
        val payload = Shared(
            app = appVersion,
            arrowSeen = arrowAppeared,
            calibration = calibration,
            checked = day,
            clearBluetooth = clearTransport,
            clearSeen = stopFrameVisual,
            dashboard = dashboard,
            largestWrite = maximumWrite,
            link = gatt,
            lockedPhone = lockedPhone,
            model = model,
            moving = moving,
            android = osVersion,
            phone = phone,
            reconnect = reconnect,
            result = verdict,
            samples = BikeSetupCatalog.samples.associate { it.id to (samples[it.id] ?: SetupObservation.NOT_RUN) },
            statusPacket = statusProfile ?: "off",
            statusSeen = statusVisual,
            writes = writeMode
        )
        return prettyJson.encodeToString(payload)
    }

    companion object {
        private val prettyJson = Json { prettyPrint = true; encodeDefaults = true }
    }
}
