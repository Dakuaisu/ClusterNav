package com.clusternav.android.ui.ride

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.clusternav.android.navigation.OwnRideUiState
import com.clusternav.android.ui.theme.RidePalette
import com.clusternav.android.ui.theme.RideTheme

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CockpitView(
    state: OwnRideUiState,
    onExit: () -> Unit,
    onEndRide: () -> Unit,
    showGroupButton: Boolean = false,
    onOpenGroup: () -> Unit = {},
    onMarkHazard: ((com.clusternav.core.group.GroupMessage.HazardKind) -> Unit)? = null,
    roadWarning: com.clusternav.android.hazards.RoadWarning? = null,
    suppressModals: Boolean = false
) {
    var showHazardPicker by remember { mutableStateOf(false) }
    var confirmingEnd by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(suppressModals) {
        if (suppressModals) confirmingEnd = false
    }
    BackHandler(onBack = onExit)
    val eligible = state.directionEligible
    val eligibleSnapshot = state.eligibleSnapshot
    val currentStep = state.eligibleStep
    val estimate = state.labelledEstimate
    val isEstimate = estimate != null
    val shownStep = estimate?.step ?: currentStep
    val kmh = if (eligible) state.speedMps?.let { (it * 3.6).safeRoundToInt() } else null

    RideTheme(darkTheme = true) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(RidePalette.CockpitBg)
                .systemBarsPadding()
                .displayCutoutPadding()
                .padding(horizontal = 24.dp, vertical = 16.dp)
        ) {
            val isLandscapeTwoCol = maxWidth >= 600.dp && maxWidth > maxHeight
            val isShortLandscape = isLandscapeTwoCol && maxHeight < 480.dp
            val headerRow: @Composable () -> Unit = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isEstimate) "ESTIMATED, NO GPS" else state.health?.primary?.message.orEmpty(),
                        color = if (isEstimate) RidePalette.Warning else Color.White.copy(alpha = 0.7f),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(onClick = onExit) {
                        Icon(Icons.Rounded.Close, contentDescription = "Exit cockpit", tint = Color.White)
                    }
                }
            }
            val turnBlock: @Composable () -> Unit = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (shownStep != null) {
                        Icon(
                            imageVector = maneuverIcon(shownStep.maneuver),
                            contentDescription = maneuverLabel(shownStep.maneuver, shownStep.roundaboutExit),
                            tint = if (isEstimate) RidePalette.Warning else RidePalette.CyanTurn,
                            modifier = Modifier.size(if (isShortLandscape) 96.dp else if (isLandscapeTwoCol) 136.dp else 160.dp)
                        )
                        Spacer(Modifier.height(if (isShortLandscape) 6.dp else 12.dp))
                        Text(
                            text = if (isEstimate && estimate.isNear) {
                                "Coming up"
                            } else if (isEstimate) {
                                "~${formatDistance(shownStep.distanceMetres)}"
                            } else {
                                formatDistance(shownStep.distanceMetres)
                            },
                            color = Color.White,
                            fontSize = if (isShortLandscape) 44.sp else if (isLandscapeTwoCol) 56.sp else 68.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = shownStep.roadText?.takeIf { it.isNotBlank() } ?: maneuverLabel(shownStep.maneuver, shownStep.roundaboutExit),
                            color = Color.White.copy(alpha = 0.85f),
                            fontSize = if (isShortLandscape) 18.sp else 24.sp
                        )
                    } else {
                        Text(
                            text = "Paused",
                            color = Color.White.copy(alpha = 0.7f),
                            fontSize = 40.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
            val metricsBlock: @Composable (Modifier) -> Unit = { mod ->
                Row(
                    modifier = mod,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Bottom
                ) {
                    Column {
                        Text(
                            kmh?.toString() ?: "—",
                            color = Color.White,
                            fontSize = if (isShortLandscape) 34.sp else 44.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text("km/h", color = Color.White.copy(alpha = 0.6f), fontSize = 14.sp)
                    }
                    Column(modifier = Modifier.weight(1f).padding(start = 12.dp), horizontalAlignment = Alignment.End) {
                        eligibleSnapshot?.remainingMetres?.let {
                            Text(formatDistance(it), color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                        }
                        eligibleSnapshot?.remainingSeconds?.let {
                            Text(formatDurationSeconds(it), color = Color.White.copy(alpha = 0.7f), fontSize = 16.sp)
                        }
                        Spacer(Modifier.height(8.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (showGroupButton && onMarkHazard != null) {
                                FilledTonalButton(onClick = { showHazardPicker = !showHazardPicker }) { Text("Hazard") }
                            }
                            if (showGroupButton) {
                                FilledTonalButton(onClick = onOpenGroup) { Text("Group") }
                            }
                            FilledTonalButton(onClick = { confirmingEnd = true }) { Text("End ride") }
                        }
                    }
                }
            }

            if (isLandscapeTwoCol) {
                Box(modifier = Modifier.fillMaxSize()) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        headerRow()
                        RoadAlertBanner(warning = roadWarning)
                        Row(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(24.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) { turnBlock() }
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.Bottom,
                                horizontalAlignment = Alignment.End
                            ) {
                                if (state.weather.forecasts.isNotEmpty()) {
                                    ActiveWeatherCard(forecasts = state.weather.forecasts, modifier = Modifier.fillMaxWidth())
                                    Spacer(Modifier.height(10.dp))
                                }
                                metricsBlock(Modifier.fillMaxWidth())
                            }
                        }
                    }
                    if (showHazardPicker && onMarkHazard != null) {
                        Box(modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 8.dp)) {
                            HazardPickerStrip(
                                onSelect = onMarkHazard,
                                onDismiss = { showHazardPicker = false }
                            )
                        }
                    }
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    headerRow()
                    RoadAlertBanner(warning = roadWarning)
                    turnBlock()
                    if (state.weather.forecasts.isNotEmpty()) {
                        ActiveWeatherCard(forecasts = state.weather.forecasts, modifier = Modifier.fillMaxWidth())
                    }
                    if (showHazardPicker && onMarkHazard != null) {
                        HazardPickerStrip(
                            onSelect = onMarkHazard,
                            onDismiss = { showHazardPicker = false }
                        )
                    }
                    metricsBlock(Modifier.fillMaxWidth())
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
