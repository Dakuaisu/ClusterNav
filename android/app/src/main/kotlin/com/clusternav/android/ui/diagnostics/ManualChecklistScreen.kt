package com.clusternav.android.ui.diagnostics

import android.content.Context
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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.clusternav.android.BuildConfig
import com.clusternav.android.ble.BikeLinkController
import com.clusternav.core.domain.ClusterGATT
import com.clusternav.core.protocol.GeneralStatusProfile
import com.clusternav.core.session.SessionCoordinator
import com.clusternav.core.setup.ManualChecklistCatalog
import kotlinx.coroutines.delay
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.time.Duration.Companion.seconds

private const val PREF_KEY = "manual_checklist_results"

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ManualChecklistScreen(
    bikeLink: BikeLinkController,
    coordinator: SessionCoordinator,
    onBack: () -> Unit,
    lockReason: String? = null
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("clusternav_prefs", Context.MODE_PRIVATE) }
    val json = remember { Json { ignoreUnknownKeys = true } }
    val state by bikeLink.state.collectAsStateWithLifecycle()
    val effectiveLock = lockReason ?: if (coordinator.session != null) "End the active ride to send bench commands." else null
    val profile = coordinator.statusProfile ?: GeneralStatusProfile.LEGACY_55
    val sections = remember(profile) { ManualChecklistCatalog.sections(profile) }
    var results by remember {
        mutableStateOf(
            prefs.getString(PREF_KEY, null)?.let {
                runCatching { json.decodeFromString<Map<String, ManualChecklistCatalog.Result>>(it) }.getOrNull()
            }.orEmpty()
        )
    }
    var dirty by remember { mutableStateOf(false) }

    fun persist(updated: Map<String, ManualChecklistCatalog.Result>) {
        results = updated
        dirty = true
    }

    LaunchedEffect(results, dirty) {
        if (!dirty) return@LaunchedEffect
        delay(400L)
        prefs.edit { putString(PREF_KEY, json.encodeToString(results)) }
        dirty = false
    }

    val (gatePassed, gateTotal) = ManualChecklistCatalog.releaseGateSummary(sections, results)

    DisposableEffect(coordinator) {
        onDispose {
            if (dirty) {
                prefs.edit { putString(PREF_KEY, json.encodeToString(results)) }
                dirty = false
            }
            coordinator.setStatusPaused("manual_checklist", false)
            coordinator.stopDiagnosticFrame()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Manual checklist") },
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
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Release gate: $gatePassed / $gateTotal", fontWeight = FontWeight.SemiBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            val report = ManualChecklistCatalog.formatReport(
                                sections, results, BuildConfig.VERSION_NAME, coordinator.statusProfile, ""
                            )
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "ClusterNav manual checklist")
                                putExtra(Intent.EXTRA_TEXT, report)
                            }
                            try {
                                context.startActivity(Intent.createChooser(send, "Share checklist report"))
                            } catch (_: Exception) {
                            }
                        }) { Text("Export") }
                        OutlinedButton(onClick = { persist(emptyMap()) }) { Text("Reset") }
                    }
                }
            }
            sections.forEach { section ->
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(section.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(section.footer, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                items(section.checks, key = { it.id }) { check ->
                    val current = results[check.id] ?: ManualChecklistCatalog.Result()
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(check.title, fontWeight = FontWeight.Medium)
                            Text(check.expected, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            check.howTo?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                            if (check.presets.isNotEmpty()) {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    check.presets.forEach { preset ->
                                        OutlinedButton(
                                            enabled = state.isReady && effectiveLock == null,
                                            onClick = {
                                                if (effectiveLock != null) return@OutlinedButton
                                                if (preset.target == ClusterGATT.NAVIGATION) {
                                                    coordinator.showDiagnosticFrame(preset.bytes, 5.seconds)
                                                } else {
                                                    if (preset.target == ClusterGATT.GENERAL_STATUS) {
                                                        coordinator.setStatusPaused("manual_checklist", true)
                                                    }
                                                    bikeLink.rawWrite(preset.bytes, preset.target, true)
                                                }
                                            }
                                        ) { Text(preset.name) }
                                    }
                                }
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                ManualChecklistCatalog.Outcome.entries.forEach { outcome ->
                                    FilterChip(
                                        selected = current.outcome == outcome,
                                        onClick = { persist(results + (check.id to current.copy(outcome = outcome))) },
                                        label = { Text(outcome.label) }
                                    )
                                }
                            }
                            OutlinedTextField(
                                value = current.note,
                                onValueChange = { persist(results + (check.id to current.copy(note = it))) },
                                label = { Text("Notes") },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true
                            )
                        }
                    }
                }
            }
        }
    }
}
