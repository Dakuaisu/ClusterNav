package com.clusternav.android.ui.ride

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.LocationOff
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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

@Composable
fun FreeRideOverlay(
    state: OwnRideUiState,
    showGroupButton: Boolean,
    onOpenGroup: () -> Unit,
    onOpenSettings: () -> Unit,
    onEndRide: () -> Unit,
    onRecenter: () -> Unit = {},
    onMarkHazard: ((com.clusternav.core.group.GroupMessage.HazardKind) -> Unit)? = null,
    roadWarning: com.clusternav.android.hazards.RoadWarning? = null
) {
    val fr = state.freeRide ?: return
    var confirmingEnd by remember { mutableStateOf(false) }
    var showHazardPicker by remember { mutableStateOf(false) }
    val speedKmh = fr.speedMps?.let { (it * 3.6).safeRoundToInt() }

    RideTheme(darkTheme = true) {
    Box(modifier = Modifier.fillMaxSize()) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = Color(0xEE101622),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = speedKmh?.toString() ?: "--",
                        color = Color.White,
                        fontSize = 56.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "km/h",
                        color = Color.White.copy(alpha = 0.8f),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(bottom = 10.dp)
                    )
                }
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    RoadAlertBanner(warning = roadWarning)
                    if (!fr.hasGpsFix) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Rounded.LocationOff, contentDescription = null, tint = RidePalette.Warning, modifier = Modifier.size(16.dp))
                            Text("No GPS", color = RidePalette.Warning, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (fr.recording) RidePalette.Danger.copy(alpha = 0.25f) else Color.White.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = if (fr.recording) "Recording" else "Not recording",
                            color = if (fr.recording) Color(0xFFFF8A80) else Color.White.copy(alpha = 0.85f),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                    if (state.isPhoneHot) {
                        Text("Phone is hot", color = RidePalette.Warning, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        Surface(
            shape = RoundedCornerShape(24.dp),
            color = Color(0xEE101622),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(12.dp)
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    FreeRideMetric("Time", formatElapsedSeconds(fr.elapsedSeconds.safeRoundToInt()))
                    FreeRideMetric("Distance", formatDistance(fr.distanceMetres.safeRoundToInt()))
                    FreeRideMetric("Altitude", fr.altitudeMetres?.let { "${it.safeRoundToInt()} m" } ?: "--")
                }
                if (showHazardPicker && onMarkHazard != null) {
                    HazardPickerStrip(
                        onSelect = onMarkHazard,
                        onDismiss = { showHazardPicker = false }
                    )
                }
                val compactPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(onClick = onRecenter, contentPadding = compactPadding, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.MyLocation, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                            androidx.compose.foundation.layout.Spacer(Modifier.size(4.dp))
                            Text("Re-centre", color = Color.White, maxLines = 1)
                        }
                        if (showGroupButton && onMarkHazard != null) {
                            OutlinedButton(onClick = { showHazardPicker = !showHazardPicker }, contentPadding = compactPadding, modifier = Modifier.weight(1f)) {
                                Text("Hazard", color = Color(0xFFFF9500), maxLines = 1)
                            }
                        }
                        if (showGroupButton) {
                            OutlinedButton(onClick = onOpenGroup, contentPadding = compactPadding, modifier = Modifier.weight(1f)) {
                                Icon(Icons.Rounded.Group, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                                androidx.compose.foundation.layout.Spacer(Modifier.size(4.dp))
                                Text("Group", color = Color.White, maxLines = 1)
                            }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(onClick = onOpenSettings, contentPadding = compactPadding, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.Settings, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                            androidx.compose.foundation.layout.Spacer(Modifier.size(4.dp))
                            Text("Settings", color = Color.White, maxLines = 1)
                        }
                        Button(
                            onClick = { confirmingEnd = true },
                            contentPadding = compactPadding,
                            colors = ButtonDefaults.buttonColors(containerColor = RidePalette.Danger, contentColor = Color.White),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                            androidx.compose.foundation.layout.Spacer(Modifier.size(4.dp))
                            Text("End", maxLines = 1)
                        }
                    }
                }
            }
        }
    }

    if (confirmingEnd) {
        AlertDialog(
            onDismissRequest = { confirmingEnd = false },
            title = { Text("End this ride?") },
            text = { Text("This stops your current Just ride session.") },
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
private fun FreeRideMetric(label: String, value: String) {
    Column(horizontalAlignment = Alignment.Start) {
        Text(label, color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp)
        Text(value, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    }
}
