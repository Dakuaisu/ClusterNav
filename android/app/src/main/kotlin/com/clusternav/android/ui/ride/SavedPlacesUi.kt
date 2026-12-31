package com.clusternav.android.ui.ride

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Work
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.clusternav.android.persistence.SavedPlacesStore
import com.clusternav.android.places.AndroidPlaceLookup
import com.clusternav.android.places.FoundPlace
import com.clusternav.core.destinations.DestinationInputParser
import com.clusternav.core.destinations.DestinationParseResult
import com.clusternav.core.destinations.Favourite
import kotlinx.coroutines.launch
import java.util.Locale

enum class ShortcutTarget(val title: String) {
    HOME("Home"),
    WORK("Work")
}

@Composable
fun SavedPlacesPillsRow(
    store: SavedPlacesStore,
    onSelectPlace: (Favourite) -> Unit,
    onOpenShortcutSetup: (ShortcutTarget) -> Unit,
    trailing: @Composable () -> Unit = {}
) {
    val places by store.places.collectAsState()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ShortcutPill(
            target = ShortcutTarget.HOME,
            place = places.home,
            onTap = {
                val home = places.home
                if (home != null) onSelectPlace(home) else onOpenShortcutSetup(ShortcutTarget.HOME)
            },
            onEdit = { onOpenShortcutSetup(ShortcutTarget.HOME) }
        )
        ShortcutPill(
            target = ShortcutTarget.WORK,
            place = places.work,
            onTap = {
                val work = places.work
                if (work != null) onSelectPlace(work) else onOpenShortcutSetup(ShortcutTarget.WORK)
            },
            onEdit = { onOpenShortcutSetup(ShortcutTarget.WORK) }
        )
        trailing()
    }
}

@Composable
private fun ShortcutPill(
    target: ShortcutTarget,
    place: Favourite?,
    onTap: () -> Unit,
    onEdit: () -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        AssistChip(
            onClick = onTap,
            label = { Text(target.title) },
            leadingIcon = {
                Icon(
                    imageVector = if (target == ShortcutTarget.HOME) Icons.Rounded.Home else Icons.Rounded.Work,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
            }
        )
        if (place != null) {
            IconButton(onClick = onEdit, modifier = Modifier.size(48.dp)) {
                Icon(
                    Icons.Rounded.Edit,
                    contentDescription = "Edit ${target.title}",
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SavedPlacesSections(
    store: SavedPlacesStore,
    onSelectPlace: (Favourite) -> Unit
) {
    val places by store.places.collectAsState()
    val favourites by store.favourites.collectAsState()
    val problem by store.problem.collectAsState()

    var expandedId by remember { mutableStateOf<String?>(null) }
    var renamingId by remember { mutableStateOf<String?>(null) }
    var renameText by remember { mutableStateOf("") }
    var replacing by remember { mutableStateOf<Pair<Favourite, ShortcutTarget>?>(null) }

    problem?.let {
        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }

    if (places.recents.isNotEmpty()) {
        Text("Recent", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            places.recents.forEach { place ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectPlace(place) }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.History, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(place.label, modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }

    Text("Favourites", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
    if (favourites.items.isEmpty()) {
        Text(
            "Save a destination when you confirm it, and it shows up here.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            favourites.items.forEach { fav ->
                val isExpanded = expandedId == fav.id
                val isRenaming = renamingId == fav.id
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectPlace(fav) }
                ) {
                    Column(modifier = Modifier.fillMaxWidth().padding(bottom = if (isExpanded || isRenaming) 8.dp else 0.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Rounded.Star,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(fav.label, modifier = Modifier.weight(1f), fontWeight = FontWeight.Medium)
                            IconButton(onClick = {
                                if (isExpanded) {
                                    expandedId = null
                                    if (isRenaming) renamingId = null
                                } else {
                                    expandedId = fav.id
                                }
                            }) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = "Options for ${fav.label}")
                            }
                        }

                        if (isRenaming) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = renameText,
                                    onValueChange = { renameText = it },
                                    label = { Text("Name") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth().testTag("renameFavouriteField")
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = {
                                        store.renameFavourite(fav.id, renameText)
                                        renamingId = null
                                        expandedId = null
                                    }) { Text("Save") }
                                    TextButton(onClick = { renamingId = null }) { Text("Cancel") }
                                }
                            }
                        } else if (isExpanded) {
                            FlowRow(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                TextButton(onClick = {
                                    renameText = fav.label
                                    renamingId = fav.id
                                }) { Text("Rename") }
                                TextButton(onClick = {
                                    expandedId = null
                                    if (places.home == null) {
                                        store.setHome(fav.label, fav.coordinate)
                                    } else {
                                        replacing = fav to ShortcutTarget.HOME
                                    }
                                }) { Text("Set as Home") }
                                TextButton(onClick = {
                                    expandedId = null
                                    if (places.work == null) {
                                        store.setWork(fav.label, fav.coordinate)
                                    } else {
                                        replacing = fav to ShortcutTarget.WORK
                                    }
                                }) { Text("Set as Work") }
                                TextButton(onClick = {
                                    expandedId = null
                                    store.removeFavourite(fav.id)
                                }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
                            }
                        }
                    }
                }
            }
        }
    }

    replacing?.let { (fav, target) ->
        AlertDialog(
            onDismissRequest = { replacing = null },
            title = { Text("Replace ${target.title}?") },
            text = { Text("Replace your current ${target.title} shortcut with ${fav.label}?") },
            confirmButton = {
                Button(onClick = {
                    if (target == ShortcutTarget.HOME) {
                        store.setHome(fav.label, fav.coordinate)
                    } else {
                        store.setWork(fav.label, fav.coordinate)
                    }
                    replacing = null
                }) { Text("Replace ${target.title}") }
            },
            dismissButton = {
                TextButton(onClick = { replacing = null }) { Text("Cancel") }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShortcutSetupSheet(
    target: ShortcutTarget,
    store: SavedPlacesStore,
    placeLookup: AndroidPlaceLookup,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val places by store.places.collectAsState()
    var query by remember { mutableStateOf("") }
    var coordsInput by remember { mutableStateOf("") }
    var labelInput by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<FoundPlace>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var candidate by remember { mutableStateOf<Favourite?>(null) }
    var confirmReplace by remember { mutableStateOf(false) }

    val existing = if (target == ShortcutTarget.HOME) places.home else places.work

    fun saveShortcut(place: Favourite) {
        if (target == ShortcutTarget.HOME) {
            store.setHome(place.label, place.coordinate)
        } else {
            store.setWork(place.label, place.coordinate)
        }
        onDismiss()
    }

    BackHandler {
        if (candidate != null) candidate = null else onDismiss()
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text(if (candidate == null) "Set ${target.title}" else "Confirm ${target.title}") },
                windowInsets = WindowInsets(0),
                navigationIcon = {
                    IconButton(onClick = onDismiss) {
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
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val chosen = candidate
            if (chosen != null) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(chosen.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            String.format(Locale.ROOT, "%.5f, %.5f", chosen.coordinate.latitude, chosen.coordinate.longitude),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Button(
                    onClick = { if (existing != null) confirmReplace = true else saveShortcut(chosen) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Save ${target.title}")
                }
                OutlinedButton(
                    onClick = { candidate = null },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Choose a different place")
                }
            } else {
                if (existing != null) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Current ${target.title}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(existing.label, fontWeight = FontWeight.SemiBold)
                            }
                            TextButton(onClick = {
                                if (target == ShortcutTarget.HOME) store.clearHome() else store.clearWork()
                                onDismiss()
                            }) {
                                Text("Remove ${target.title}", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = query,
                    onValueChange = {
                        query = it
                        error = null
                    },
                    label = { Text("Search for ${target.title}") },
                    singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        imeAction = androidx.compose.ui.text.input.ImeAction.Search
                    ),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                        onSearch = {
                            if (com.clusternav.core.group.GroupLink.looksLikeInvite(query)) {
                                results = emptyList()
                                error = "That looks like a group invitation, not a place."
                            } else {
                                scope.launch {
                                    placeLookup.search(query)
                                        .onSuccess {
                                            results = it
                                            if (it.isEmpty()) error = "No matching place found."
                                        }
                                        .onFailure { error = it.message }
                                }
                            }
                        }
                    ),
                    trailingIcon = {
                        IconButton(onClick = {
                            if (com.clusternav.core.group.GroupLink.looksLikeInvite(query)) {
                                results = emptyList()
                                error = "That looks like a group invitation, not a place."
                                return@IconButton
                            }
                            scope.launch {
                                placeLookup.search(query)
                                    .onSuccess {
                                        results = it
                                        if (it.isEmpty()) error = "No matching place found."
                                    }
                                    .onFailure { error = it.message }
                            }
                        }) {
                            Icon(Icons.Rounded.Search, contentDescription = "Search")
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                results.forEach { item ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                candidate = Favourite(label = item.title, coordinate = item.coordinate)
                            }
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(item.title, fontWeight = FontWeight.Medium)
                            if (item.subtitle.isNotBlank()) {
                                Text(item.subtitle, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = labelInput,
                    onValueChange = { labelInput = it },
                    label = { Text("Label (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = coordsInput,
                    onValueChange = {
                        coordsInput = it
                        error = null
                    },
                    label = { Text("Coordinates or Plus Code") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("shortcutCoordsField")
                )
                OutlinedButton(onClick = {
                    when (val parsed = DestinationInputParser.parse(coordsInput)) {
                        is DestinationParseResult.Success -> {
                            val lbl = labelInput.trim().ifBlank { target.title }
                            candidate = Favourite(label = lbl, coordinate = parsed.coordinate)
                        }
                        is DestinationParseResult.Failure -> error = "Enter valid lat,lon or a full Plus Code."
                    }
                }) {
                    Text("Use coordinates")
                }
                error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }

    if (confirmReplace && candidate != null) {
        val chosen = candidate!!
        AlertDialog(
            onDismissRequest = { confirmReplace = false },
            title = { Text("Replace ${target.title}?") },
            text = { Text("Replace your current ${target.title} shortcut with ${chosen.label}?") },
            confirmButton = {
                Button(onClick = {
                    confirmReplace = false
                    saveShortcut(chosen)
                }) { Text("Replace ${target.title}") }
            },
            dismissButton = {
                TextButton(onClick = { confirmReplace = false }) { Text("Cancel") }
            }
        )
    }
}
