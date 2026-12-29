package com.clusternav.android.ui.diagnostics

import android.content.Intent
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.clusternav.android.BuildConfig
import com.clusternav.android.ble.BikeLinkController
import com.clusternav.android.googlemaps.GoogleMapsBridge
import com.clusternav.core.diagnostics.DiagnosticsLog
import com.clusternav.core.drivers.ClusterGuidance
import com.clusternav.core.protocol.ClusterIcon
import com.clusternav.core.protocol.GeneralStatusEncoder
import com.clusternav.core.protocol.GeneralStatusProfile
import com.clusternav.core.protocol.HexBytes
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.protocol.TbtFields
import com.clusternav.core.protocol.TbtFrame
import com.clusternav.core.session.SessionCoordinator
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds

private data class TestArrowPreset(val label: String, val maneuver: Maneuver, val icon: Int, val stepMetres: Int)

private val TestArrowPresets = listOf(
    TestArrowPreset("Left 250 m", Maneuver.TURN_LEFT, ClusterIcon.TURN_LEFT, 250),
    TestArrowPreset("Right 250 m", Maneuver.TURN_RIGHT, ClusterIcon.TURN_RIGHT, 250),
    TestArrowPreset("Straight 1.5 km", Maneuver.STRAIGHT, ClusterIcon.STRAIGHT, 1_500),
    TestArrowPreset("Slight left 180 m", Maneuver.SLIGHT_LEFT, ClusterIcon.SLIGHT_LEFT, 180),
    TestArrowPreset("Slight right 180 m", Maneuver.SLIGHT_RIGHT, ClusterIcon.SLIGHT_RIGHT, 180),
    TestArrowPreset("U-turn left 120 m", Maneuver.U_TURN_LEFT, ClusterIcon.U_TURN_LEFT, 120),
    TestArrowPreset("Close left 60 m", Maneuver.TURN_LEFT, ClusterIcon.TURN_LEFT + ClusterIcon.BLINK_OFFSET, 60),
    TestArrowPreset("Rerouting", Maneuver.STRAIGHT, ClusterIcon.WRONG_WAY, 0),
    TestArrowPreset("Arrived", Maneuver.ARRIVAL, ClusterIcon.DESTINATION_REACHED, 0)
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiagnosticsScreen(
    bikeLink: BikeLinkController,
    coordinator: SessionCoordinator,
    diagnosticsLog: DiagnosticsLog,
    googleMapsBridge: GoogleMapsBridge,
    onOpenConsole: () -> Unit,
    onOpenChecklist: () -> Unit
) {
    val context = LocalContext.current
    val state by bikeLink.state.collectAsState()
    val frames by bikeLink.recentFrames.collectAsState()
    val captureEnabled by googleMapsBridge.captureEnabled.collectAsState()
    val captureCount by googleMapsBridge.captureCount.collectAsState()

    var roundaboutClockwise by remember { mutableStateOf(true) }
    var exitNibble by remember { mutableIntStateOf(4) }
    var selectedStatus by remember { mutableStateOf(coordinator.statusProfile) }
    var overrideText by remember { mutableStateOf("") }
    var lastActionMessage by remember { mutableStateOf("Use these controls only while parked.") }
    val locked = coordinator.session != null

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "Diagnostics",
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = if (locked) "Locked while a ride is active. End the ride to send bench commands." else lastActionMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = if (locked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onOpenConsole) { Text("Bluetooth console") }
                OutlinedButton(onClick = onOpenChecklist) { Text("Manual checklist") }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Test arrows (5 s hold)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        TestArrowPresets.forEach { preset ->
                            OutlinedButton(
                                enabled = state.isReady && !locked,
                                onClick = {
                                    val sent = if (coordinator.driver != null) {
                                        val phase = when (preset.label) {
                                            "Rerouting" -> ClusterGuidance.Phase.REROUTING
                                            "Arrived" -> ClusterGuidance.Phase.ARRIVED
                                            else -> ClusterGuidance.Phase.TURN
                                        }
                                        coordinator.showTest(
                                            ClusterGuidance(phase, preset.maneuver, stepMetres = preset.stepMetres, remainingMetres = 4_200, remainingMinutes = 10, arrivalHour24 = 10, arrivalMinute = 15, roadText = "Bench Test"),
                                            hold = 5.seconds
                                        )
                                    } else {
                                        val frame = TbtFrame.encode(
                                            TbtFields(TbtFields.FrameType.NAVIGATION, preset.icon, true, preset.stepMetres, 4_200, 10, 15, text = "Bench Test")
                                        )
                                        coordinator.showDiagnosticFrame(frame, hold = 5.seconds)
                                    }
                                    lastActionMessage = if (sent) "Sent ${preset.label}" else "Refused or unsupported on this dashboard."
                                }
                            ) { Text(preset.label) }
                        }
                    }
                    Button(
                        enabled = state.isReady && !locked,
                        onClick = {
                            coordinator.clearDiagnosticFrame()
                            lastActionMessage = "Clear frame requested."
                        }
                    ) { Text("Clear dashboard") }
                }
            }
        }

        if (coordinator.driver == null) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Roundabout probe (Bajaj)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = roundaboutClockwise, onClick = { roundaboutClockwise = true }, label = { Text("Clockwise (85)") })
                            FilterChip(selected = !roundaboutClockwise, onClick = { roundaboutClockwise = false }, label = { Text("Anticlockwise (78)") })
                        }
                        Text("Exit nibble: $exitNibble")
                        Slider(
                            value = exitNibble.toFloat(),
                            onValueChange = { exitNibble = it.roundToInt().coerceIn(0, 15) },
                            valueRange = 0f..15f,
                            steps = 14
                        )
                        Button(
                            enabled = state.isReady && !locked,
                            onClick = {
                                val icon = if (roundaboutClockwise) ClusterIcon.ROUNDABOUT_LEFT else ClusterIcon.ROUNDABOUT_RIGHT
                                val base = TbtFrame.encode(
                                    TbtFields(TbtFields.FrameType.NAVIGATION, icon, true, 200, 4_200, 10, 15, text = "Roundabout")
                                )
                                val probed = TbtFrame.withRoundaboutNibble(base, exitNibble) ?: return@Button
                                val sent = coordinator.showDiagnosticFrame(probed, hold = 5.seconds)
                                lastActionMessage = if (sent) "Sent icon $icon nibble $exitNibble" else "Refused."
                            }
                        ) { Text("Send roundabout probe") }
                    }
                }
            }

            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Phone status packet & byte overrides", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = selectedStatus == null, onClick = { selectedStatus = null; coordinator.statusProfile = null }, label = { Text("Off") })
                            FilterChip(selected = selectedStatus == GeneralStatusProfile.LEGACY_55, onClick = { selectedStatus = GeneralStatusProfile.LEGACY_55; coordinator.statusProfile = GeneralStatusProfile.LEGACY_55 }, label = { Text("Legacy 55 B") })
                            FilterChip(selected = selectedStatus == GeneralStatusProfile.V2_89, onClick = { selectedStatus = GeneralStatusProfile.V2_89; coordinator.statusProfile = GeneralStatusProfile.V2_89 }, label = { Text("V2 89 B") })
                        }
                        OutlinedTextField(
                            value = overrideText,
                            onValueChange = { overrideText = it },
                            label = { Text("Overrides (e.g. 2=4, 1=0x18)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            enabled = state.isReady && !locked && selectedStatus != null,
                            onClick = {
                                val parsed = if (overrideText.isBlank()) emptyMap() else GeneralStatusEncoder.parseOverrides(overrideText)
                                if (parsed == null) {
                                    lastActionMessage = "Invalid override format."
                                } else {
                                    coordinator.phoneStatus = coordinator.phoneStatus.copy(rawOverrides = parsed)
                                    coordinator.sendStatusNow()
                                    lastActionMessage = "Sent status packet with ${parsed.size} override(s)."
                                }
                            }
                        ) { Text("Send status now") }
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Capture Google Maps notifications", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text("Off by default ($captureCount saved locally).", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = captureEnabled, onCheckedChange = { googleMapsBridge.setCaptureEnabled(it) })
                    }
                    if (captureCount > 0) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                val file = googleMapsBridge.exportCaptureFile() ?: return@OutlinedButton
                                val send = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, file.readText())
                                }
                                context.startActivity(Intent.createChooser(send, "Share captured notifications"))
                            }) { Text("Share capture") }
                            OutlinedButton(onClick = { googleMapsBridge.clearCapture() }) { Text("Delete") }
                        }
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Diagnostic log (${diagnosticsLog.entries.size} events)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text("No locations, road names, keys or personal data.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            val text = diagnosticsLog.export(BuildConfig.VERSION_NAME, "valhalla-3.9.2", "Android ${Build.VERSION.RELEASE}")
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "ClusterNav diagnostic log")
                                putExtra(Intent.EXTRA_TEXT, text)
                            }
                            context.startActivity(Intent.createChooser(send, "Share diagnostic log"))
                        }) { Text("Share log") }
                        OutlinedButton(onClick = { diagnosticsLog.removeAll() }) { Text("Delete log") }
                    }
                }
            }
        }

        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Recent frames (${frames.size})", style = MaterialTheme.typography.titleSmall)
                if (frames.isNotEmpty()) {
                    OutlinedButton(onClick = { bikeLink.clearRecentFrames() }) { Text("Clear frames") }
                }
            }
        }

        items(frames.take(15), key = { it.id }) { record ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val summary = record.summary
                    val title = if (summary != null) {
                        "${ClusterIcon.name(summary.icon)} · ${summary.stepText} · ${summary.totalText} · exit ${summary.roundaboutExit}"
                    } else {
                        "${record.channel.name} · ${record.bytes.size} bytes"
                    }
                    Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(
                        text = HexBytes.format(record.bytes.copyOfRange(0, minOf(16, record.bytes.size))),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
