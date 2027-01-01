package com.clusternav.android.ui.ride

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.ZoomIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import com.clusternav.android.navigation.OwnRidePhase
import com.clusternav.android.navigation.OwnRideUiState
import com.clusternav.android.persistence.IncomingItem
import com.clusternav.android.ui.theme.RidePalette
import com.clusternav.android.ui.theme.RideTheme
import com.clusternav.core.session.RideHealth

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ActiveRideOverlay(
    state: OwnRideUiState,
    onRepeatVoice: () -> Unit,
    onZoomStep: () -> Unit,
    onRecenter: () -> Unit,
    onBlockRoad: (Double) -> Unit,
    onReopenRoads: () -> Unit,
    onOpenCockpit: () -> Unit,
    onSkipStop: () -> Unit,
    onContinueFromStop: () -> Unit,
    onEndRide: () -> Unit,
    onOpenSettings: () -> Unit,
    onAllowSpeaker: () -> Unit,
    onOpenBike: () -> Unit,
    waitingItems: List<IncomingItem> = emptyList(),
    onAddWaitingAsStop: (IncomingItem) -> Unit = {},
    onReplaceWithWaiting: (IncomingItem) -> Unit = {},
    onDiscardWaiting: (IncomingItem) -> Unit = {},
    onRideBack: () -> Unit = {},
    showGroupButton: Boolean = false,
    onOpenGroup: () -> Unit = {},
    onMarkHazard: ((com.clusternav.core.group.GroupMessage.HazardKind) -> Unit)? = null,
    roadWarning: com.clusternav.android.hazards.RoadWarning? = null,
    onRetryRoute: () -> Unit = {},
    suppressModals: Boolean = false
) {
    val context = LocalContext.current
    var showBlockedSheet by remember { mutableStateOf(false) }
    var showDetailsSheet by remember { mutableStateOf(false) }
    var showHealthSheet by remember { mutableStateOf(false) }
    var showQueuedSheet by remember { mutableStateOf(false) }
    var showHazardPicker by remember { mutableStateOf(false) }
    var confirmingEnd by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(suppressModals) {
        if (suppressModals) {
            showBlockedSheet = false
            showDetailsSheet = false
            showHealthSheet = false
            confirmingEnd = false
        }
    }

    if (showQueuedSheet) {
        BackHandler { showQueuedSheet = false }
        androidx.compose.material3.Scaffold(
            contentWindowInsets = WindowInsets(0),
            topBar = {
                androidx.compose.material3.TopAppBar(
                    title = { Text("Waiting places (${waitingItems.size})") },
                    windowInsets = WindowInsets(0),
                    navigationIcon = {
                        TextButton(onClick = { showQueuedSheet = false }) { Text("Back") }
                    }
                )
            }
        ) { pad ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(pad)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (waitingItems.isEmpty()) {
                    Text("No waiting places.")
                }
                waitingItems.forEach { item ->
                    androidx.compose.material3.Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(item.label ?: "Shared place", fontWeight = FontWeight.SemiBold)
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Button(
                                    onClick = {
                                        showQueuedSheet = false
                                        onAddWaitingAsStop(item)
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("Add as next stop") }
                                OutlinedButton(
                                    onClick = {
                                        showQueuedSheet = false
                                        onReplaceWithWaiting(item)
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("Replace destination") }
                                TextButton(onClick = { onDiscardWaiting(item) }) { Text("Discard") }
                            }
                        }
                    }
                }
            }
        }
        return
    }

    val eligible = state.directionEligible
    val eligibleSnapshot = state.eligibleSnapshot
    val currentStep = state.eligibleStep
    val estimate = state.labelledEstimate
    val isEstimate = estimate != null
    val shownStep = estimate?.step ?: currentStep
    val kmh = if (eligible) state.speedMps?.let { (it * 3.6).safeRoundToInt() } else null
    val canRepeat = eligible && state.voiceEnabled

    RideTheme(darkTheme = true) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = if (isEstimate) Color(0xEE5C3D00) else Color(0xEE101622),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        if (isEstimate) {
                            Text(
                                "Estimated, no GPS",
                                color = RidePalette.Warning,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.height(4.dp))
                        }
                        if (state.phase == OwnRidePhase.AT_STOP) {
                            Text(
                                "At stop: ${state.activeContext?.itinerary?.stop?.label ?: "Stop"}",
                                color = Color.White,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(onClick = onContinueFromStop, modifier = Modifier.weight(1f)) {
                                    Text("Continue ride")
                                }
                                OutlinedButton(onClick = { confirmingEnd = true }) {
                                    Text("End ride")
                                }
                            }
                        } else if (state.phase == OwnRidePhase.ARRIVED) {
                            Text(
                                "You have arrived",
                                color = RidePalette.Success,
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.height(8.dp))
                            if (state.routeBack != null) {
                                OutlinedButton(onClick = onRideBack, modifier = Modifier.fillMaxWidth()) {
                                    Text("Ride back the same way", color = Color.White)
                                }
                                Spacer(Modifier.height(6.dp))
                            }
                            Button(onClick = onEndRide, modifier = Modifier.fillMaxWidth()) {
                                Text("Finish ride")
                            }
                        } else if (state.routeApproach != null) {
                            val approach = state.routeApproach
                            Text(
                                "Head ${approach.compass}",
                                color = RidePalette.Warning,
                                fontSize = 28.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                "${formatDistance(approach.metres.safeRoundToInt())} to join your route. Turns begin when you reach it.",
                                color = Color.White.copy(alpha = 0.9f),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        } else if (shownStep != null) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                Icon(
                                    imageVector = maneuverIcon(shownStep.maneuver),
                                    contentDescription = maneuverLabel(shownStep.maneuver, shownStep.roundaboutExit),
                                    tint = if (isEstimate) RidePalette.Warning else RidePalette.CyanTurn,
                                    modifier = Modifier.size(56.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (isEstimate && estimate?.isNear == true) {
                                            "Coming up"
                                        } else if (isEstimate) {
                                            "~${formatDistance(shownStep.distanceMetres)}"
                                        } else {
                                            formatDistance(shownStep.distanceMetres)
                                        },
                                        color = Color.White,
                                        fontSize = 36.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = shownStep.roadText?.takeIf { it.isNotBlank() } ?: maneuverLabel(shownStep.maneuver, shownStep.roundaboutExit),
                                        color = Color.White.copy(alpha = 0.9f),
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                }
                            }
                        } else {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Warning,
                                    contentDescription = "Guidance paused",
                                    tint = RidePalette.Warning,
                                    modifier = Modifier.size(32.dp)
                                )
                                Text(
                                    text = if (eligible) "Waiting for guidance" else "Guidance paused",
                                    color = Color.White,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }

                if (state.phase == OwnRidePhase.NAVIGATING && state.weather.forecasts.isNotEmpty()) {
                    ActiveWeatherCard(
                        forecasts = state.weather.forecasts,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                RoadAlertBanner(warning = roadWarning)

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    state.sharpBend?.takeIf { currentStep != null && !isEstimate }?.let { bend ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (bend.isHeavy) Color(0xEEB91C1C) else Color(0xEEB45309)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(Icons.Rounded.Warning, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                                Text(
                                    text = buildString {
                                        append(if (bend.isHairpin) "Hairpin" else "Sharp bend")
                                        append(if (bend.isLeft) " left" else " right")
                                        append(" · ${bend.distanceMetres} m")
                                    },
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }

                    eligibleSnapshot?.followingStep?.takeIf { currentStep != null && !isEstimate }?.let { next ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = RidePalette.OverMap
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text("Then", color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp)
                                Icon(
                                    maneuverIcon(next.maneuver),
                                    contentDescription = null,
                                    tint = RidePalette.CyanTurn,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    maneuverLabel(next.maneuver, next.roundaboutExit),
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
                }

                state.health?.takeIf { it.severity >= RideHealth.Severity.INFO }?.let { health ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = when (health.severity) {
                            RideHealth.Severity.CRITICAL -> Color(0xEE991B1B)
                            RideHealth.Severity.WARNING -> Color(0xEE92400E)
                            else -> Color(0xEE1E293B)
                        },
                        modifier = Modifier.clickable { showHealthSheet = true }
                    ) {
                        Text(
                            text = health.primary.message,
                            color = Color.White,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = Color(0xEE101622),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = kmh?.let { "$it km/h" } ?: "—",
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 20.sp
                            )
                            Text(
                                state.altitudeMetres?.takeIf { eligible && !state.isSimulating }?.let { "${it.safeRoundToInt()} m" } ?: "—",
                                color = Color.White.copy(alpha = 0.7f),
                                fontSize = 12.sp
                            )
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                eligibleSnapshot?.remainingSeconds?.let(::formatDurationSeconds) ?: "—",
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 20.sp
                            )
                            Text(
                                eligibleSnapshot?.remainingMetres?.let(::formatDistance) ?: "—",
                                color = Color.White.copy(alpha = 0.7f),
                                fontSize = 12.sp
                            )
                        }
                        FilledTonalButton(
                            onClick = { confirmingEnd = true },
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = RidePalette.Danger.copy(alpha = 0.85f),
                                contentColor = Color.White
                            )
                        ) {
                            Text("End")
                        }
                    }
                }

                if (showHazardPicker && onMarkHazard != null) {
                    HazardPickerStrip(
                        onSelect = onMarkHazard,
                        onDismiss = { showHazardPicker = false }
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    GloveButton(Icons.Rounded.VolumeUp, "Voice", Modifier.weight(1f), enabled = canRepeat, onClick = onRepeatVoice)
                    GloveButton(Icons.Rounded.ZoomIn, "Zoom", Modifier.weight(1f), onClick = onZoomStep)
                    GloveButton(
                        if (state.followRider) Icons.Rounded.CenterFocusStrong else Icons.Rounded.MyLocation,
                        "Centre",
                        Modifier.weight(1f),
                        onClick = onRecenter
                    )
                    if (showGroupButton) {
                        GloveButton(Icons.Rounded.Group, "Group", Modifier.weight(1f), onClick = onOpenGroup)
                    } else {
                        GloveButton(Icons.Rounded.Block, "Blocked", Modifier.weight(1f)) { showBlockedSheet = true }
                    }
                    GloveButton(Icons.Rounded.Info, "Details", Modifier.weight(1f)) { showDetailsSheet = true }
                }
            }
        }

        if (showBlockedSheet && !suppressModals) {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(onDismissRequest = { showBlockedSheet = false }, sheetState = sheetState) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Road blocked ahead", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Button(
                        onClick = { showBlockedSheet = false; onBlockRoad(500.0) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Block next 500 m")
                    }
                    Button(
                        onClick = { showBlockedSheet = false; onBlockRoad(2_000.0) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Block next 2 km")
                    }
                    if (state.blockedRoadsCount > 0) {
                        OutlinedButton(
                            onClick = { showBlockedSheet = false; onReopenRoads() },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Reopen blocked roads (${state.blockedRoadsCount})")
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
        }

        if (showDetailsSheet && !suppressModals) {
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(onDismissRequest = { showDetailsSheet = false }, sheetState = sheetState) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Ride details", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Button(
                        onClick = { showDetailsSheet = false; onOpenCockpit() },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Rounded.Fullscreen, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Open Cockpit HUD")
                    }
                    if (waitingItems.isNotEmpty() && state.phase == OwnRidePhase.NAVIGATING) {
                        Button(
                            onClick = { showDetailsSheet = false; showQueuedSheet = true },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Waiting places (${waitingItems.size})")
                        }
                    }
                    if (state.activeContext?.itinerary?.stop != null && state.phase == OwnRidePhase.NAVIGATING) {
                        OutlinedButton(
                            onClick = { showDetailsSheet = false; onSkipStop() },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Skip next stop")
                        }
                    }
                    if (showGroupButton) {
                        OutlinedButton(
                            onClick = { showDetailsSheet = false; showBlockedSheet = true },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.Block, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Road blocked ahead")
                        }
                        if (onMarkHazard != null) {
                            OutlinedButton(
                                onClick = { showDetailsSheet = false; showHazardPicker = true },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Rounded.Warning, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text("Mark hazard")
                            }
                        }
                    }
                    OutlinedButton(
                        onClick = { showDetailsSheet = false; onOpenSettings() },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Ride settings")
                    }
                    OutlinedButton(
                        onClick = { showDetailsSheet = false; confirmingEnd = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("End ride")
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
        }

        if (showHealthSheet && !suppressModals) {
            val health = state.health
            val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(onDismissRequest = { showHealthSheet = false }, sheetState = sheetState) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Ride health", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    health?.items?.forEach { item ->
                        Text("• ${item.message}", style = MaterialTheme.typography.bodyMedium)
                        when (item.action) {
                            RideHealth.Action.ALLOW_SPEAKER ->
                                FilledTonalButton(onClick = { showHealthSheet = false; onAllowSpeaker() }) {
                                    Text("Allow phone speaker")
                                }
                            RideHealth.Action.RECONNECT_BIKE ->
                                FilledTonalButton(onClick = { showHealthSheet = false; onOpenBike() }) {
                                    Text("Open Bike tab")
                                }
                            RideHealth.Action.OPEN_SETTINGS ->
                                FilledTonalButton(onClick = {
                                    showHealthSheet = false
                                    runCatching {
                                        context.startActivity(
                                            Intent(
                                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                "package:${context.packageName}".toUri()
                                            )
                                        )
                                    }
                                }) {
                                    Text("Open app settings")
                                }
                            RideHealth.Action.RETRY_ROUTE ->
                                FilledTonalButton(onClick = { showHealthSheet = false; onRetryRoute() }) {
                                    Text("Retry route")
                                }
                            RideHealth.Action.CONFIRM_LEG ->
                                FilledTonalButton(onClick = { showHealthSheet = false; onContinueFromStop() }) {
                                    Text("Continue ride")
                                }
                            else -> Unit
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }
        }
        if (confirmingEnd && !suppressModals) {
            AlertDialog(
                onDismissRequest = { confirmingEnd = false },
                title = { Text("End this ride?") },
                text = { Text("This stops your current navigation session.") },
                confirmButton = {
                    Button(
                        onClick = {
                            confirmingEnd = false
                            onEndRide()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = RidePalette.Danger, contentColor = Color.White)
                    ) { Text("End ride") }
                },
                dismissButton = {
                    TextButton(onClick = { confirmingEnd = false }) { Text("Keep riding") }
                }
            )
        }
    }
}

@Composable
private fun GloveButton(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (enabled) Color(0xEE182030) else Color(0x88182030),
        modifier = modifier
            .height(58.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            val tint = if (enabled) Color.White else Color.White.copy(alpha = 0.4f)
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
            Text(label, color = tint, fontSize = 11.sp, maxLines = 1)
        }
    }
}
