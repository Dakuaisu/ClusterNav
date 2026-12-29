package com.clusternav.android.ui.ride

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.destinations.DestinationInputParser
import com.clusternav.core.destinations.DestinationParseResult
import com.clusternav.core.routing.StopPlanner
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.Itinerary
import com.clusternav.core.session.RideDestination
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StopsEditorScreen(
    start: Coordinate?,
    destination: RideDestination,
    initialStops: List<RideDestination>,
    onConfirm: (List<RideDestination>) -> Unit,
    onBack: () -> Unit
) {
    var stops by remember { mutableStateOf(initialStops) }
    var newStopInput by remember { mutableStateOf("") }
    var newStopLabel by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Stops (${stops.size}/${Itinerary.MAX_STOPS})") },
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
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (stops.size < Itinerary.MAX_STOPS) {
                OutlinedTextField(
                    value = newStopLabel,
                    onValueChange = { newStopLabel = it },
                    label = { Text("Stop name (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = newStopInput,
                    onValueChange = {
                        newStopInput = it
                        error = null
                    },
                    label = { Text("Coordinates or Plus Code") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            when (val parsed = DestinationInputParser.parse(newStopInput)) {
                                is DestinationParseResult.Success -> {
                                    val label = newStopLabel.trim().ifBlank {
                                        String.format(Locale.ROOT, "%.4f, %.4f", parsed.coordinate.latitude, parsed.coordinate.longitude)
                                    }
                                    stops = stops + RideDestination(
                                        coordinate = parsed.coordinate,
                                        label = label,
                                        provenance = DestinationProvenance.MANUAL
                                    )
                                    newStopInput = ""
                                    newStopLabel = ""
                                }
                                is DestinationParseResult.Failure -> error = "Enter valid lat,lon or a full Plus Code."
                            }
                        }
                    ) { Text("Add stop") }
                    if (stops.size > 1 && start != null) {
                        TextButton(
                            onClick = {
                                val order = StopPlanner.bestOrder(stops.map { it.coordinate }, start, destination.coordinate)
                                stops = order.map { stops[it] }
                            }
                        ) { Text("Shorter order") }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }

            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(stops, key = { _, s -> s.id }) { idx, stop ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("${idx + 1}. ${stop.label}", fontWeight = FontWeight.SemiBold)
                                Text(
                                    String.format(Locale.ROOT, "%.5f, %.5f", stop.coordinate.latitude, stop.coordinate.longitude),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(
                                enabled = idx > 0,
                                onClick = {
                                    val mutable = stops.toMutableList()
                                    val tmp = mutable[idx - 1]
                                    mutable[idx - 1] = mutable[idx]
                                    mutable[idx] = tmp
                                    stops = mutable
                                }
                            ) { Icon(Icons.Rounded.ArrowUpward, contentDescription = "Move up") }
                            IconButton(
                                enabled = idx < stops.lastIndex,
                                onClick = {
                                    val mutable = stops.toMutableList()
                                    val tmp = mutable[idx + 1]
                                    mutable[idx + 1] = mutable[idx]
                                    mutable[idx] = tmp
                                    stops = mutable
                                }
                            ) { Icon(Icons.Rounded.ArrowDownward, contentDescription = "Move down") }
                            IconButton(onClick = { stops = stops.filterNot { it.id == stop.id } }) {
                                Icon(Icons.Rounded.Delete, contentDescription = "Remove stop")
                            }
                        }
                    }
                }
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text("Destination", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(destination.label, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            Button(
                onClick = { onConfirm(stops) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Use stops")
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}
