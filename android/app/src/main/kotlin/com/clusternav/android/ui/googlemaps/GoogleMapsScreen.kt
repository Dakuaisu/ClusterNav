package com.clusternav.android.ui.googlemaps

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.core.content.ContextCompat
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
    val navState by bridge.state.collectAsStateWithLifecycle()
    val relayActive by bridge.isRunning.collectAsStateWithLifecycle()
    val storageProblem by bridge.problem.collectAsStateWithLifecycle()
    val fgsRefusal by RideForegroundService.refusalReason.collectAsStateWithLifecycle()
    var accessGranted by remember { mutableStateOf(NotificationAccessHelper.isGranted(context)) }
    var showNotificationRationale by remember { mutableStateOf(false) }
    var settingsLaunchError by remember { mutableStateOf<String?>(null) }

    fun beginGoogleMapsMode() {
        bridge.start()
        if (bridge.isRunning.value) {
            RideForegroundService.start(
                context,
                "Google Maps mode active",
                "Waiting for Google Maps navigation"
            )
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        beginGoogleMapsMode()
    }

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
                        "ClusterNav listens only to Google Maps."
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
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        }.onSuccess {
                            settingsLaunchError = null
                        }.onFailure {
                            settingsLaunchError = "Couldn't open Android notification settings on this device."
                        }
                    }) {
                        Text("Open Android settings")
                    }
                    settingsLaunchError?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val detail = navState.statusDetail ?: "Waiting for Google Maps"
                Text(
                    text = detail,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                val step = navState.snapshot?.step
                if (step != null) {
                    val stepLine = "${com.clusternav.android.ui.ride.formatDistance(step.distanceMetres)} · ${com.clusternav.android.ui.ride.maneuverLabel(step.maneuver, step.roundaboutExit)}${step.roadText?.takeIf { it.isNotBlank() }?.let { " onto $it" }.orEmpty()}"
                    if (!detail.equals(stepLine, ignoreCase = true)) {
                        Text(
                            text = stepLine,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!relayActive) {
                        Button(
                            enabled = accessGranted,
                            onClick = {
                                val missing = buildList {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                                        PackageManager.PERMISSION_GRANTED
                                    ) {
                                        add(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                                        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) !=
                                        PackageManager.PERMISSION_GRANTED
                                    ) {
                                        add(Manifest.permission.BLUETOOTH_CONNECT)
                                    }
                                }
                                if (missing.isNotEmpty()) {
                                    showNotificationRationale = true
                                } else {
                                    beginGoogleMapsMode()
                                }
                            }
                        ) { Text("Start Google Maps mode") }
                    } else {
                        Button(onClick = {
                            bridge.stop()
                            RideForegroundService.stop(context)
                        }) { Text("Stop") }
                    }
                }
            }
        }

        TurnIconCaptureCard(bridge = bridge)
        storageProblem?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        fgsRefusal?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }

    if (showNotificationRationale) {
        val permsToRequest = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
        }
        AlertDialog(
            onDismissRequest = {
                showNotificationRationale = false
            },
            title = { Text("Allow notifications and Bluetooth") },
            text = {
                Text("Shows Google Maps mode status and keeps the Bluetooth dashboard link active while your phone is locked.")
            },
            confirmButton = {
                Button(onClick = {
                    showNotificationRationale = false
                    if (permsToRequest.isNotEmpty()) {
                        notificationPermissionLauncher.launch(permsToRequest.toTypedArray())
                    } else {
                        beginGoogleMapsMode()
                    }
                }) {
                    Text("Allow")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showNotificationRationale = false
                    beginGoogleMapsMode()
                }) {
                    Text("Not now")
                }
            }
        )
    }
}
