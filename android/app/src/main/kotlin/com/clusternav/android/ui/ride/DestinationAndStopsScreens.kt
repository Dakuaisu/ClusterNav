package com.clusternav.android.ui.ride

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.clusternav.android.navigation.PendingDestination
import com.clusternav.android.persistence.SavedPlacesStore
import com.clusternav.android.places.AndroidPlaceLookup
import com.clusternav.android.places.FoundPlace
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.destinations.DestinationInputParser
import com.clusternav.core.destinations.DestinationParseResult
import com.clusternav.core.destinations.FavouritesList
import com.clusternav.core.destinations.SavedPlaces
import com.clusternav.core.routing.StopPlanner
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.Itinerary
import com.clusternav.core.session.RideDestination
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale

private val RideDestinationsListSaver: Saver<List<RideDestination>, String> = Saver(
    save = { Json.encodeToString(it) },
    restore = { raw -> runCatching { Json.decodeFromString<List<RideDestination>>(raw) }.getOrDefault(emptyList()) }
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DestinationConfirmationSheet(
    pending: PendingDestination,
    start: Coordinate?,
    savedPlacesStore: SavedPlacesStore?,
    placeLookup: AndroidPlaceLookup?,
    isSimulating: Boolean,
    onConfirm: (label: String, saveAsFavourite: Boolean, shortcut: ShortcutTarget?, stops: List<RideDestination>) -> Unit,
    onCancel: () -> Unit
) {
    val existingFav = remember(pending.coordinate, savedPlacesStore) {
        savedPlacesStore?.favourites?.value?.matching(pending.coordinate) != null
    }
    var label by rememberSaveable(pending.coordinate) { mutableStateOf(pending.label) }
    var saveAsFavourite by rememberSaveable(pending.coordinate) { mutableStateOf(existingFav) }
    var shortcut by rememberSaveable(pending.coordinate) { mutableStateOf<ShortcutTarget?>(null) }
    var stops by rememberSaveable(pending.coordinate, stateSaver = RideDestinationsListSaver) { mutableStateOf(pending.stops) }
    var editingStops by rememberSaveable { mutableStateOf(false) }
    var confirmReplace by remember { mutableStateOf(false) }

    val placesFlow = remember(savedPlacesStore) { savedPlacesStore?.places ?: MutableStateFlow(SavedPlaces()) }
    val placesState by placesFlow.collectAsStateWithLifecycle()
    val shortcutOccupied = when (shortcut) {
        ShortcutTarget.HOME -> placesState.home != null
        ShortcutTarget.WORK -> placesState.work != null
        null -> false
    }

    if (editingStops) {
        StopsEditorScreen(
            start = start,
            destination = RideDestination(
                coordinate = pending.coordinate,
                label = label.ifBlank { "Destination" },
                provenance = pending.provenance
            ),
            initialStops = stops,
            placeLookup = placeLookup,
            savedPlacesStore = savedPlacesStore,
            onConfirm = {
                stops = it
                editingStops = false
            },
            onBack = { editingStops = false }
        )
        return
    }

    BackHandler(onBack = onCancel)

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text("Destination") },
                windowInsets = WindowInsets(0),
                navigationIcon = {
                    IconButton(onClick = onCancel) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Cancel")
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
            OutlinedTextField(
                value = label,
                onValueChange = { label = it },
                label = { Text("Name (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("confirmLabelField")
            )
            Text(
                String.format(Locale.ROOT, "%.6f, %.6f", pending.coordinate.latitude, pending.coordinate.longitude),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (savedPlacesStore != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(value = saveAsFavourite, role = Role.Switch, onValueChange = { saveAsFavourite = it })
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Save as favourite", style = MaterialTheme.typography.titleSmall)
                    Switch(checked = saveAsFavourite, onCheckedChange = null)
                }

                Text("Set as a one-tap shortcut", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = shortcut == null,
                        onClick = { shortcut = null },
                        label = { Text("None") }
                    )
                    FilterChip(
                        selected = shortcut == ShortcutTarget.HOME,
                        onClick = { shortcut = ShortcutTarget.HOME },
                        label = { Text("Home") }
                    )
                    FilterChip(
                        selected = shortcut == ShortcutTarget.WORK,
                        onClick = { shortcut = ShortcutTarget.WORK },
                        label = { Text("Work") }
                    )
                }
            }

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { editingStops = true }
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Stops on the way", fontWeight = FontWeight.Medium)
                    Text(
                        if (stops.isEmpty()) "None" else "${stops.size}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Button(
                onClick = {
                    if (shortcutOccupied) {
                        confirmReplace = true
                    } else {
                        onConfirm(label, saveAsFavourite, shortcut, stops)
                    }
                },
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) {
                Text(if (isSimulating) "Use this destination" else "Get routes")
            }

            OutlinedButton(
                onClick = onCancel,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Cancel")
            }
        }
    }

    if (confirmReplace && shortcut != null) {
        val target = shortcut!!
        AlertDialog(
            onDismissRequest = { confirmReplace = false },
            title = { Text("Replace ${target.title}?") },
            text = { Text("Your current ${target.title} shortcut will be replaced with this destination.") },
            confirmButton = {
                Button(onClick = {
                    confirmReplace = false
                    onConfirm(label, saveAsFavourite, target, stops)
                }) { Text("Replace and continue") }
            },
            dismissButton = {
                TextButton(onClick = { confirmReplace = false }) { Text("Cancel") }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StopsEditorScreen(
    start: Coordinate?,
    destination: RideDestination,
    initialStops: List<RideDestination>,
    onConfirm: (List<RideDestination>) -> Unit,
    onBack: () -> Unit,
    placeLookup: AndroidPlaceLookup? = null,
    savedPlacesStore: SavedPlacesStore? = null
) {
    val scope = rememberCoroutineScope()
    var stops by rememberSaveable(stateSaver = RideDestinationsListSaver) { mutableStateOf(initialStops) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<FoundPlace>>(emptyList()) }
    var searchJob by remember { mutableStateOf<Job?>(null) }
    var newStopInput by rememberSaveable { mutableStateOf("") }
    var newStopLabel by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var proposedOrder by remember { mutableStateOf<List<RideDestination>?>(null) }
    var orderMessage by remember { mutableStateOf<String?>(null) }

    val placesFlow = remember(savedPlacesStore) { savedPlacesStore?.places ?: MutableStateFlow(SavedPlaces()) }
    val favsFlow = remember(savedPlacesStore) { savedPlacesStore?.favourites ?: MutableStateFlow(FavouritesList()) }
    val places by placesFlow.collectAsStateWithLifecycle()
    val favs by favsFlow.collectAsStateWithLifecycle()
    val savedPlaces = if (savedPlacesStore != null) {
        buildList {
            places.home?.let { add(it) }
            places.work?.let { add(it) }
            addAll(favs.items)
            addAll(places.recents)
        }.distinctBy { "${it.coordinate.latitude},${it.coordinate.longitude}" }
            .filter { cand ->
                cand.coordinate != destination.coordinate &&
                    stops.none { it.coordinate == cand.coordinate }
            }
    } else {
        emptyList()
    }

    BackHandler(onBack = onBack)

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text("Stops (${stops.size}/${Itinerary.MAX_STOPS})") },
                windowInsets = WindowInsets(0),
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
                .imePadding()
                .padding(16.dp),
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
                                proposedOrder = null
                                orderMessage = null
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
                                proposedOrder = null
                                orderMessage = null
                            }
                        ) { Icon(Icons.Rounded.ArrowDownward, contentDescription = "Move down") }
                        IconButton(onClick = {
                            stops = stops.filterNot { it.id == stop.id }
                            proposedOrder = null
                            orderMessage = null
                        }) {
                            Icon(Icons.Rounded.Delete, contentDescription = "Remove stop")
                        }
                    }
                }
            }

            if (stops.size > 1 && start != null) {
                item {
                    val proposed = proposedOrder
                    if (proposed != null) {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Shorter order found", fontWeight = FontWeight.SemiBold)
                                Text(
                                    proposed.joinToString(" → ") { it.label.ifBlank { "Stop" } },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Button(onClick = {
                                    stops = proposed
                                    proposedOrder = null
                                    orderMessage = null
                                }) {
                                    Text("Use this order")
                                }
                            }
                        }
                    } else {
                        OutlinedButton(onClick = {
                            val order = StopPlanner.bestOrder(stops.map { it.coordinate }, start, destination.coordinate)
                            val candidate = order.map { stops[it] }
                            if (candidate.map { it.id } == stops.map { it.id }) {
                                orderMessage = "No other order is clearly shorter."
                            } else {
                                proposedOrder = candidate
                                orderMessage = null
                            }
                        }) {
                            Icon(Icons.Rounded.SwapVert, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Find a shorter order")
                        }
                        orderMessage?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            if (stops.size < Itinerary.MAX_STOPS) {
                if (placeLookup != null) {
                    item {
                        fun runStopSearch() {
                            if (com.clusternav.core.group.GroupLink.looksLikeInvite(searchQuery)) {
                                searchJob?.cancel()
                                searchResults = emptyList()
                                error = "That looks like a group invitation, not a place."
                                return
                            }
                            searchJob?.cancel()
                            searchJob = scope.launch {
                                placeLookup.search(searchQuery)
                                    .onSuccess {
                                        searchResults = it
                                        error = if (it.isEmpty()) "No matching place found." else null
                                    }
                                    .onFailure { error = it.message }
                            }
                        }
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = {
                                searchQuery = it
                                searchJob?.cancel()
                                searchJob = null
                                searchResults = emptyList()
                                error = null
                            },
                            label = { Text("Search for a stop") },
                            trailingIcon = {
                                IconButton(onClick = { runStopSearch() }) {
                                    Icon(Icons.Rounded.Search, contentDescription = "Search stop")
                                }
                            },
                            singleLine = true,
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                imeAction = androidx.compose.ui.text.input.ImeAction.Search
                            ),
                            keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                                onSearch = { runStopSearch() }
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    itemsIndexed(searchResults, key = { idx, p -> "sr-$idx-${p.title}" }) { _, place ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (stops.size < Itinerary.MAX_STOPS) {
                                        stops = stops + RideDestination(
                                            coordinate = place.coordinate,
                                            label = place.title,
                                            provenance = DestinationProvenance.SEARCH_RESULT
                                        )
                                        searchResults = emptyList()
                                        searchQuery = ""
                                        proposedOrder = null
                                    }
                                }
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                Text(place.title, fontWeight = FontWeight.Medium)
                                if (place.subtitle.isNotBlank()) {
                                    Text(place.subtitle, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                }

                if (savedPlaces.isNotEmpty() && searchResults.isEmpty()) {
                    item {
                        Text("Saved and recent places", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    }
                    itemsIndexed(savedPlaces, key = { _, p -> "sp-${p.id}" }) { _, place ->
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (stops.size < Itinerary.MAX_STOPS) {
                                        stops = stops + RideDestination(
                                            coordinate = place.coordinate,
                                            label = place.label,
                                            provenance = DestinationProvenance.SAVED
                                        )
                                        proposedOrder = null
                                    }
                                }
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.AddCircleOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(8.dp))
                                Text(place.label)
                            }
                        }
                    }
                }

                item {
                    OutlinedTextField(
                        value = newStopLabel,
                        onValueChange = { newStopLabel = it },
                        label = { Text("Stop name (optional)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(6.dp))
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
                    Spacer(Modifier.height(6.dp))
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
                                    proposedOrder = null
                                }
                                is DestinationParseResult.Failure -> error = "Enter valid lat,lon or a full Plus Code."
                            }
                        }
                    ) { Text("Add stop") }
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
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

            item {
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
}
