package com.clusternav.android.ui.diagnostics

import android.content.Intent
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.clusternav.android.ble.BikeLinkController
import com.clusternav.android.ble.ConsoleLinkEvent
import com.clusternav.core.domain.ClusterGATT
import com.clusternav.core.protocol.GeneralStatusProfile
import com.clusternav.core.protocol.HexBytes
import com.clusternav.core.protocol.PhonePackets
import com.clusternav.core.protocol.TbtFrame
import com.clusternav.core.protocol.TbtFrameSummary
import com.clusternav.core.session.SessionCoordinator
import com.clusternav.core.setup.DashboardReport
import com.clusternav.core.setup.ManualChecklistCatalog
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BluetoothConsoleScreen(
    bikeLink: BikeLinkController,
    coordinator: SessionCoordinator,
    onBack: () -> Unit,
    lockReason: String? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by bikeLink.state.collectAsStateWithLifecycle()
    val services by bikeLink.gattServices.collectAsStateWithLifecycle()
    val effectiveLock = lockReason ?: if (coordinator.session != null) "End the active ride to send bench commands." else null
    val logEntries = remember { mutableStateListOf<String>() }
    var target by remember { mutableStateOf(ClusterGATT.NAVIGATION) }
    var hexText by remember { mutableStateOf("") }
    var withResponse by remember { mutableStateOf(true) }
    var fixChecksum by remember { mutableStateOf(true) }
    var confirmUnknown by remember { mutableStateOf(false) }
    var pollingJob by remember { mutableStateOf<Job?>(null) }

    val knownTargets = remember {
        listOf(
            ClusterGATT.NAVIGATION to "Navigation (0110)",
            ClusterGATT.GENERAL_STATUS to "Phone status (0210)",
            PhonePackets.MISSED_CALL_CHARACTERISTIC to "Missed call (0310)",
            PhonePackets.ALERT_CHARACTERISTIC to "Message alert (0410)"
        )
    }

    fun appendLog(line: String) {
        logEntries.add(0, line)
        if (logEntries.size > 200) logEntries.removeAt(logEntries.lastIndex)
    }

    DisposableEffect(bikeLink) {
        bikeLink.onConsoleEvent = { event ->
            when (event) {
                is ConsoleLinkEvent.Wrote -> appendLog("WROTE ${event.channel.take(4)}: ${event.error ?: "acknowledged"}")
                is ConsoleLinkEvent.Submitted -> appendLog("SENT ${event.channel.take(4)} (no response)")
                is ConsoleLinkEvent.Read -> appendLog("READ ${event.channel.take(4)}: ${event.error ?: event.bytes?.let { HexBytes.format(it) }.orEmpty()}")
                is ConsoleLinkEvent.Explored -> {
                    event.services.forEach { svc ->
                        val chars = svc.characteristics.joinToString("; ") {
                            val blocked = if (DashboardReport.isBlockedFirmwareUuid(it.id, svc.id)) " BLOCKED" else ""
                            "${it.id.take(8)}$blocked"
                        }
                        appendLog("SVC ${svc.id.take(8)}: $chars")
                    }
                }
            }
        }
        onDispose {
            pollingJob?.cancel()
            coordinator.setStatusPaused("bt_console", false)
            coordinator.stopDiagnosticFrame()
            bikeLink.onConsoleEvent = null
        }
    }

    fun sendBytes(confirmed: Boolean = false, endsStatusTest: Boolean = false) {
        if (effectiveLock != null) {
            appendLog("REFUSED: $effectiveLock")
            return
        }
        val parsed = HexBytes.parse(hexText) ?: run {
            appendLog("ERROR: invalid hex")
            return
        }
        if (target == ClusterGATT.NAVIGATION) {
            if (parsed.size != TbtFrame.LENGTH) {
                appendLog("ERROR: navigation frame must be 48 bytes (got ${parsed.size})")
                return
            }
            val frame = if (fixChecksum) parsed.copyOf().also { it[47] = TbtFrame.checksum(it) } else parsed
            val ok = coordinator.showDiagnosticFrame(frame, hold = 5.seconds)
            appendLog(if (ok) "TX 0110: ${HexBytes.format(frame)}" else "REFUSED")
            return
        }
        val isKnown = knownTargets.any { it.first == target }
        if (!isKnown && !confirmed) {
            confirmUnknown = true
            return
        }
        val isStatus = target == ClusterGATT.GENERAL_STATUS
        if (isStatus && !endsStatusTest) coordinator.setStatusPaused("bt_console", true)
        val err = bikeLink.rawWrite(parsed, target, withResponse)
        if (err != null) {
            appendLog("ERROR: $err")
            if (isStatus) coordinator.setStatusPaused("bt_console", false)
        } else {
            appendLog("TX ${target.take(4)}: ${HexBytes.format(parsed)}")
            if (isStatus && endsStatusTest) coordinator.setStatusPaused("bt_console", false)
        }
    }

    val previewSummary = remember(target, hexText, fixChecksum) {
        if (target != ClusterGATT.NAVIGATION) null
        else HexBytes.parse(hexText)?.takeIf { it.size == TbtFrame.LENGTH }?.let { bytes ->
            val checked = if (fixChecksum) bytes.copyOf().also { it[47] = TbtFrame.checksum(it) } else bytes
            TbtFrameSummary.decode(checked)
        }
    }

    val statusProfile = coordinator.statusProfile ?: GeneralStatusProfile.LEGACY_55
    val presets = remember(statusProfile) {
        ManualChecklistCatalog.consolePresets(statusProfile, System.currentTimeMillis() / 1000L)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Bluetooth console") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (effectiveLock != null) {
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = effectiveLock,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }
            }
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    knownTargets.forEach { (uuid, label) ->
                        FilterChip(selected = target == uuid, onClick = { target = uuid }, label = { Text(label) })
                    }
                    services.flatMap { it.characteristics }
                        .filter { ch ->
                            !DashboardReport.isBlockedFirmwareUuid(ch.id, ch.serviceId) &&
                                knownTargets.none { it.first == ch.id }
                        }
                        .forEach { ch ->
                            FilterChip(selected = target == ch.id, onClick = { target = ch.id }, label = { Text("Unknown ${ch.id.take(8)}") })
                        }
                }
            }
            item {
                OutlinedTextField(
                    value = hexText,
                    onValueChange = { hexText = it },
                    label = { Text("Hex bytes") },
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    minLines = 2
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = withResponse, onCheckedChange = { withResponse = it })
                    Text("With response")
                    Checkbox(checked = fixChecksum, onCheckedChange = { fixChecksum = it })
                    Text("Fix checksum")
                }
                previewSummary?.let {
                    Text(
                        "Preview: icon ${it.icon}, ${it.stepText}, ${it.totalText}, exit ${it.roundaboutExit}, text '${it.text}'",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = state.isReady && effectiveLock == null, onClick = { sendBytes() }) { Text("Send") }
                    OutlinedButton(enabled = state.isReady && effectiveLock == null, onClick = { bikeLink.exploreGatt() }) { Text("Explore") }
                    OutlinedButton(
                        enabled = state.isReady && effectiveLock == null,
                        onClick = {
                            if (pollingJob != null) {
                                pollingJob?.cancel()
                                pollingJob = null
                                appendLog("Button watch stopped")
                            } else {
                                pollingJob = scope.launch {
                                    repeat(60) {
                                        bikeLink.rawRead(ManualChecklistCatalog.CONTROL_CHANNEL)
                                        delay(700.milliseconds)
                                    }
                                    pollingJob = null
                                }
                            }
                        }
                    ) { Text(if (pollingJob != null) "Stop watch" else "Watch buttons") }
                }
            }
            item {
                Text("Presets", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    presets.forEach { preset ->
                        OutlinedButton(
                            enabled = state.isReady && effectiveLock == null,
                            onClick = {
                                target = preset.target
                                hexText = HexBytes.format(preset.bytes)
                                sendBytes(confirmed = false, endsStatusTest = preset.endsStatusTest)
                            }
                        ) { Text(preset.name) }
                    }
                }
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Log (${logEntries.size})", style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, logEntries.reversed().joinToString("\n"))
                            }
                            runCatching { context.startActivity(Intent.createChooser(send, "Share console log")) }
                        }) { Text("Share") }
                        OutlinedButton(onClick = { logEntries.clear() }) { Text("Clear") }
                    }
                }
            }
            items(logEntries) { line ->
                Text(line, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    if (confirmUnknown) {
        AlertDialog(
            onDismissRequest = { confirmUnknown = false },
            title = { Text("Write to unknown channel?") },
            text = { Text("Channel ${target.take(8)} is not one of the known Bajaj channels. Only send if you know what it does.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmUnknown = false
                    sendBytes(confirmed = true)
                }) { Text("Send") }
            },
            dismissButton = {
                TextButton(onClick = { confirmUnknown = false }) { Text("Cancel") }
            }
        )
    }
}
