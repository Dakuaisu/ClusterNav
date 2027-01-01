package com.clusternav.android.ui.bike

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BluetoothConnected
import androidx.compose.material.icons.rounded.BluetoothDisabled
import androidx.compose.material.icons.rounded.SignalCellular4Bar
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.clusternav.android.ble.AndroidBleLink
import com.clusternav.android.ble.BikeLinkController
import com.clusternav.android.ble.DiscoveredBike
import com.clusternav.android.ble.writeModeLabel
import com.clusternav.core.domain.BikeLinkFailure
import com.clusternav.core.domain.BikeLinkState
import com.clusternav.core.domain.BluetoothUnavailableReason
import com.clusternav.core.drivers.ClusterDriverId
import com.clusternav.core.drivers.TVSModel
import com.clusternav.core.protocol.GeneralStatusProfile
import com.clusternav.core.session.SessionCoordinator

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BikeScreen(
    bikeLink: BikeLinkController,
    coordinator: SessionCoordinator,
    onOpenBikeCheck: () -> Unit = {},
    onOpenUnsupportedReport: () -> Unit = {},
    onOpenHandlebarButtons: () -> Unit = {},
    onOpenGarage: (() -> Unit)? = null,
    garageDueCount: Int = 0,
    reportsStore: BikeReportsStore? = null,
    extraFooter: @Composable () -> Unit = {}
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("clusternav_prefs", android.content.Context.MODE_PRIVATE) }
    val state by bikeLink.state.collectAsStateWithLifecycle()
    val discovered by bikeLink.discovered.collectAsStateWithLifecycle()
    val connected by bikeLink.connectedBike.collectAsStateWithLifecycle()
    val rememberedId by bikeLink.rememberedBikeId.collectAsStateWithLifecycle()
    val rememberedName by bikeLink.rememberedBikeName.collectAsStateWithLifecycle()
    val selectedTvs by bikeLink.selectedTvsModel.collectAsStateWithLifecycle()
    val reportsFlow = remember(reportsStore) { reportsStore?.reports ?: kotlinx.coroutines.flow.MutableStateFlow(emptyMap()) }
    val allReports by reportsFlow.collectAsStateWithLifecycle()
    LaunchedEffect(reportsStore) {
        if (reportsStore != null) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                reportsStore.load()
            }
        }
    }
    val savedReport = rememberedId?.let { allReports[it] }
    var showForgetDialog by remember { mutableStateOf(false) }
    var pinInput by remember { mutableStateOf("") }
    val activeStatusProfile by coordinator.statusProfileFlow.collectAsStateWithLifecycle()
    val statusEnabled = activeStatusProfile != null

    val requiredPermissions = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        bikeLink.refreshAvailability()
        if (grants.values.all { it }) {
            bikeLink.startScan()
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "Bike",
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.semantics { heading() }
            )
        }

        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(
                            imageVector = when (state) {
                                is BikeLinkState.Ready -> Icons.Rounded.BluetoothConnected
                                is BikeLinkState.Unavailable -> Icons.Rounded.BluetoothDisabled
                                else -> Icons.Rounded.Bluetooth
                            },
                            contentDescription = null,
                            tint = if (state.isReady) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = when (val s = state) {
                                    is BikeLinkState.Ready -> connected?.name ?: "Connected"
                                    BikeLinkState.Scanning -> "Scanning for motorcycles…"
                                    BikeLinkState.Connecting -> "Connecting…"
                                    BikeLinkState.Discovering -> "Checking dashboard…"
                                    is BikeLinkState.Reconnecting -> "Reconnecting (attempt ${s.attempt})…"
                                    is BikeLinkState.NeedsCode -> if (s.wasWrong) "Wrong code — try again" else "Enter Tripper pairing code"
                                    BikeLinkState.CheckingCode -> "Checking pairing code…"
                                    BikeLinkState.NeedsModel -> "Select your TVS model"
                                    is BikeLinkState.Unavailable -> unavailableTitle(s.reason)
                                    is BikeLinkState.Failed -> failureTitle(s.failure)
                                    BikeLinkState.Idle -> "Bike not connected"
                                },
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = when (val s = state) {
                                    is BikeLinkState.Ready -> {
                                        val info = connected
                                        val exp = if (info?.profile?.isExperimental == true) " (experimental)" else ""
                                        val rssiText = info?.rssi?.let { " · $it dBm" }.orEmpty()
                                        "${info?.profile?.name ?: "Bajaj"}$exp · ${writeModeLabel(s.info.navigationWriteMode)} · ${s.info.maximumWriteLength} B$rssiText"
                                    }
                                    is BikeLinkState.Unavailable -> unavailableBody(s.reason)
                                    is BikeLinkState.Failed -> failureBody(s.failure)
                                    BikeLinkState.Idle -> rememberedName?.let { "Last bike: $it" }
                                        ?: "Close the bike maker's app and disconnect other phones before scanning."
                                    else -> "Keep the phone close to the dashboard while parked."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (state == BikeLinkState.Scanning || state == BikeLinkState.Connecting || state == BikeLinkState.Discovering) {
                            CircularProgressIndicator(modifier = Modifier.width(24.dp).height(24.dp), strokeWidth = 2.dp)
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    when (val s = state) {
                        is BikeLinkState.Ready -> {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { bikeLink.disconnect() }) { Text("Disconnect") }
                                OutlinedButton(onClick = onOpenBikeCheck) { Text("Check this bike") }
                                OutlinedButton(onClick = { showForgetDialog = true }) { Text("Forget bike") }
                            }
                        }
                        is BikeLinkState.NeedsCode -> {
                            OutlinedTextField(
                                value = pinInput,
                                onValueChange = { if (it.length <= 6 && it.all(Char::isDigit)) pinInput = it },
                                label = { Text("6-digit code shown on Tripper Pod") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    enabled = pinInput.length == 6,
                                    onClick = { bikeLink.submitPairingCode(pinInput) }
                                ) { Text("Pair Tripper Pod") }
                                OutlinedButton(onClick = { bikeLink.disconnect() }) { Text("Cancel") }
                                if (rememberedName != null) {
                                    OutlinedButton(onClick = { showForgetDialog = true }) { Text("Forget bike") }
                                }
                            }
                        }
                        BikeLinkState.NeedsModel -> {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                TVSModel.entries.forEach { model ->
                                    FilterChip(
                                        selected = selectedTvs == model,
                                        onClick = { bikeLink.selectTvsModel(model) },
                                        label = { Text(model.displayName) }
                                    )
                                }
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { bikeLink.disconnect() }) { Text("Cancel") }
                                if (rememberedName != null) {
                                    OutlinedButton(onClick = { showForgetDialog = true }) { Text("Forget bike") }
                                }
                            }
                        }
                        is BikeLinkState.Connecting,
                        BikeLinkState.Discovering,
                        is BikeLinkState.Reconnecting,
                        BikeLinkState.CheckingCode -> {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { bikeLink.disconnect() }) { Text("Cancel") }
                                if (rememberedName != null) {
                                    OutlinedButton(onClick = { showForgetDialog = true }) { Text("Forget bike") }
                                }
                            }
                        }
                        is BikeLinkState.Unavailable -> {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                when (s.reason) {
                                    BluetoothUnavailableReason.UNAUTHORIZED -> Button(
                                        onClick = { permissionLauncher.launch(requiredPermissions) }
                                    ) { Text("Allow Bluetooth") }
                                    BluetoothUnavailableReason.POWERED_OFF -> Button(
                                        onClick = {
                                            try {
                                                context.startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                                            } catch (_: SecurityException) {
                                                permissionLauncher.launch(requiredPermissions)
                                            } catch (_: Exception) {
                                            }
                                        }
                                    ) { Text("Turn on Bluetooth") }
                                    BluetoothUnavailableReason.UNSUPPORTED -> OutlinedButton(
                                        onClick = {
                                            try {
                                                context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                                            } catch (_: Exception) {
                                            }
                                        }
                                    ) { Text("Open Bluetooth settings") }
                                    BluetoothUnavailableReason.RESETTING -> Unit
                                }
                                if (rememberedName != null) {
                                    OutlinedButton(onClick = { showForgetDialog = true }) { Text("Forget bike") }
                                }
                            }
                        }
                        BikeLinkState.Scanning -> {
                            OutlinedButton(onClick = { bikeLink.stopScan() }) { Text("Stop scanning") }
                        }
                        else -> {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { permissionLauncher.launch(requiredPermissions) }) {
                                    Text("Scan for bike")
                                }
                                if (rememberedName != null) {
                                    OutlinedButton(onClick = { bikeLink.reconnectRemembered() }) {
                                        Text("Connect")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        val info = connected
        if (info != null && info.profile.id == ClusterDriverId.BAJAJ_OTC) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Phone battery and network on the dashboard", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                if (info.isColourBajaj) "Off by default on colour Bajaj dashboards until you try it."
                                else "On by default for one-colour Bajaj dashboards (legacy 55 B packet, sent every second).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = statusEnabled,
                            onCheckedChange = { enabled ->
                                prefs.edit { putBoolean(AndroidBleLink.KEY_STATUS_DISABLED_BY_USER, !enabled) }
                                coordinator.statusProfile = if (enabled) GeneralStatusProfile.LEGACY_55 else null
                            }
                        )
                    }
                }
            }
        }

        if (info != null && info.profile.isExperimental) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Experimental dashboard", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        Text(
                            when (info.profile.id) {
                                ClusterDriverId.HERO_XPULSE -> "The Hero Xpulse 210 keeps its last arrow if Bluetooth stops. Check this bike while parked."
                                ClusterDriverId.OPEN_HUD -> "Open HUD takes the place of your bike's dashboard (one device at a time). The link is not encrypted."
                                ClusterDriverId.HONDA -> "Delete the previous phone pairing on the Honda dashboard first. RoadSync must be paired again to go back."
                                ClusterDriverId.TRIPPER_POD -> "Not yet tried on a real Tripper Pod with this app."
                                else -> "Built from published protocol details and not yet confirmed on a real bike with this app."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (info.profile.reportsButtons) {
                                OutlinedButton(onClick = onOpenHandlebarButtons) { Text("Dashboard buttons") }
                            }
                            if (info.profile.answersOnPhone) {
                                OutlinedButton(onClick = { bikeLink.requestPairingCodeAgain() }) { Text("Enter code again") }
                            }
                        }
                    }
                }
            }
        }

        if (discovered.isNotEmpty()) {
            item {
                Text(
                    text = "Nearby devices",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp).semantics { heading() }
                )
            }
            items(discovered, key = { it.id }) { bike ->
                DiscoveredBikeRow(bike = bike, onClick = { bikeLink.connect(bike.id) })
            }
        }

        item {
            extraFooter()
        }

        if (savedReport != null) {
            item {
                val dateText = remember(savedReport.dateEpochMs) {
                    java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM)
                        .format(java.util.Date(savedReport.dateEpochMs))
                }
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text("Saved bike check", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                "${savedReport.verdict} · $dateText",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedButton(onClick = onOpenBikeCheck) {
                            Text("View")
                        }
                    }
                }
            }
        }

        if (onOpenGarage != null) {
            item {
                OutlinedButton(onClick = onOpenGarage, modifier = Modifier.fillMaxWidth()) {
                    Text(if (garageDueCount > 0) "Garage ($garageDueCount service due)" else "Garage")
                }
            }
        }

        item {
            OutlinedButton(onClick = onOpenHandlebarButtons, modifier = Modifier.fillMaxWidth()) {
                Text("Handlebar & dashboard buttons")
            }
        }

        item {
            OutlinedButton(onClick = onOpenUnsupportedReport, modifier = Modifier.fillMaxWidth()) {
                Text("My dashboard isn't supported")
            }
        }
    }

    if (showForgetDialog) {
        AlertDialog(
            onDismissRequest = { showForgetDialog = false },
            title = { Text("Forget this bike?") },
            text = { Text("ClusterNav will disconnect, remove saved pairing keys and forget this Bluetooth device.") },
            confirmButton = {
                TextButton(onClick = {
                    showForgetDialog = false
                    bikeLink.forgetBike()
                }) { Text("Forget") }
            },
            dismissButton = {
                TextButton(onClick = { showForgetDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun DiscoveredBikeRow(bike: DiscoveredBike, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(Icons.Rounded.Bluetooth, contentDescription = null)
            Column(modifier = Modifier.weight(1f)) {
                Text(bike.name, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                val profileLabel = if (bike.guessedProfile.isExperimental) {
                    "${bike.guessedProfile.name} (experimental)"
                } else {
                    bike.guessedProfile.name
                }
                Text(
                    text = profileLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(Icons.Rounded.SignalCellular4Bar, contentDescription = null)
            Text("${bike.rssi} dBm", style = MaterialTheme.typography.labelMedium)
        }
    }
}

private fun unavailableTitle(reason: BluetoothUnavailableReason): String = when (reason) {
    BluetoothUnavailableReason.POWERED_OFF -> "Bluetooth is off"
    BluetoothUnavailableReason.UNAUTHORIZED -> "Bluetooth permission needed"
    BluetoothUnavailableReason.UNSUPPORTED -> "Bluetooth LE unavailable"
    BluetoothUnavailableReason.RESETTING -> "Bluetooth is restarting"
}

private fun unavailableBody(reason: BluetoothUnavailableReason): String = when (reason) {
    BluetoothUnavailableReason.POWERED_OFF -> "Turn on Bluetooth to connect to your motorcycle dashboard."
    BluetoothUnavailableReason.UNAUTHORIZED -> "ClusterNav uses Bluetooth only to talk to your motorcycle dashboard."
    BluetoothUnavailableReason.UNSUPPORTED -> "This device does not support Bluetooth Low Energy."
    BluetoothUnavailableReason.RESETTING -> "Wait a moment and try again."
}

private fun failureTitle(failure: BikeLinkFailure): String = when (failure) {
    BikeLinkFailure.ServiceNotFound -> "Unsupported dashboard"
    is BikeLinkFailure.CharacteristicNotFound -> "Dashboard channel missing"
    is BikeLinkFailure.CharacteristicNotWritable -> "Dashboard channel not writable"
    is BikeLinkFailure.WriteLengthTooSmall -> "Bluetooth write size too small"
    BikeLinkFailure.ConnectTimeout -> "Connection timed out"
    is BikeLinkFailure.Refused -> "Dashboard refused connection"
    is BikeLinkFailure.GaveUp -> "Could not reconnect"
}

private fun failureBody(failure: BikeLinkFailure): String = when (failure) {
    BikeLinkFailure.ServiceNotFound -> "The device does not expose a supported navigation service."
    is BikeLinkFailure.CharacteristicNotFound -> "Missing characteristic ${failure.uuid}."
    is BikeLinkFailure.CharacteristicNotWritable -> "Characteristic ${failure.uuid} cannot be written."
    is BikeLinkFailure.WriteLengthTooSmall -> "Requires ${failure.required} bytes; only ${failure.available} available."
    BikeLinkFailure.ConnectTimeout -> "Check that ignition is on and no other phone is connected."
    is BikeLinkFailure.Refused -> failure.reason
    is BikeLinkFailure.GaveUp -> "Stopped retrying after ${failure.attempts} attempts."
}
