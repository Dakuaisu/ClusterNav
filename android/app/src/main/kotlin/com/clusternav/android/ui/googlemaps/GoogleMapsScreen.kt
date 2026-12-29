package com.clusternav.android.ui.googlemaps

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.clusternav.android.googlemaps.GoogleMapsBridge
import com.clusternav.android.googlemaps.NotificationAccessHelper
import com.clusternav.android.service.RideForegroundService
import com.clusternav.core.domain.NavigationState

@Composable
fun GoogleMapsScreen(
    bridge: GoogleMapsBridge,
    onOpenConsent: () -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val navState by bridge.state.collectAsState()
    val captureEnabled by bridge.captureEnabled.collectAsState()
    val captureCount by bridge.captureCount.collectAsState()
    var accessGranted by remember { mutableStateOf(NotificationAccessHelper.isGranted(context)) }
    var relayActive by remember { mutableStateOf(navState.state != NavigationState.Idle && navState.state != NavigationState.Stopped) }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                accessGranted = NotificationAccessHelper.isGranted(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Google Maps mode",
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.semantics { heading() }
        )
        Text(
            text = "Reads Google Maps' active navigation notification and sends the turn, distance, road and ETA to your dashboard. If a notification is removed or cannot be understood, the dashboard is cleared.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (accessGranted) "Notification access is enabled" else "Notification access is off",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = if (accessGranted) {
                        "ClusterNav listens only to com.google.android.apps.maps."
                    } else {
                        "Review the disclosure before enabling Notification Access in Android settings."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (!accessGranted) {
                    Button(onClick = onOpenConsent) {
                        Text("Allow notification access")
                    }
                } else {
                    OutlinedButton(onClick = {
                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    }) {
                        Text("Open Android settings")
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = navState.statusDetail ?: "Waiting for Google Maps",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                val step = navState.snapshot?.step
                if (step != null) {
                    Text(
                        text = "${step.distanceMetres} m · ${step.maneuver.name.lowercase().replace('_', ' ')}${step.roadText?.let { " onto $it" }.orEmpty()}",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!relayActive) {
                        Button(
                            enabled = accessGranted,
                            onClick = {
                                bridge.start()
                                RideForegroundService.start(
                                    context,
                                    "Google Maps mode active",
                                    "Waiting for Google Maps navigation"
                                )
                                relayActive = true
                            }
                        ) { Text("Start Google Maps mode") }
                    } else {
                        Button(onClick = {
                            bridge.stop()
                            RideForegroundService.stop(context)
                            relayActive = false
                        }) { Text("Stop") }
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text("Save Google Maps notifications", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            "Off by default. Saves raw Google Maps extras locally ($captureCount saved) so you can share them manually if a Maps update changes formatting.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = captureEnabled,
                        onCheckedChange = { bridge.setCaptureEnabled(it) }
                    )
                }
                if (captureCount > 0) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            val file = bridge.exportCaptureFile() ?: return@OutlinedButton
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "ClusterNav Google Maps notification capture")
                                putExtra(Intent.EXTRA_TEXT, file.readText())
                            }
                            context.startActivity(Intent.createChooser(send, "Share captured notifications"))
                        }) { Text("Share capture") }
                        OutlinedButton(onClick = { bridge.clearCapture() }) { Text("Delete") }
                    }
                }
            }
        }
    }
}
