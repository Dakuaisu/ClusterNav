package com.clusternav.android.ui.settings

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.clusternav.android.persistence.RideSettingsStore
import com.clusternav.core.diagnostics.DiagnosticsLog
import com.clusternav.core.guidance.DrivingSidePreference
import com.clusternav.core.guidance.HeadsetWake
import com.clusternav.core.guidance.VoiceStyle
import com.clusternav.core.routing.RouteCurviness

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RideSettingsScreen(
    settingsStore: RideSettingsStore,
    diagnosticsLog: DiagnosticsLog,
    onSettingsChanged: () -> Unit,
    onOpenOfflineMaps: () -> Unit,
    onOpenVoicePicker: () -> Unit,
    onOpenCredits: () -> Unit,
    onOpenLicences: () -> Unit,
    onOpenHandlebarButtons: (() -> Unit)? = null,
    onSetRecoveryEnabled: ((Boolean) -> Unit)? = null,
    onSetRememberDestinations: ((Boolean) -> Unit)? = null,
    onSetRecordRideHistory: ((Boolean) -> Unit)? = null,
    onSetRecordGpsTracks: ((Boolean) -> Unit)? = null,
    onRoutePreferencesChanged: ((Boolean, Boolean) -> Unit)? = null,
    onRouteStyleChanged: ((RouteCurviness, Boolean) -> Unit)? = null,
    canPreferPaved: Boolean = true,
    onSetAnnouncesArrivals: ((Boolean) -> Unit)? = null,
    voiceOutputDescription: String? = null,
    roadAlertBreakers: Boolean = true,
    roadAlertCameras: Boolean = false,
    hazardPackCount: Int = 0,
    onSetRoadAlertBreakers: ((Boolean) -> Unit)? = null,
    onSetRoadAlertCameras: ((Boolean) -> Unit)? = null,
    onOpenHazardPacks: (() -> Unit)? = null,
    onOpenCrashSafety: (() -> Unit)? = null,
    canToggleSimulation: Boolean = true,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val s by settingsStore.settings.collectAsStateWithLifecycle()
    var logStatus by remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Ride settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SectionTitle("Voice")
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ToggleRow("Spoken directions", "Use phone Text-to-Speech on rides.", s.voiceEnabled) {
                        settingsStore.update { it.copy(voiceEnabled = !it.voiceEnabled) }
                        onSettingsChanged()
                    }
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        listOf(
                            VoiceStyle.DETAILED to "Detailed",
                            VoiceStyle.CONCISE to "Concise",
                            VoiceStyle.ESSENTIAL to "Essential"
                        ).forEachIndexed { idx, (style, label) ->
                            SegmentedButton(
                                selected = s.voiceStyle == style,
                                enabled = s.voiceEnabled,
                                onClick = {
                                    settingsStore.update { it.copy(voiceStyle = style) }
                                    onSettingsChanged()
                                },
                                shape = SegmentedButtonDefaults.itemShape(idx, 3)
                            ) { Text(label) }
                        }
                    }
                    Text("Headset wake", style = MaterialTheme.typography.titleSmall)
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        HeadsetWake.entries.forEachIndexed { idx, wake ->
                            SegmentedButton(
                                selected = s.headsetWake == wake,
                                enabled = s.voiceEnabled,
                                onClick = {
                                    settingsStore.update { it.copy(headsetWake = wake) }
                                    onSettingsChanged()
                                },
                                shape = SegmentedButtonDefaults.itemShape(idx, 3)
                            ) { Text(wake.title) }
                        }
                    }
                    Text("Lead time", style = MaterialTheme.typography.titleSmall)
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        HeadsetWake.ALLOWED_LEAD_MS.forEachIndexed { idx, ms ->
                            SegmentedButton(
                                selected = s.headsetWakeLeadMs == ms,
                                enabled = s.voiceEnabled && s.headsetWake != HeadsetWake.OFF,
                                onClick = {
                                    settingsStore.update { it.copy(headsetWakeLeadMs = ms) }
                                    onSettingsChanged()
                                },
                                shape = SegmentedButtonDefaults.itemShape(idx, 3)
                            ) { Text("${ms / 1000.0} s") }
                        }
                    }
                    if (!voiceOutputDescription.isNullOrBlank()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Plays through", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                voiceOutputDescription,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    ToggleRow("Allow speaker without headset", "Keep speaking if headphones disconnect.", s.allowSpeakerFallback) {
                        settingsStore.update { it.copy(allowSpeakerFallback = !it.allowSpeakerFallback) }
                        onSettingsChanged()
                    }
                    ToggleRow("Announce arrivals", "Speak when a friend reaches the meeting point or a stop. Skipped in Essential mode.", s.groupAnnouncesArrivals) {
                        val next = !s.groupAnnouncesArrivals
                        settingsStore.update { it.copy(groupAnnouncesArrivals = next) }
                        onSetAnnouncesArrivals?.invoke(next)
                    }
                    LinkRow("Choose voice", friendlyVoiceLabel(s.voiceName, s.voiceLanguageCode), onOpenVoicePicker)
                }
            }

            SectionTitle("Routes & maps")
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    LinkRow("Offline maps", "Download, update or remove regions", onOpenOfflineMaps)
                    HorizontalDivider()
                    Text("Driving side", style = MaterialTheme.typography.titleSmall)
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        listOf(
                            DrivingSidePreference.AUTOMATIC to "Auto",
                            DrivingSidePreference.LEFT to "Left",
                            DrivingSidePreference.RIGHT to "Right"
                        ).forEachIndexed { idx, (pref, label) ->
                            SegmentedButton(
                                selected = s.drivingSide == pref,
                                onClick = {
                                    settingsStore.update { it.copy(drivingSide = pref) }
                                    onSettingsChanged()
                                },
                                shape = SegmentedButtonDefaults.itemShape(idx, 3)
                            ) { Text(label) }
                        }
                    }
                    ToggleRow("Sharp bend warnings", "Warns on tight curves from the map line.", s.sharpBendWarnings) {
                        settingsStore.update { it.copy(sharpBendWarnings = !it.sharpBendWarnings) }
                    }
                    ToggleRow("Avoid tolls", "Soft preference on calculated routes.", s.avoidTolls) {
                        val nextTolls = !s.avoidTolls
                        if (onRoutePreferencesChanged != null) {
                            onRoutePreferencesChanged(nextTolls, s.avoidHighways)
                        } else {
                            settingsStore.update { it.copy(avoidTolls = nextTolls) }
                        }
                    }
                    ToggleRow("Avoid highways", "Soft preference on calculated routes.", s.avoidHighways) {
                        val nextHighways = !s.avoidHighways
                        if (onRoutePreferencesChanged != null) {
                            onRoutePreferencesChanged(s.avoidTolls, nextHighways)
                        } else {
                            settingsStore.update { it.copy(avoidHighways = nextHighways) }
                        }
                    }
                    HorizontalDivider()
                    Text("Route style", style = MaterialTheme.typography.titleSmall)
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        RouteCurviness.entries.forEachIndexed { idx, style ->
                            SegmentedButton(
                                selected = s.routeCurviness == style,
                                onClick = {
                                    if (onRouteStyleChanged != null) {
                                        onRouteStyleChanged(style, s.prefersPaved)
                                    } else {
                                        settingsStore.update { it.copy(routeCurviness = style) }
                                    }
                                },
                                shape = SegmentedButtonDefaults.itemShape(idx, 3)
                            ) { Text(style.title) }
                        }
                    }
                    if (canPreferPaved) {
                        ToggleRow(
                            "Prefer paved roads",
                            "Favours suitable roads without guaranteeing against unpaved stretches.",
                            s.prefersPaved
                        ) {
                            val next = !s.prefersPaved
                            if (onRouteStyleChanged != null) {
                                onRouteStyleChanged(s.routeCurviness, next)
                            } else {
                                settingsStore.update { it.copy(prefersPaved = next) }
                            }
                        }
                    }
                    Text(
                        "Applies to new routes and reroutes. Flowing picks a twistier alternative within the time limit; Twisty also looks once more without highways when they are allowed.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    HorizontalDivider()
                    ToggleRow(
                        "Weather along the route",
                        "Checks Open-Meteo using coordinates rounded to ~1 km for forecasts along your route. Skipped offline, in simulation and in Data Saver; spoken hazard alerts are skipped in Essential voice mode. Not tried on the road.",
                        s.weatherAlongRoute
                    ) {
                        settingsStore.update { it.copy(weatherAlongRoute = !it.weatherAlongRoute) }
                        onSettingsChanged()
                    }
                }
            }

            if (onOpenHazardPacks != null) {
                SectionTitle("Road alerts")
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        ToggleRow("Speed breakers", "Warn about mapped bumps, humps and rumble strips.", roadAlertBreakers) {
                            onSetRoadAlertBreakers?.invoke(!roadAlertBreakers)
                        }
                        ToggleRow("Speed cameras", "Warn about mapped speed cameras where permitted.", roadAlertCameras) {
                            onSetRoadAlertCameras?.invoke(!roadAlertCameras)
                        }
                        LinkRow("Hazard data", "$hazardPackCount installed", onOpenHazardPacks)
                        Text(
                            "Check that camera warnings are allowed where you ride." +
                                if (hazardPackCount == 0) " No hazard data is installed, so no road alerts are available." else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            SectionTitle("Controls & power")
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (onOpenCrashSafety != null) {
                        LinkRow("Crash detection & safety", "Local rehearsal, alarm, emergency details", onOpenCrashSafety)
                        HorizontalDivider()
                    }
                    if (onOpenHandlebarButtons != null) {
                        LinkRow("Handlebar buttons", "Bind remote or dashboard buttons", onOpenHandlebarButtons)
                        HorizontalDivider()
                    }
                    ToggleRow("Energy saving", "Reduces map animations while riding.", s.energySaving) {
                        settingsStore.update { it.copy(energySaving = !it.energySaving) }
                    }
                    ToggleRow(
                        "Simulation mode",
                        if (canToggleSimulation) "Replays a synthetic ~5-minute demo loop." else "End the current ride, preview or group first.",
                        s.simulationMode,
                        enabled = canToggleSimulation
                    ) {
                        if (canToggleSimulation) {
                            settingsStore.update { it.copy(simulationMode = !it.simulationMode) }
                        }
                    }
                }
            }

            SectionTitle("Privacy & history")
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ToggleRow("Resume interrupted rides", "Keeps destination intent locally for 24 h. Turning this off deletes saved recovery data.", s.recoveryEnabled) {
                        val next = !s.recoveryEnabled
                        if (onSetRecoveryEnabled != null) onSetRecoveryEnabled(next) else settingsStore.update { it.copy(recoveryEnabled = next) }
                    }
                    ToggleRow("Record ride history", "Opt-in summaries of rides over 60 seconds.", s.recordRideHistory) {
                        val next = !s.recordRideHistory
                        if (onSetRecordRideHistory != null) onSetRecordRideHistory(next) else settingsStore.update { it.copy(recordRideHistory = next) }
                    }
                    ToggleRow("Record GPS tracks", "Separate opt-in route tracks on this phone.", s.recordGpsTracks) {
                        val next = !s.recordGpsTracks
                        if (onSetRecordGpsTracks != null) onSetRecordGpsTracks(next) else settingsStore.update { it.copy(recordGpsTracks = next) }
                    }
                    ToggleRow("Remember destinations", "Save recent destinations and ride names locally. Turning this off removes those already saved.", s.rememberDestinations) {
                        val next = !s.rememberDestinations
                        if (onSetRememberDestinations != null) onSetRememberDestinations(next) else settingsStore.update { it.copy(rememberDestinations = next) }
                    }
                }
            }

            SectionTitle("Diagnostics & legal")
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ToggleRow("Show Diagnostics tab", "Bench arrows, console and manual checklist.", s.showDiagnosticsTab) {
                        settingsStore.update { it.copy(showDiagnosticsTab = !it.showDiagnosticsTab) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            val text = diagnosticsLog.export(
                                appVersion = com.clusternav.android.BuildConfig.VERSION_NAME,
                                sdkVersion = "${com.clusternav.android.BuildConfig.VALHALLA_VERSION} / MapLibre",
                                osVersion = "Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})"
                            )
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, text)
                            }
                            runCatching {
                                context.startActivity(Intent.createChooser(send, "Share diagnostic log"))
                            }.onFailure {
                                logStatus = "No sharing app is available on this phone."
                            }
                        }) { Text("Share diagnostic log") }
                        TextButton(onClick = {
                            diagnosticsLog.removeAll()
                            logStatus = "Diagnostic log cleared."
                        }) { Text("Clear log") }
                    }
                    logStatus?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                    HorizontalDivider()
                    LinkRow("Map credits", "© OpenStreetMap contributors", onOpenCredits)
                    LinkRow("Licences & notices", "App, libraries and offline map licences", onOpenLicences)
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = { onToggle() }),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, enabled = enabled, onCheckedChange = null)
    }
}

@Composable
private fun LinkRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(Icons.Rounded.ChevronRight, contentDescription = null)
    }
}

private fun friendlyVoiceLabel(voiceName: String?, languageCode: String?): String {
    if (voiceName.isNullOrBlank()) return "Phone default"
    val locale = languageCode?.takeIf { it.isNotBlank() }?.let { java.util.Locale.forLanguageTag(it) }
    val display = locale?.getDisplayName(java.util.Locale.getDefault())?.takeIf { it.isNotBlank() && it != languageCode }
    return display ?: "Custom voice"
}
