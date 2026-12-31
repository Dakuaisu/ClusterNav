package com.clusternav.android.ui.bike

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import androidx.core.net.toUri
import android.os.Build
import com.clusternav.android.MainActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.parked.ParkedBikeCoordinator
import com.clusternav.android.persistence.ParkedBikeStore
import com.clusternav.android.persistence.RideSettingsStore
import com.clusternav.core.domain.RideClock
import kotlinx.coroutines.flow.MutableStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ParkedBikeSection(
    parkedStore: ParkedBikeStore,
    locationSource: AndroidLocationSource,
    settingsStore: RideSettingsStore,
    clock: RideClock,
    coordinator: ParkedBikeCoordinator? = null
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val parked by parkedStore.parked.collectAsStateWithLifecycle()
    val problem by parkedStore.problem.collectAsStateWithLifecycle()
    val settings by settingsStore.settings.collectAsStateWithLifecycle()
    val isLocatingFlow = remember(coordinator) { coordinator?.isLocating ?: MutableStateFlow(false) }
    val isLocating by isLocatingFlow.collectAsStateWithLifecycle()
    val latestSample by locationSource.latestSample.collectAsStateWithLifecycle()
    var bgGranted by remember { mutableStateOf(locationSource.hasBackgroundPermission()) }
    var showBgDisclosure by remember { mutableStateOf(false) }
    val timeFmt = remember { SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()) }

    val bgPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        bgGranted = granted || locationSource.hasBackgroundPermission()
        settingsStore.update { it.copy(parkedBackgroundSave = bgGranted) }
    }
    val finePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        locationSource.refreshPermission()
        if (locationSource.hasFinePermission()) {
            bgPermissionLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                bgGranted = locationSource.hasBackgroundPermission()
                if (settingsStore.settings.value.parkedBackgroundSave && !bgGranted) {
                    settingsStore.update { it.copy(parkedBackgroundSave = false) }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Parked bike", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            val current = parked
            if (current != null) {
                Text(
                    String.format(Locale.ROOT, "%.5f, %.5f", current.coordinate.latitude, current.coordinate.longitude),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                val accText = current.accuracyMetres?.let { " · ±${it.toInt()} m" }.orEmpty()
                Text(
                    "Saved ${timeFmt.format(Date(current.savedAtMs))} · ${if (current.automatic) "automatic" else "manual"}$accText",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (current.connectedSince) {
                    Text(
                        "Your bike connected since this spot was saved — it may have moved.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val geoIntent = Intent(
                            Intent.ACTION_VIEW,
                            String.format(
                                Locale.ROOT,
                                "geo:%f,%f?q=%f,%f(Parked%%20bike)",
                                current.coordinate.latitude,
                                current.coordinate.longitude,
                                current.coordinate.latitude,
                                current.coordinate.longitude
                            ).toUri()
                        )
                        val externalHandlers = runCatching {
                            context.packageManager.queryIntentActivities(geoIntent, 0)
                                .any { it.activityInfo?.packageName != context.packageName }
                        }.getOrDefault(false)
                        if (externalHandlers) {
                            val chooser = Intent.createChooser(geoIntent, "Walk back to parked bike").apply {
                                putExtra(
                                    Intent.EXTRA_EXCLUDE_COMPONENTS,
                                    arrayOf(ComponentName(context, MainActivity::class.java))
                                )
                            }
                            runCatching { context.startActivity(chooser) }
                        } else {
                            val webUri = String.format(
                                Locale.ROOT,
                                "https://www.openstreetmap.org/?mlat=%f&mlon=%f#map=18/%f/%f",
                                current.coordinate.latitude,
                                current.coordinate.longitude,
                                current.coordinate.latitude,
                                current.coordinate.longitude
                            ).toUri()
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, webUri)) }
                        }
                    }) {
                        Text("Walk back")
                    }
                    TextButton(onClick = { parkedStore.clear() }) {
                        Text("Clear")
                    }
                }
            } else {
                Text(
                    "No parked spot saved yet. ClusterNav saves it automatically when the bike disconnects after you stop.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            problem?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }

            OutlinedButton(
                onClick = {
                    if (coordinator != null) {
                        coordinator.saveHere()
                    } else {
                        val coord = latestSample?.coordinate ?: return@OutlinedButton
                        parkedStore.saveManual(coord, clock.wallNowMs)
                    }
                },
                enabled = !isLocating && (coordinator != null || latestSample != null)
            ) {
                if (isLocating) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text("Save where it's parked")
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Save automatically", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Remember the spot when your bike disconnects.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = settings.parkedAutoSave,
                    onCheckedChange = { enabled -> settingsStore.update { it.copy(parkedAutoSave = enabled) } }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Save with the phone locked too", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Uses background location only when the bike disconnects so the parked spot can be saved with the screen off.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = settings.parkedBackgroundSave && bgGranted,
                    onCheckedChange = { enabled ->
                        if (!enabled) {
                            settingsStore.update { it.copy(parkedBackgroundSave = false) }
                        } else if (!locationSource.hasBackgroundPermission()) {
                            showBgDisclosure = true
                        } else {
                            bgGranted = true
                            settingsStore.update { it.copy(parkedBackgroundSave = true) }
                        }
                    }
                )
            }
        }
    }

    if (showBgDisclosure) {
        AlertDialog(
            onDismissRequest = { showBgDisclosure = false },
            title = { Text("Allow background location?") },
            text = {
                Text("ClusterNav only reads background location briefly when your motorcycle disconnects while the phone is locked, so it can save where you parked. It never sends this spot anywhere.")
            },
            confirmButton = {
                Button(onClick = {
                    showBgDisclosure = false
                    if (!locationSource.hasFinePermission()) {
                        finePermissionLauncher.launch(
                            arrayOf(
                                Manifest.permission.ACCESS_FINE_LOCATION,
                                Manifest.permission.ACCESS_COARSE_LOCATION
                            )
                        )
                    } else {
                        bgPermissionLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                    }
                }) { Text("Allow") }
            },
            dismissButton = {
                TextButton(onClick = { showBgDisclosure = false }) { Text("Not now") }
            }
        )
    }
}
