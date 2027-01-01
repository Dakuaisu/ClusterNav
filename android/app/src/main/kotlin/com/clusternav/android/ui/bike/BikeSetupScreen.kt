package com.clusternav.android.ui.bike

import android.content.Intent
import androidx.core.net.toUri
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.clusternav.android.BuildConfig
import com.clusternav.android.ble.BikeLinkController
import com.clusternav.android.persistence.SafeFileIO
import com.clusternav.core.domain.BikeLinkState
import com.clusternav.core.domain.WriteMode
import com.clusternav.core.protocol.ClusterIcon
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.protocol.ManeuverMapper
import com.clusternav.core.protocol.TbtFields
import com.clusternav.core.protocol.TbtFrame
import com.clusternav.core.session.DashboardDelivery
import com.clusternav.core.session.SessionCoordinator
import com.clusternav.core.setup.BikeCapabilityReport
import com.clusternav.core.setup.BikeSetupCatalog
import com.clusternav.core.setup.BikeSetupStep
import com.clusternav.core.setup.SetupObservation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.time.Duration.Companion.seconds

class BikeReportsStore(directory: File) {
    private val file = File(directory, "bike-reports.json")
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }
    @Volatile
    private var readBlocked = false

    private val _reports = MutableStateFlow<Map<String, BikeCapabilityReport>>(emptyMap())
    val reports: StateFlow<Map<String, BikeCapabilityReport>> = _reports.asStateFlow()

    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()

    @Synchronized
    fun load(): Map<String, BikeCapabilityReport> = try {
        val text = SafeFileIO.readTextAtomic(file)
        val parsed = if (text == null) {
            emptyMap()
        } else {
            json.decodeFromString<Map<String, BikeCapabilityReport>>(text)
        }
        readBlocked = false
        _problem.value = null
        _reports.value = parsed
        parsed
    } catch (_: Exception) {
        readBlocked = true
        _problem.value = "Couldn't read saved bike reports."
        emptyMap()
    }

    @Synchronized
    fun save(bikeId: String, report: BikeCapabilityReport) {
        try {
            val current = load()
            if (readBlocked) return
            val updated = current.toMutableMap()
            updated[bikeId] = report
            SafeFileIO.writeTextAtomic(file, json.encodeToString(updated))
            _reports.value = updated
            _problem.value = null
        } catch (_: Exception) {
            _problem.value = "Couldn't save the bike report on this phone."
        }
    }

    @Synchronized
    fun delete(bikeId: String) {
        try {
            val current = load()
            if (readBlocked) return
            val updated = current.toMutableMap()
            if (updated.remove(bikeId) != null) {
                SafeFileIO.writeTextAtomic(file, json.encodeToString(updated))
                _reports.value = updated
            }
            _problem.value = null
        } catch (_: Exception) {
            _problem.value = "Couldn't delete the bike report."
        }
    }
}

private val reportSaverJson = Json { ignoreUnknownKeys = true }

private val BikeCapabilityReportSaver: Saver<BikeCapabilityReport, String> = Saver(
    save = { reportSaverJson.encodeToString(it) },
    restore = { raw ->
        try {
            reportSaverJson.decodeFromString<BikeCapabilityReport>(raw)
        } catch (_: Exception) {
            BikeCapabilityReport(appVersion = BuildConfig.VERSION_NAME, dateEpochMs = System.currentTimeMillis())
        }
    }
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BikeSetupScreen(
    bikeLink: BikeLinkController,
    coordinator: SessionCoordinator,
    reportsStore: BikeReportsStore,
    lockReason: String? = null,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by bikeLink.state.collectAsStateWithLifecycle()
    val connected by bikeLink.connectedBike.collectAsStateWithLifecycle()
    val rememberedId by bikeLink.rememberedBikeId.collectAsStateWithLifecycle()
    val allReports by reportsStore.reports.collectAsStateWithLifecycle()
    LaunchedEffect(reportsStore) {
        withContext(Dispatchers.IO) { reportsStore.load() }
    }

    val existingReport = rememberedId?.let { id -> allReports[id] }
    var step by rememberSaveable(rememberedId) {
        mutableStateOf(if (existingReport != null) BikeSetupStep.REPORT else BikeSetupStep.PARKED)
    }
    var report by rememberSaveable(rememberedId, stateSaver = BikeCapabilityReportSaver) {
        mutableStateOf(
            existingReport ?: BikeCapabilityReport(
                appVersion = BuildConfig.VERSION_NAME,
                statusProfile = coordinator.statusProfile?.name?.lowercase(Locale.ROOT),
                dateEpochMs = System.currentTimeMillis()
            )
        )
    }
    var clearRequestId by rememberSaveable(rememberedId) { mutableStateOf<Int?>(null) }
    var stopFrameRequested by rememberSaveable(rememberedId) { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose { coordinator.stopDiagnosticFrame() }
    }

    fun sendSample(maneuver: Maneuver, metres: Int, holdSeconds: Int = 5) {
        if (lockReason != null) {
            message = lockReason
            return
        }
        val driver = coordinator.driver
        if (driver != null) {
            val guidance = com.clusternav.core.drivers.ClusterGuidance(
                maneuver = maneuver,
                stepMetres = metres,
                remainingMetres = 4_200,
                remainingMinutes = 10,
                arrivalHour24 = 10,
                arrivalMinute = 15,
                roadText = "Test"
            )
            coordinator.showTest(guidance, holdSeconds.seconds)
        } else {
            val icon = ManeuverMapper.icon(maneuver, metres) ?: ClusterIcon.STRAIGHT
            val frame = TbtFrame.encode(
                TbtFields(TbtFields.FrameType.NAVIGATION, icon, true, metres, 4_200, 10, 15, text = "Test")
            )
            coordinator.showDiagnosticFrame(frame, holdSeconds.seconds)
        }
    }

    fun refreshClear() {
        val id = clearRequestId ?: return
        val outcome = coordinator.clearRequestOutcome(id) ?: return
        report = when (outcome) {
            DashboardDelivery.CLEAR_TRANSPORT_ACKNOWLEDGED -> report.copy(clearTransport = SetupObservation.PASS)
            DashboardDelivery.CLEAR_HANDED_OFF_WITHOUT_RESPONSE -> report.copy(clearTransport = SetupObservation.INCONCLUSIVE)
            DashboardDelivery.LINK_DOWN -> {
                clearRequestId = null
                message = "The bike disconnected before answering. Reconnect and send clear again."
                report
            }
            else -> report.copy(clearTransport = SetupObservation.FAIL)
        }
    }

    LaunchedEffect(step, clearRequestId, report.clearTransport) {
        while (step == BikeSetupStep.CLEAR && clearRequestId != null && report.clearTransport == SetupObservation.NOT_RUN) {
            refreshClear()
            delay(150L)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Check this bike") },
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
            Text(
                text = "Step ${step.ordinal + 1} of ${BikeSetupStep.entries.size}: ${step.title}",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold
            )
            lockReason?.let { reason ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        reason,
                        modifier = Modifier.padding(12.dp),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
            message?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }

            when (step) {
                BikeSetupStep.PARKED -> {
                    Text("Park safely with the ignition on and engine off. Close the bike maker's own app and disconnect other phones.")
                }
                BikeSetupStep.CONNECT -> {
                    Text(if (state.isReady) "Connected to ${connected?.name ?: "dashboard"}." else "Connect to your motorcycle on the Bike tab first.")
                }
                BikeSetupStep.LINK -> {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Dashboard: ${report.dashboard ?: "unknown"}")
                            Text("Write mode: ${report.writeMode}")
                            Text("Max write length: ${report.maximumWrite} bytes")
                        }
                    }
                }
                BikeSetupStep.CLEAR -> {
                    Text("Send a clear command and wait for Bluetooth to confirm delivery.")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            enabled = lockReason == null,
                            onClick = {
                                report = report.copy(clearTransport = SetupObservation.NOT_RUN)
                                clearRequestId = coordinator.requestFreshClear()
                                refreshClear()
                            }
                        ) { Text("Send clear") }
                        OutlinedButton(onClick = { refreshClear() }) { Text("Check answer") }
                    }
                    Text("Transport result: ${report.clearTransport.label}")
                }
                BikeSetupStep.SAMPLES -> {
                    Text("Tap each sample and record what the dashboard actually showed.")
                    BikeSetupCatalog.samples.forEach { sample ->
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(sample.label, modifier = Modifier.weight(1f), fontWeight = FontWeight.Medium)
                                    OutlinedButton(
                                        enabled = lockReason == null,
                                        onClick = { sendSample(sample.maneuver, sample.metres) }
                                    ) {
                                        Text("Show")
                                    }
                                }
                                ObservationRow(
                                    selected = report.samples[sample.id] ?: SetupObservation.NOT_RUN,
                                    onSelect = { obs ->
                                        report = report.copy(samples = report.samples + (sample.id to obs))
                                    }
                                )
                            }
                        }
                    }
                }
                BikeSetupStep.STOP_FRAME -> {
                    Text("1. Show a right-turn arrow (held for 60 s) and confirm you saw it.")
                    Button(
                        enabled = lockReason == null,
                        onClick = {
                            sendSample(Maneuver.TURN_RIGHT, 300, holdSeconds = 60)
                            stopFrameRequested = false
                            report = report.copy(arrowAppeared = SetupObservation.NOT_RUN, stopFrameVisual = SetupObservation.NOT_RUN)
                        }
                    ) { Text("1. Show a right-turn arrow") }
                    ObservationRow(
                        selected = report.arrowAppeared,
                        onSelect = { obs ->
                            report = report.copy(
                                arrowAppeared = obs,
                                stopFrameVisual = if (obs != SetupObservation.PASS) SetupObservation.INCONCLUSIVE else report.stopFrameVisual
                            )
                        }
                    )
                    Text("2. Turn navigation off and record whether the arrow disappeared.")
                    Button(
                        enabled = lockReason == null && report.arrowAppeared == SetupObservation.PASS,
                        onClick = {
                            coordinator.clearDiagnosticFrame()
                            stopFrameRequested = true
                        }
                    ) { Text("2. Turn navigation off") }
                    if (stopFrameRequested) {
                        ObservationRow(
                            selected = report.stopFrameVisual,
                            onSelect = { report = report.copy(stopFrameVisual = it) }
                        )
                    }
                }
                BikeSetupStep.STATUS -> {
                    Text("Optional: check whether battery and signal bars appear on your dashboard.")
                    ObservationRow(
                        selected = report.statusVisual,
                        onSelect = { report = report.copy(statusVisual = it) }
                    )
                }
                BikeSetupStep.RECONNECT -> {
                    Text("Turn the ignition off for 10 seconds, then back on, and note whether the app reconnects.")
                    ObservationRow(
                        selected = report.reconnect,
                        onSelect = { report = report.copy(reconnect = it) }
                    )
                }
                BikeSetupStep.REPORT -> {
                    Text("Result: ${report.verdict}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("After a ride (optional):", fontWeight = FontWeight.SemiBold)
                            Text("Locked phone for 2+ min:")
                            ObservationRow(
                                selected = report.lockedPhone,
                                onSelect = { obs ->
                                    val updated = report.copy(lockedPhone = obs)
                                    report = updated
                                    rememberedId?.let { id ->
                                        scope.launch(Dispatchers.IO) { reportsStore.save(id, updated) }
                                    }
                                }
                            )
                            Text("5+ turns while moving:")
                            ObservationRow(
                                selected = report.moving,
                                onSelect = { obs ->
                                    val updated = report.copy(moving = obs)
                                    report = updated
                                    rememberedId?.let { id ->
                                        scope.launch(Dispatchers.IO) { reportsStore.save(id, updated) }
                                    }
                                }
                            )
                        }
                    }
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = report.shareText(),
                            modifier = Modifier.padding(12.dp),
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "ClusterNav dashboard report")
                                putExtra(Intent.EXTRA_TEXT, report.shareText())
                            }
                            try {
                                context.startActivity(Intent.createChooser(send, "Share report"))
                            } catch (_: Exception) {
                            }
                        }) { Text("Share report") }
                        OutlinedButton(onClick = {
                            try {
                                context.startActivity(Intent(Intent.ACTION_VIEW, BikeSetupCatalog.REPORT_FORM_URL.toUri()))
                            } catch (_: Exception) {
                            }
                        }) { Text("Open form") }
                    }
                    OutlinedButton(onClick = {
                        step = BikeSetupStep.PARKED
                        stopFrameRequested = false
                        clearRequestId = null
                        report = BikeCapabilityReport(
                            appVersion = BuildConfig.VERSION_NAME,
                            statusProfile = coordinator.statusProfile?.name?.lowercase(Locale.ROOT),
                            dateEpochMs = System.currentTimeMillis()
                        )
                    }) { Text("Start over") }
                }
            }

            if (step != BikeSetupStep.REPORT) {
                Button(
                    enabled = !(step == BikeSetupStep.PARKED && lockReason != null),
                    onClick = {
                        message = null
                        when (step) {
                            BikeSetupStep.PARKED -> if (lockReason != null || coordinator.session != null) {
                                message = lockReason ?: "End the active ride before running the bike check."
                                return@Button
                            }
                        BikeSetupStep.CONNECT -> {
                            val ready = state as? BikeLinkState.Ready ?: run {
                                message = "Connect to the bike on the Bike tab first."
                                return@Button
                            }
                            report = report.copy(
                                gatt = SetupObservation.PASS,
                                writeMode = if (ready.info.navigationWriteMode == WriteMode.WITH_RESPONSE) "acknowledged" else "unacknowledged",
                                maximumWrite = ready.info.maximumWriteLength,
                                statusProfile = coordinator.statusProfile?.name?.lowercase(Locale.ROOT),
                                dashboard = connected?.profile?.id?.raw,
                                model = connected?.modelName ?: connected?.profile?.name,
                                osVersion = "Android ${Build.VERSION.RELEASE}",
                                phone = Build.MODEL
                            )
                        }
                        BikeSetupStep.CLEAR -> {
                            refreshClear()
                            if (report.clearTransport == SetupObservation.NOT_RUN) {
                                message = if (clearRequestId == null) "Send the clear first." else "Waiting for the bike to answer."
                                return@Button
                            }
                        }
                        BikeSetupStep.SAMPLES -> {
                            if (BikeSetupCatalog.samples.any { (report.samples[it.id] ?: SetupObservation.NOT_RUN) == SetupObservation.NOT_RUN }) {
                                message = "Record what the dashboard showed for every sample."
                                return@Button
                            }
                        }
                        BikeSetupStep.STOP_FRAME -> {
                            if (report.arrowAppeared == SetupObservation.NOT_RUN) {
                                message = "Show the arrow and record whether you saw it."
                                return@Button
                            }
                            if (report.arrowAppeared == SetupObservation.PASS && report.stopFrameVisual == SetupObservation.NOT_RUN) {
                                message = "Turn navigation off and record whether the arrow disappeared."
                                return@Button
                            }
                            coordinator.stopDiagnosticFrame()
                        }
                        else -> Unit
                    }
                    val next = BikeSetupStep.entries.getOrNull(step.ordinal + 1) ?: return@Button
                    step = next
                    if (next == BikeSetupStep.REPORT) {
                        val updated = report.copy(dateEpochMs = System.currentTimeMillis())
                        report = updated
                        rememberedId?.let { id ->
                            scope.launch(Dispatchers.IO) { reportsStore.save(id, updated) }
                        }
                    }
                }) { Text("Next") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ObservationRow(selected: SetupObservation, onSelect: (SetupObservation) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        SetupObservation.entries.forEach { obs ->
            FilterChip(
                selected = selected == obs,
                onClick = { onSelect(obs) },
                label = { Text(obs.label) }
            )
        }
    }
}
