package com.clusternav.android.persistence

import android.content.Context
import androidx.core.content.edit
import com.clusternav.core.guidance.DrivingSidePreference
import com.clusternav.core.guidance.HeadsetWake
import com.clusternav.core.guidance.VoiceStyle
import com.clusternav.core.navigation.NavigationMode
import com.clusternav.core.routing.RouteCurviness
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class RideSettings(
    val navigationMode: NavigationMode = NavigationMode.OWN_NAVIGATION,
    val voiceEnabled: Boolean = true,
    val voiceStyle: VoiceStyle = VoiceStyle.DETAILED,
    val headsetWake: HeadsetWake = HeadsetWake.CHIME,
    val headsetWakeLeadMs: Int = HeadsetWake.DEFAULT_LEAD_MS,
    val groupAnnouncesArrivals: Boolean = false,
    val voiceName: String? = null,
    val voiceLanguageCode: String? = null,
    val allowSpeakerFallback: Boolean = true,
    val drivingSide: DrivingSidePreference = DrivingSidePreference.AUTOMATIC,
    val sharpBendWarnings: Boolean = true,
    val avoidTolls: Boolean = false,
    val avoidHighways: Boolean = false,
    val routeCurviness: RouteCurviness = RouteCurviness.FAST,
    val prefersPaved: Boolean = false,
    val weatherAlongRoute: Boolean = false,
    val followZoomBias: Int = 0,
    val energySaving: Boolean = false,
    val simulationMode: Boolean = false,
    val showDiagnosticsTab: Boolean = false,
    val recoveryEnabled: Boolean = false,
    val recordRideHistory: Boolean = false,
    val recordGpsTracks: Boolean = false,
    val rememberDestinations: Boolean = true,
    val parkedAutoSave: Boolean = true,
    val parkedBackgroundSave: Boolean = false,
    val notificationCaptureEnabled: Boolean = false,
    val onboardingDone: Boolean = false,
    val notificationConsentAccepted: Boolean = false
)

class RideSettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("clusternav_settings", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<RideSettings> = _settings.asStateFlow()

    fun update(transform: (RideSettings) -> RideSettings) = synchronized(this) {
        val next = transform(_settings.value)
        _settings.value = next
        write(next)
    }

    private fun read(): RideSettings = RideSettings(
        navigationMode = runCatching {
            NavigationMode.valueOf(prefs.getString("navigationMode", NavigationMode.OWN_NAVIGATION.name)!!)
        }.getOrDefault(NavigationMode.OWN_NAVIGATION),
        voiceEnabled = prefs.getBoolean("voiceEnabled", true),
        voiceStyle = runCatching {
            VoiceStyle.valueOf(prefs.getString("voiceStyle", VoiceStyle.DETAILED.name)!!)
        }.getOrDefault(VoiceStyle.DETAILED),
        headsetWake = readHeadsetWake(),
        headsetWakeLeadMs = prefs.getInt("headsetWakeLeadMilliseconds", HeadsetWake.DEFAULT_LEAD_MS)
            .takeIf { it in HeadsetWake.ALLOWED_LEAD_MS } ?: HeadsetWake.DEFAULT_LEAD_MS,
        groupAnnouncesArrivals = prefs.getBoolean("groupAnnouncesArrivals", false),
        voiceName = prefs.getString("voiceName", null),
        voiceLanguageCode = prefs.getString("voiceLanguageCode", null),
        allowSpeakerFallback = prefs.getBoolean("allowSpeakerFallback", true),
        drivingSide = runCatching {
            DrivingSidePreference.valueOf(prefs.getString("drivingSide", DrivingSidePreference.AUTOMATIC.name)!!)
        }.getOrDefault(DrivingSidePreference.AUTOMATIC),
        sharpBendWarnings = prefs.getBoolean("sharpBendWarnings", true),
        avoidTolls = prefs.getBoolean("avoidTolls", false),
        avoidHighways = prefs.getBoolean("avoidHighways", false),
        routeCurviness = RouteCurviness.fromWire(prefs.getString("routeCurviness", null)),
        prefersPaved = prefs.getBoolean("prefersPaved", false),
        weatherAlongRoute = prefs.getBoolean("weatherAlongRoute", false),
        followZoomBias = prefs.getInt("followZoomBias", 0).coerceIn(-2, 2),
        energySaving = prefs.getBoolean("energySaving", false),
        simulationMode = prefs.getBoolean("simulationMode", false),
        showDiagnosticsTab = prefs.getBoolean("showDiagnosticsTab", false),
        recoveryEnabled = prefs.getBoolean("recoveryEnabled", false),
        recordRideHistory = prefs.getBoolean("recordRideHistory", false),
        recordGpsTracks = prefs.getBoolean("recordGpsTracks", false),
        rememberDestinations = prefs.getBoolean("rememberDestinations", true),
        parkedAutoSave = prefs.getBoolean("parkedAutoSave", true),
        parkedBackgroundSave = prefs.getBoolean("parkedBackgroundSave", false),
        notificationCaptureEnabled = prefs.getBoolean("notificationCaptureEnabled", false),
        onboardingDone = prefs.getBoolean("onboardingDone", false),
        notificationConsentAccepted = prefs.getBoolean("notificationConsentAccepted", false)
    )

    private fun write(s: RideSettings) {
        prefs.edit {
            putString("navigationMode", s.navigationMode.name)
            putBoolean("voiceEnabled", s.voiceEnabled)
            putString("voiceStyle", s.voiceStyle.name)
            putString("headsetWake", s.headsetWake.name)
            putInt("headsetWakeLeadMilliseconds", s.headsetWakeLeadMs)
            putBoolean("groupAnnouncesArrivals", s.groupAnnouncesArrivals)
            putString("voiceName", s.voiceName)
            putString("voiceLanguageCode", s.voiceLanguageCode)
            putBoolean("allowSpeakerFallback", s.allowSpeakerFallback)
            putString("drivingSide", s.drivingSide.name)
            putBoolean("sharpBendWarnings", s.sharpBendWarnings)
            putBoolean("avoidTolls", s.avoidTolls)
            putBoolean("avoidHighways", s.avoidHighways)
            putString("routeCurviness", s.routeCurviness.wireValue)
            putBoolean("prefersPaved", s.prefersPaved)
            putBoolean("weatherAlongRoute", s.weatherAlongRoute)
            putInt("followZoomBias", s.followZoomBias)
            putBoolean("energySaving", s.energySaving)
            putBoolean("simulationMode", s.simulationMode)
            putBoolean("showDiagnosticsTab", s.showDiagnosticsTab)
            putBoolean("recoveryEnabled", s.recoveryEnabled)
            putBoolean("recordRideHistory", s.recordRideHistory)
            putBoolean("recordGpsTracks", s.recordGpsTracks)
            putBoolean("rememberDestinations", s.rememberDestinations)
            putBoolean("parkedAutoSave", s.parkedAutoSave)
            putBoolean("parkedBackgroundSave", s.parkedBackgroundSave)
            putBoolean("notificationCaptureEnabled", s.notificationCaptureEnabled)
            putBoolean("onboardingDone", s.onboardingDone)
            putBoolean("notificationConsentAccepted", s.notificationConsentAccepted)
        }
    }

    private fun readHeadsetWake(): HeadsetWake {
        val stored = prefs.getString("headsetWake", null)
        if (stored != null) {
            return runCatching { HeadsetWake.valueOf(stored) }.getOrDefault(HeadsetWake.CHIME)
        }
        return if (prefs.contains("chimesBeforeDirections")) {
            if (prefs.getBoolean("chimesBeforeDirections", true)) HeadsetWake.CHIME else HeadsetWake.OFF
        } else {
            HeadsetWake.CHIME
        }
    }
}
