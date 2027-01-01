package com.clusternav.android.ui.safety

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.net.toUri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.clusternav.android.safety.CrashEmergencyDetails
import com.clusternav.android.safety.CrashEmergencyStore
import com.clusternav.android.safety.CrashIncident
import com.clusternav.android.safety.CrashIncidentPhase
import com.clusternav.android.safety.CrashMotionStatus
import com.clusternav.android.safety.CrashWatch
import com.clusternav.android.ui.theme.LocalRideSemanticColors
import com.clusternav.android.ui.theme.RidePalette

@Composable
fun CrashAlertScreen(
    incident: CrashIncident,
    emergencyDetails: CrashEmergencyDetails,
    notificationProblem: String?,
    groupActive: Boolean,
    onOkay: () -> Unit,
    onRequestGroupHelp: () -> Unit,
    isDeviceLocked: Boolean = (LocalContext.current.getSystemService(android.content.Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager)?.isKeyguardLocked == true
) {
    val context = LocalContext.current
    val semantic = LocalRideSemanticColors.current
    var confirmsCall by remember { mutableStateOf(false) }

    BackHandler(enabled = true) {
        if (incident.phase == CrashIncidentPhase.REHEARSAL_FINISHED) onOkay()
    }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Scaffold(
            bottomBar = {
                Surface(tonalElevation = 4.dp, modifier = Modifier.navigationBarsPadding()) {
                    Button(
                        onClick = onOkay,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp)
                            .heightIn(min = 76.dp)
                    ) {
                        Text(
                            text = if (incident.phase == CrashIncidentPhase.REHEARSAL_FINISHED) "Done" else "I'm OK",
                            fontSize = 26.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        ) { padding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(
                        Icons.Rounded.Warning,
                        contentDescription = null,
                        tint = semantic.warning,
                        modifier = Modifier.size(40.dp)
                    )
                    Text(
                        text = if (incident.rehearsal) "Rehearsal" else "Possible crash",
                        style = MaterialTheme.typography.headlineLarge,
                        fontWeight = FontWeight.Bold,
                        color = semantic.warning
                    )
                }

                when (incident.phase) {
                    CrashIncidentPhase.COUNTDOWN -> {
                        Text(
                            text = "${incident.remainingSeconds}",
                            fontSize = 64.sp,
                            fontWeight = FontWeight.Bold
                        )
                        if (!notificationProblem.isNullOrBlank()) {
                            Text(
                                notificationProblem,
                                style = MaterialTheme.typography.bodySmall,
                                color = semantic.warning
                            )
                        }
                        Text(
                            text = if (incident.rehearsal) {
                                "This is a rehearsal. Nothing will be sent."
                            } else {
                                "Tap I'm OK to stop the alarm. If time runs out, you can ask for help here. Nothing is sent by itself."
                            },
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                    CrashIncidentPhase.REHEARSAL_FINISHED -> {
                        Text("Rehearsal finished. Nothing was sent.", style = MaterialTheme.typography.titleLarge)
                    }
                    CrashIncidentPhase.EMERGENCY -> {
                        if (incident.helpRequested) {
                            Text(
                                "Your group was asked for help. Without signal it goes out later.",
                                style = MaterialTheme.typography.titleMedium
                            )
                        } else if (groupActive) {
                            Button(
                                onClick = onRequestGroupHelp,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = RidePalette.Danger,
                                    contentColor = Color.White
                                ),
                                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                            ) { Text("Ask my group for help", fontWeight = FontWeight.Bold) }
                        }
                        OutlinedButton(
                            onClick = { confirmsCall = true },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        ) { Text("Call ${emergencyDetails.emergencyNumber}") }
                        OutlinedButton(
                            enabled = emergencyDetails.contactNumber.isNotBlank(),
                            onClick = {
                                val sms = Intent(
                                    Intent.ACTION_SENDTO,
                                    "smsto:${emergencyDetails.contactNumber}".toUri()
                                ).apply {
                                    putExtra("sms_body", "I may need help. Please contact me. This message was prepared by ClusterNav.")
                                }
                                try {
                                    context.startActivity(sms)
                                } catch (_: Exception) {
                                }
                            },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        ) { Text("Message saved contact") }
                        if (emergencyDetails.medicalLine.isNotBlank() &&
                            (emergencyDetails.showMedicalOnLockScreen || !isDeviceLocked)
                        ) {
                            Text(
                                "Medical: ${emergencyDetails.medicalLine}",
                                style = MaterialTheme.typography.bodyLarge
                            )
                        }
                        Text(
                            "Group help is not emergency services, and delivery is not guaranteed. Nothing is sent, and no call is made, unless you choose it. I'm OK after a group request sends an all-clear to that group.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                Text(
                    "Never tried on a ride. Thresholds are estimates.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    if (confirmsCall) {
        AlertDialog(
            onDismissRequest = { confirmsCall = false },
            title = { Text("Call emergency services?") },
            text = { Text("The call is made only if you choose Call.") },
            confirmButton = {
                Button(onClick = {
                    confirmsCall = false
                    try {
                        context.startActivity(Intent(Intent.ACTION_DIAL, "tel:${emergencyDetails.emergencyNumber}".toUri()))
                    } catch (_: Exception) {
                    }
                }) { Text("Call ${emergencyDetails.emergencyNumber}") }
            },
            dismissButton = { TextButton(onClick = { confirmsCall = false }) { Text("Cancel") } }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CrashSafetySettingsScreen(
    crashWatch: CrashWatch,
    emergencyStore: CrashEmergencyStore,
    isRiding: Boolean,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val semantic = LocalRideSemanticColors.current
    val enabled by crashWatch.enabled.collectAsStateWithLifecycle()
    val monitoring by crashWatch.monitoring.collectAsStateWithLifecycle()
    val motionStatus by crashWatch.motionStatus.collectAsStateWithLifecycle()
    val notificationsAllowed by crashWatch.notificationsAllowed.collectAsStateWithLifecycle()
    val stored by emergencyStore.details.collectAsStateWithLifecycle()
    val problem by emergencyStore.problem.collectAsStateWithLifecycle()
    val traceEnabled by crashWatch.trace.enabled.collectAsStateWithLifecycle()
    val hasTrace by crashWatch.trace.hasTrace.collectAsStateWithLifecycle()

    var showDisclosure by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        crashWatch.setEnabled(true)
    }
    var emergencyNum by remember(stored) { mutableStateOf(stored.emergencyNumber) }
    var contactNum by remember(stored) { mutableStateOf(stored.contactNumber) }
    var medical by remember(stored) { mutableStateOf(stored.medicalLine) }
    var showMedicalOnLock by remember(stored) { mutableStateOf(stored.showMedicalOnLockScreen) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Crash detection & safety") },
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
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Crash detection", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    androidx.compose.foundation.layout.Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Enable crash detection", modifier = Modifier.weight(1f))
                        Switch(
                            checked = enabled,
                            onCheckedChange = { on -> if (on) showDisclosure = true else crashWatch.setEnabled(false) }
                        )
                    }
                    if (enabled) {
                        Text(
                            when (motionStatus) {
                                CrashMotionStatus.UNAVAILABLE -> "Motion sensors are unavailable; crash detection is not monitoring."
                                CrashMotionStatus.DENIED -> "Motion access is denied."
                                CrashMotionStatus.RESTRICTED -> "Motion access is restricted."
                                else -> if (monitoring) "Monitoring during this ride." else "Ready for a live ride."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (notificationsAllowed == false) {
                            Text(
                                "Notifications are unavailable. A Lock Screen alert may not appear.",
                                style = MaterialTheme.typography.bodySmall,
                                color = semantic.warning
                            )
                        }
                    }
                    OutlinedButton(
                        enabled = crashWatch.canRehearse && !isRiding,
                        onClick = { crashWatch.rehearse() },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Rehearse the alert") }
                    Text(
                        "Never tried on a ride. Thresholds are estimates. It can miss a crash or raise a false alarm. It sounds an alarm and offers ways to get help; it sends nothing by itself. Rehearse while not riding.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Emergency details", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    OutlinedTextField(
                        value = emergencyNum,
                        onValueChange = { emergencyNum = it },
                        label = { Text("Emergency number") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = contactNum,
                        onValueChange = { contactNum = it },
                        label = { Text("Contact phone number (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = medical,
                        onValueChange = { medical = it },
                        label = { Text("Medical line (optional, max 140)") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    androidx.compose.foundation.layout.Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Show medical line on Lock Screen during an alert", modifier = Modifier.weight(1f))
                        Switch(checked = showMedicalOnLock, onCheckedChange = { showMedicalOnLock = it })
                    }
                    Button(
                        onClick = {
                            emergencyStore.save(
                                CrashEmergencyDetails(
                                    emergencyNumber = emergencyNum,
                                    contactNumber = contactNum,
                                    medicalLine = medical,
                                    showMedicalOnLockScreen = showMedicalOnLock
                                )
                            )
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Save emergency details") }
                    TextButton(onClick = { confirmClear = true }) {
                        Text("Clear emergency details", color = semantic.danger)
                    }
                    problem?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = semantic.warning)
                    }
                    Text(
                        "Stored on this phone and excluded from backups when the phone allows it. A call or message is made only when you choose it.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Motion diagnostics", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    androidx.compose.foundation.layout.Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Record motion around candidate impacts", modifier = Modifier.weight(1f))
                        Switch(checked = traceEnabled, onCheckedChange = { crashWatch.trace.setEnabled(it) })
                    }
                    OutlinedButton(
                        enabled = hasTrace,
                        onClick = {
                            val csv = crashWatch.trace.export() ?: return@OutlinedButton
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "ClusterNav-motion-trace.txt")
                                putExtra(Intent.EXTRA_TEXT, csv)
                            }
                            try {
                                context.startActivity(Intent.createChooser(send, "Share motion trace"))
                            } catch (_: Exception) {
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Share motion trace") }
                    Text(
                        "Off until enabled. A short trace stays in memory until the app closes or you turn this off. It contains no coordinates.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    if (showDisclosure) {
        AlertDialog(
            onDismissRequest = { showDisclosure = false },
            title = { Text("Turn on crash detection?") },
            text = {
                Text("Never tried on a ride. Thresholds are estimates. It can miss a crash or raise a false alarm. It sounds an alarm and offers to ask your group, call or message; nothing is sent or called by itself. Do Not Disturb can silence notifications, and locked-phone motion delivery varies by manufacturer.")
            },
            confirmButton = {
                Button(onClick = {
                    showDisclosure = false
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                        PackageManager.PERMISSION_GRANTED
                    ) {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        crashWatch.setEnabled(true)
                    }
                }) { Text("Turn on") }
            },
            dismissButton = { TextButton(onClick = { showDisclosure = false }) { Text("Cancel") } }
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear emergency details?") },
            text = { Text("The saved contact and medical line will be removed from this phone.") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmClear = false
                        emergencyStore.clear()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RidePalette.Danger, contentColor = Color.White)
                ) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } }
        )
    }
}
