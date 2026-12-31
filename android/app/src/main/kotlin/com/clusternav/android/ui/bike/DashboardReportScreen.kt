package com.clusternav.android.ui.bike

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.clusternav.android.ble.DashboardInspector

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardReportScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val inspector = remember { DashboardInspector(context.applicationContext, scope) }
    val step by inspector.step.collectAsStateWithLifecycle()
    val devices by inspector.devices.collectAsStateWithLifecycle()
    var pendingDevice by remember { mutableStateOf<DashboardInspector.Device?>(null) }

    val btPermissions = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val device = pendingDevice
        pendingDevice = null
        if (grants.values.all { it }) {
            if (device != null) inspector.read(device) else inspector.scan()
        }
    }
    fun hasBtPermissions(): Boolean = btPermissions.all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    DisposableEffect(Unit) {
        onDispose { inspector.stop() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Unsupported dashboard") },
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
            item {
                Text(
                    "Reads your dashboard's list of Bluetooth services without writing or subscribing to anything, with serial numbers masked.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        if (hasBtPermissions()) {
                            inspector.scan()
                        } else {
                            pendingDevice = null
                            permissionLauncher.launch(btPermissions)
                        }
                    }) {
                        Text("Look for dashboards")
                    }
                    if (step == DashboardInspector.Step.Scanning || step == DashboardInspector.Step.Reading) {
                        OutlinedButton(onClick = { inspector.stop() }) { Text("Stop") }
                    }
                }
            }
            when (val s = step) {
                DashboardInspector.Step.Scanning -> item { Text("Scanning (up to 30 s)…") }
                DashboardInspector.Step.Reading -> item { Text("Reading services (up to 20 s)…") }
                is DashboardInspector.Step.Failed -> item {
                    Text(s.reason, color = MaterialTheme.colorScheme.error)
                }
                is DashboardInspector.Step.Done -> {
                    item {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = s.reportJson,
                                modifier = Modifier.padding(12.dp),
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                    item {
                        Button(onClick = {
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "ClusterNav unsupported dashboard report")
                                putExtra(Intent.EXTRA_TEXT, s.reportJson)
                            }
                            runCatching { context.startActivity(Intent.createChooser(send, "Share report")) }
                        }) { Text("Share report") }
                    }
                }
                DashboardInspector.Step.Idle -> Unit
            }
            if (devices.isNotEmpty() && step !is DashboardInspector.Step.Done) {
                items(devices, key = { it.id }) { dev ->
                    Card(
                        onClick = {
                            if (hasBtPermissions()) {
                                inspector.read(dev)
                            } else {
                                pendingDevice = dev
                                permissionLauncher.launch(btPermissions)
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(dev.name, fontWeight = FontWeight.Medium)
                            Text("${dev.rssi} dBm · ${dev.services.size} advertised service(s)", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}
