package com.clusternav.android.ui.ride

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Loop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.clusternav.android.navigation.LoopCoordinator
import com.clusternav.core.routing.LoopDirection
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RoundTripScreen(
    loop: LoopCoordinator,
    onFind: (Int, LoopDirection) -> Unit,
    onPick: (Int, Boolean) -> Boolean,
    onDismiss: () -> Unit
) {
    val state by loop.ui.collectAsState()
    var kilometres by remember { mutableIntStateOf(60) }
    var direction by remember { mutableStateOf(LoopDirection.NORTH) }
    var keep by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        loop.clear()
        onDispose { loop.cancel() }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Round trip") },
                navigationIcon = {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "Cancel")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Your ride", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Distance: $kilometres km", style = MaterialTheme.typography.bodyLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                enabled = !state.isSearching && kilometres > 10,
                                onClick = {
                                    kilometres = (kilometres - 10).coerceAtLeast(10)
                                    loop.clear()
                                }
                            ) { Text("-10") }
                            OutlinedButton(
                                enabled = !state.isSearching && kilometres < 300,
                                onClick = {
                                    kilometres = (kilometres + 10).coerceAtMost(300)
                                    loop.clear()
                                }
                            ) { Text("+10") }
                        }
                    }
                    Text("Direction", style = MaterialTheme.typography.titleSmall)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        LoopDirection.entries.forEach { dir ->
                            FilterChip(
                                selected = direction == dir,
                                enabled = !state.isSearching,
                                onClick = {
                                    direction = dir
                                    loop.clear()
                                },
                                label = { Text(dir.title) }
                            )
                        }
                    }
                }
            }

            if (state.isSearching) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.height(20.dp))
                            Text("Finding roads: ${state.completedLegs} legs checked")
                        }
                        OutlinedButton(onClick = { loop.cancel() }) { Text("Stop searching") }
                    }
                }
            } else {
                Button(
                    onClick = { onFind(kilometres, direction) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.Loop, contentDescription = null)
                    Spacer(Modifier.height(0.dp))
                    Text("  Find round trips")
                }
            }

            state.message?.let { msg ->
                Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }

            if (state.candidates.isNotEmpty()) {
                Text("Routes", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Keep this round trip", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = keep, onCheckedChange = { keep = it })
                }
                state.candidates.forEach { cand ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !state.isSearching) {
                                if (onPick(cand.id, keep)) onDismiss()
                            }
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                "${formatDistance(cand.rating.distanceMetres.roundToInt())} · ${formatDurationSeconds(cand.route.expectedTravelSeconds.roundToInt())}",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                "Twistiness ${cand.rating.twistiness.roundToInt()} · repeated road ${formatDistance(cand.rating.repeatedMetres.roundToInt())}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                Text(
                    "A route you don't keep is replaced by the next round trip. Routes are worked out on this phone from OpenStreetMap data, © OpenStreetMap contributors, and know nothing of traffic.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
