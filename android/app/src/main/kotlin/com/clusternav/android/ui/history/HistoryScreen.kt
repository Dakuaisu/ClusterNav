package com.clusternav.android.ui.history

import android.content.ClipData
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.clusternav.android.persistence.RideHistoryStore
import com.clusternav.android.persistence.RideSettingsStore
import com.clusternav.core.destinations.Coordinate
import com.clusternav.android.persistence.RideTrackStore
import com.clusternav.android.persistence.RouteLibrary
import com.clusternav.android.persistence.SafeFileIO
import com.clusternav.android.persistence.SavedRoute
import com.clusternav.android.ui.ride.formatDistance
import com.clusternav.android.ui.ride.formatDurationSeconds
import com.clusternav.android.ui.ride.safeRoundToInt
import com.clusternav.android.ui.theme.RidePalette
import com.clusternav.core.history.HistoryMetrics
import com.clusternav.core.history.RideHistoryEntry
import com.clusternav.core.history.RideSummary
import com.clusternav.core.history.RideTrack
import com.clusternav.core.routing.GPXExport
import com.clusternav.core.session.RideId
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HistoryScreen(
    historyStore: RideHistoryStore,
    trackStore: RideTrackStore,
    routeLibrary: RouteLibrary,
    settingsStore: RideSettingsStore? = null,
    onSetRememberDestinations: ((Boolean) -> Unit)? = null,
    onSetRecordRideHistory: ((Boolean) -> Unit)? = null,
    onSetRecordGpsTracks: ((Boolean) -> Unit)? = null
) {
    val active by historyStore.rides.collectAsStateWithLifecycle()
    val archived by historyStore.archived.collectAsStateWithLifecycle()
    val archiveTotals by historyStore.archiveTotals.collectAsStateWithLifecycle()
    val trackMetas by trackStore.tracks.collectAsStateWithLifecycle()
    var rangeTab by androidx.compose.runtime.saveable.rememberSaveable { mutableIntStateOf(0) }
    var search by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var filter by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(RideHistoryEntry.Filter.ALL) }
    var selectedIdRaw by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<String?>(null) }
    val selectedId: RideId? = selectedIdRaw?.let(::RideId)
    fun setSelectedId(id: RideId?) {
        selectedIdRaw = id?.raw
    }
    var showingSettings by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }

    val dayFmt = remember { SimpleDateFormat("EEE d MMM yyyy", Locale.getDefault()) }

    if (showingSettings && settingsStore != null) {
        HistorySettingsScreen(
            settingsStore = settingsStore,
            historyStore = historyStore,
            trackStore = trackStore,
            onSetRememberDestinations = onSetRememberDestinations,
            onSetRecordRideHistory = onSetRecordRideHistory,
            onSetRecordGpsTracks = onSetRecordGpsTracks,
            onBack = { showingSettings = false }
        )
        return
    }

    val allEntries = remember(active, archived, trackMetas, rangeTab) {
        val summaries = if (rangeTab == 0) active else (active + archived).distinctBy { it.id }
        RideHistoryEntry.merged(summaries = summaries, tracks = trackMetas)
    }

    selectedId?.let { id ->
        val entry = allEntries.firstOrNull { it.id == id }
        LaunchedEffect(id, entry) {
            if (entry == null) setSelectedId(null)
        }
        val ride = entry?.summary
        val track by produceState<RideTrack?>(initialValue = null, id, entry?.track) {
            value = if (entry?.track != null) withContext(Dispatchers.IO) { trackStore.load(id) } else null
        }
        if (entry != null) {
            RideRecapDetailScreen(
                entry = entry,
                ride = ride,
                track = track,
                onArchive = if (ride != null) {
                    {
                        historyStore.archive(ride.id)
                        setSelectedId(null)
                    }
                } else {
                    null
                },
                onDeleteSummary = if (ride != null) {
                    {
                        historyStore.delete(ride.id)
                        if (track == null) setSelectedId(null)
                    }
                } else {
                    null
                },
                onDeleteTrack = if (track != null || entry.track != null) {
                    {
                        trackStore.delete(id)
                        if (ride == null) setSelectedId(null)
                    }
                } else {
                    null
                },
                onSaveRoute = { route -> routeLibrary.add(route) },
                onBack = { setSelectedId(null) }
            )
            return
        }
    }

    val metrics = remember(allEntries, archiveTotals, rangeTab) {
        if (rangeTab == 0) {
            HistoryMetrics.computeEntries(allEntries)
        } else {
            HistoryMetrics.computeEntries(allEntries, archiveTotals)
        }
    }
    val filtered = remember(allEntries, search, filter) {
        allEntries.filter { entry ->
            entry.matches(filter) && entry.matches(search, dayFmt.format(Date(entry.startedAtMs)))
        }
    }
    val grouped = remember(filtered) {
        filtered.groupBy { dayFmt.format(Date(it.startedAtMs)) }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text("History") },
                windowInsets = WindowInsets(0),
                actions = {
                    if (settingsStore != null) {
                        IconButton(onClick = { showingSettings = true }) {
                            Icon(Icons.Rounded.Settings, contentDescription = "History settings")
                        }
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = rangeTab == 0,
                        onClick = { rangeTab = 0 },
                        shape = SegmentedButtonDefaults.itemShape(0, 2)
                    ) { Text("30 days") }
                    SegmentedButton(
                        selected = rangeTab == 1,
                        onClick = { rangeTab = 1 },
                        shape = SegmentedButtonDefaults.itemShape(1, 2)
                    ) { Text("All time") }
                }
            }
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        SummaryStat("Rides", "${metrics.rideCount}")
                        SummaryStat("Distance", formatDistance(metrics.totalMetres.safeRoundToInt()))
                        SummaryStat("Time", formatDurationSeconds(metrics.totalSeconds.safeRoundToInt()))
                        SummaryStat("Longest", formatDistance(metrics.longestMetres.safeRoundToInt()))
                    }
                }
            }
            item {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    label = { Text("Search destination or date") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    RideHistoryEntry.Filter.entries.forEach { choice ->
                        FilterChip(
                            selected = filter == choice,
                            onClick = { filter = choice },
                            label = { Text(choice.title) }
                        )
                    }
                }
            }
            if (grouped.isEmpty()) {
                item {
                    Text(
                        "No recorded rides yet. Turn on ride summaries or GPS recording in History settings.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 20.dp)
                    )
                }
            }
            grouped.forEach { (day, entries) ->
                item(key = "hdr-$day") {
                    Text(day, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(entries, key = { it.id.raw }) { entry ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { setSelectedId(entry.id) }
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(entry.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            val detail = buildString {
                                append(formatDistance(entry.estimatedMetres.safeRoundToInt()))
                                append(" · ")
                                append(formatDurationSeconds(entry.activeSeconds.safeRoundToInt()))
                                if (entry.summary == null) append(" · Track only")
                                entry.track?.takeIf { !it.complete }?.let { append(" · Incomplete") }
                            }
                            Text(
                                detail,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HistorySettingsScreen(
    settingsStore: RideSettingsStore,
    historyStore: RideHistoryStore,
    trackStore: RideTrackStore,
    onSetRememberDestinations: ((Boolean) -> Unit)? = null,
    onSetRecordRideHistory: ((Boolean) -> Unit)? = null,
    onSetRecordGpsTracks: ((Boolean) -> Unit)? = null,
    onBack: () -> Unit
) {
    val settings by settingsStore.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    var confirmDeleteSummaries by remember { mutableStateOf(false) }
    var confirmDeleteTracks by remember { mutableStateOf(false) }

    BackHandler(onBack = onBack)

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text("History settings") },
                windowInsets = WindowInsets(0),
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
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Record ride history", modifier = Modifier.weight(1f))
                Switch(
                    checked = settings.recordRideHistory,
                    onCheckedChange = { on ->
                        if (onSetRecordRideHistory != null) {
                            onSetRecordRideHistory(on)
                        } else {
                            settingsStore.update { it.copy(recordRideHistory = on) }
                            if (!on) historyStore.discardCurrentRecording()
                        }
                    }
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Record GPS tracks", modifier = Modifier.weight(1f))
                Switch(
                    checked = settings.recordGpsTracks,
                    onCheckedChange = { on ->
                        if (onSetRecordGpsTracks != null) {
                            onSetRecordGpsTracks(on)
                        } else {
                            settingsStore.update { it.copy(recordGpsTracks = on) }
                            if (!on) trackStore.discardActive()
                        }
                    }
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Remember destination names", modifier = Modifier.weight(1f))
                Switch(
                    checked = settings.rememberDestinations,
                    onCheckedChange = { on ->
                        if (onSetRememberDestinations != null) {
                            onSetRememberDestinations(on)
                        } else {
                            settingsStore.update { it.copy(rememberDestinations = on) }
                            if (!on) {
                                historyStore.forgetDestinationNames()
                                trackStore.forgetDestinationNames()
                            }
                        }
                    }
                )
            }
            HorizontalDivider()
            OutlinedButton(
                onClick = {
                    scope.launch {
                        val file = withContext(Dispatchers.IO) {
                            runCatching {
                                val target = File(File(context.cacheDir, "shares").apply { mkdirs() }, "ClusterNav-history.json")
                                val json = historyStore.exportJson()
                                SafeFileIO.writeWithTempReplace(target) { it.writeText(json) }
                                target
                            }.getOrNull()
                        }
                        if (file != null) {
                            shareFile(context, file, "application/json", "Export ride history")
                        } else {
                            status = "Couldn't export ride history."
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Export history JSON") }
            TextButton(onClick = { confirmDeleteSummaries = true }) {
                Text("Delete all ride summaries", color = MaterialTheme.colorScheme.error)
            }
            TextButton(onClick = { confirmDeleteTracks = true }) {
                Text("Delete all GPS tracks", color = MaterialTheme.colorScheme.error)
            }
            status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }

    if (confirmDeleteSummaries) {
        AlertDialog(
            onDismissRequest = { confirmDeleteSummaries = false },
            title = { Text("Delete all ride summaries?") },
            text = { Text("This removes every saved and archived ride summary from this phone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteSummaries = false
                    historyStore.clearAll()
                    status = "Deleted all ride summaries."
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteSummaries = false }) { Text("Cancel") }
            }
        )
    }
    if (confirmDeleteTracks) {
        AlertDialog(
            onDismissRequest = { confirmDeleteTracks = false },
            title = { Text("Delete all GPS tracks?") },
            text = { Text("This removes every recorded GPS track from this phone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteTracks = false
                    trackStore.clearAll()
                    status = "Deleted all GPS tracks."
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteTracks = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun SummaryStat(label: String, value: String) {
    Column {
        Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RideRecapDetailScreen(
    entry: RideHistoryEntry,
    ride: RideSummary?,
    track: RideTrack?,
    onArchive: (() -> Unit)?,
    onDeleteSummary: (() -> Unit)?,
    onDeleteTrack: (() -> Unit)?,
    onSaveRoute: (SavedRoute) -> String?,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var scrubbedIdx by remember { mutableIntStateOf(-1) }
    var scrubbedAltIdx by remember { mutableIntStateOf(-1) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var hideEndsOnExport by remember { mutableStateOf(true) }
    var choosingSaveTrim by remember { mutableStateOf(false) }
    var exportingPicture by remember { mutableStateOf(false) }
    var confirmDeleteSummary by remember { mutableStateOf(false) }
    var confirmDeleteTrack by remember { mutableStateOf(false) }

    val speeds = remember(track) { track?.points?.mapNotNull { it.speedMps?.times(3.6) }.orEmpty() }
    val altitudes = remember(track) { track?.points?.mapNotNull { it.altitudeMetres }.orEmpty() }
    val highest = track?.highestMetres ?: entry.highestMetres

    BackHandler(onBack = onBack)

    Scaffold(
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                title = { Text(entry.title) },
                windowInsets = WindowInsets(0),
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (onArchive != null) {
                        IconButton(onClick = onArchive) { Icon(Icons.Rounded.Archive, contentDescription = "Archive") }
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
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    SummaryStat("Distance", formatDistance(entry.estimatedMetres.safeRoundToInt()))
                    SummaryStat("Time", formatDurationSeconds(entry.activeSeconds.safeRoundToInt()))
                    SummaryStat("Highest", highest?.let { "${it.safeRoundToInt()} m" } ?: "—")
                    ride?.let {
                        SummaryStat("Outcome", it.outcome.name.lowercase(Locale.ROOT).replace('_', ' '))
                    }
                }
            }

            if (track != null && track.coordinates.size >= 2) {
                Text("Route shape", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Card(modifier = Modifier.fillMaxWidth()) {
                    RecapMapCanvas(track = track, modifier = Modifier.fillMaxWidth().height(180.dp).padding(12.dp))
                }
            }

            if (speeds.size >= 2) {
                val activeLabel = if (scrubbedIdx in speeds.indices) {
                    "Speed: ${speeds[scrubbedIdx].safeRoundToInt()} km/h"
                } else {
                    "Speed (drag to inspect)"
                }
                Text(activeLabel, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Card(modifier = Modifier.fillMaxWidth()) {
                    ScrubChart(
                        values = speeds,
                        colour = RidePalette.CyanTurn,
                        scrubbedIdx = scrubbedIdx,
                        onScrub = { scrubbedIdx = it },
                        modifier = Modifier.fillMaxWidth().height(120.dp).padding(12.dp)
                    )
                }
            }

            if (altitudes.size >= 2) {
                val altLabel = if (scrubbedAltIdx in altitudes.indices) {
                    "Elevation: ${altitudes[scrubbedAltIdx].safeRoundToInt()} m"
                } else {
                    "Elevation (drag to inspect)"
                }
                Text(altLabel, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Card(modifier = Modifier.fillMaxWidth()) {
                    ScrubChart(
                        values = altitudes,
                        colour = RidePalette.Success,
                        scrubbedIdx = scrubbedAltIdx,
                        onScrub = { scrubbedAltIdx = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(120.dp)
                            .padding(12.dp)
                            .semantics { contentDescription = "Elevation chart" }
                    )
                }
            }

            if (ride != null) {
                Button(
                    enabled = !exportingPicture,
                    onClick = {
                        if (exportingPicture) return@Button
                        exportingPicture = true
                        scope.launch {
                            try {
                                runCatching {
                                    val file = withContext(Dispatchers.Default) {
                                        RideRecapCardRenderer.renderPng(context, ride, track)
                                    }
                                    shareFile(context, file, "image/png", "Share ride picture")
                                }.onFailure {
                                    statusMessage = "Couldn't export ride picture."
                                }
                            } finally {
                                exportingPicture = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = null)
                    androidx.compose.foundation.layout.Spacer(Modifier.height(0.dp).padding(start = 6.dp))
                    Text("Share as a picture")
                }
            }

            if (track != null && track.coordinates.size >= 2) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Hide start and end (at least 500 m)", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    Switch(checked = hideEndsOnExport, onCheckedChange = { hideEndsOnExport = it })
                }
                OutlinedButton(
                    onClick = {
                        scope.launch {
                            val id = runCatching { UUID.fromString(entry.id.raw) }.getOrElse { UUID(0L, 0L) }
                            val result = withContext(Dispatchers.IO) {
                                val xml = if (hideEndsOnExport) {
                                    val trimmed = GPXExport.withoutEnds(track.coordinates, track.gapIndices, emptyList(), id)
                                        ?: return@withContext Result.failure<File>(IllegalStateException("short"))
                                    GPXExport.trimmedRide(trimmed.points, trimmed.gaps)
                                } else {
                                    GPXExport.trimmedRide(track.coordinates, track.gapIndices)
                                }
                                runCatching {
                                    val file = File(File(context.cacheDir, "shares").apply { mkdirs() }, "ClusterNav-ride.gpx")
                                    SafeFileIO.writeWithTempReplace(file) { it.writeText(xml) }
                                    file
                                }
                            }
                            result.onSuccess { file ->
                                try {
                                    shareFile(context, file, "application/gpx+xml", "Share GPX")
                                } catch (_: Exception) {
                                    statusMessage = "Couldn't export GPX file."
                                }
                            }.onFailure { err ->
                                statusMessage = if (err.message == "short") {
                                    "This ride is too short to trim start and finish for privacy."
                                } else {
                                    "Couldn't export GPX file."
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Export GPX") }

                OutlinedButton(
                    onClick = { choosingSaveTrim = true },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Save as a route to ride again") }
            }

            HorizontalDivider()
            onDeleteSummary?.let {
                TextButton(onClick = { confirmDeleteSummary = true }) {
                    Icon(Icons.Rounded.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                    androidx.compose.foundation.layout.Spacer(Modifier.height(0.dp).padding(start = 6.dp))
                    Text("Delete ride summary", color = MaterialTheme.colorScheme.error)
                }
            }
            onDeleteTrack?.let {
                TextButton(onClick = { confirmDeleteTrack = true }) {
                    Icon(Icons.Rounded.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                    androidx.compose.foundation.layout.Spacer(Modifier.height(0.dp).padding(start = 6.dp))
                    Text("Delete GPS track", color = MaterialTheme.colorScheme.error)
                }
            }
            statusMessage?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    if (confirmDeleteSummary && onDeleteSummary != null) {
        AlertDialog(
            onDismissRequest = { confirmDeleteSummary = false },
            title = { Text("Delete ride summary?") },
            text = { Text("This removes the saved summary for this ride from this phone.") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmDeleteSummary = false
                        onDeleteSummary()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RidePalette.Danger, contentColor = Color.White)
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteSummary = false }) { Text("Cancel") }
            }
        )
    }

    if (confirmDeleteTrack && onDeleteTrack != null) {
        AlertDialog(
            onDismissRequest = { confirmDeleteTrack = false },
            title = { Text("Delete GPS track?") },
            text = { Text("This removes the recorded GPS track for this ride from this phone.") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmDeleteTrack = false
                        onDeleteTrack()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RidePalette.Danger, contentColor = Color.White)
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteTrack = false }) { Text("Cancel") }
            }
        )
    }

    if (choosingSaveTrim && track != null) {
        AlertDialog(
            onDismissRequest = { choosingSaveTrim = false },
            title = { Text("Leave out the start and end?") },
            text = { Text("Useful when the ride began or ended in a driveway or car park.") },
            confirmButton = {
                Button(onClick = {
                    choosingSaveTrim = false
                    scope.launch {
                        val msg = withContext(Dispatchers.IO) {
                            val id = runCatching { UUID.fromString(entry.id.raw) }.getOrElse { UUID(0L, 0L) }
                            val trimmed = GPXExport.withoutEnds(track.coordinates, track.gapIndices, emptyList(), id)
                                ?: return@withContext "This ride is too short to trim start and finish."
                            val dateLabel = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM)
                                .format(Date(entry.startedAtMs))
                            onSaveRoute(
                                SavedRoute(
                                    name = "Ride on $dateLabel",
                                    points = trimmed.points,
                                    gaps = trimmed.gaps,
                                    distanceMetres = trimmed.distanceMetres,
                                    createdAtMs = entry.startedAtMs
                                )
                            ) ?: "Saved trimmed route to your route library."
                        }
                        statusMessage = msg
                    }
                }) { Text("Leave out at least 500 m at each end") }
            },
            dismissButton = {
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    TextButton(onClick = {
                        choosingSaveTrim = false
                        scope.launch {
                            val msg = withContext(Dispatchers.IO) {
                                val dateLabel = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM)
                                    .format(Date(entry.startedAtMs))
                                onSaveRoute(
                                    SavedRoute(
                                        name = "Ride on $dateLabel",
                                        points = track.coordinates,
                                        gaps = track.gapIndices,
                                        distanceMetres = entry.estimatedMetres,
                                        createdAtMs = entry.startedAtMs
                                    )
                                ) ?: "Saved to your route library."
                            }
                            statusMessage = msg
                        }
                    }) { Text("Save the whole ride") }
                    TextButton(onClick = { choosingSaveTrim = false }) { Text("Cancel") }
                }
            }
        )
    }
}

@Composable
private fun RecapMapCanvas(track: RideTrack, modifier: Modifier = Modifier) {
    val prepared = remember(track) {
        val pts = track.coordinates
        if (pts.size < 2) {
            null
        } else {
            val breaks = track.gapIndices.toSet()
            val rawSegments = mutableListOf<MutableList<Coordinate>>()
            pts.forEachIndexed { idx, c ->
                if (idx == 0 || idx in breaks) {
                    rawSegments.add(mutableListOf(c))
                } else {
                    rawSegments.last().add(c)
                }
            }
            val simplifiedSegments = rawSegments.map { simplifyRecapSegment(unwrapLongitudeSegment(it), maxPoints = 2_000) }
            val allPts = simplifiedSegments.flatten()
            if (allPts.isEmpty()) null else Triple(simplifiedSegments, allPts.minOf { it.latitude } to allPts.maxOf { it.latitude }, allPts.minOf { it.lon } to allPts.maxOf { it.lon })
        }
    }
    Canvas(modifier = modifier) {
        val (simplifiedSegments, latBounds, lonBounds) = prepared ?: return@Canvas
        val (minLat, maxLat) = latBounds
        val (minLon, maxLon) = lonBounds
        val latSpan = (maxLat - minLat).coerceAtLeast(1e-4)
        val lonSpan = (maxLon - minLon).coerceAtLeast(1e-4)
        val scale = minOf(size.width / lonSpan, size.height / latSpan)
        val ox = (size.width - lonSpan * scale).toFloat() / 2f
        val oy = (size.height - latSpan * scale).toFloat() / 2f
        val path = Path()
        for (seg in simplifiedSegments) {
            if (seg.size < 2) continue
            seg.forEachIndexed { idx, p ->
                val x = ox + ((p.lon - minLon) * scale).toFloat()
                val y = oy + ((maxLat - p.latitude) * scale).toFloat()
                if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
        }
        drawPath(path, color = RidePalette.CyanTurn, style = Stroke(width = 6f))
    }
}

internal data class UnwrappedPoint(val latitude: Double, val lon: Double)

internal fun unwrapLongitudeSegment(points: List<Coordinate>): List<UnwrappedPoint> {
    if (points.isEmpty()) return emptyList()
    val out = ArrayList<UnwrappedPoint>(points.size)
    var prevLon = points.first().longitude
    out.add(UnwrappedPoint(points.first().latitude, prevLon))
    for (i in 1 until points.size) {
        val c = points[i]
        var lon = c.longitude
        val turns = kotlin.math.round((prevLon - lon) / 360.0)
        lon += turns * 360.0
        prevLon = lon
        out.add(UnwrappedPoint(c.latitude, lon))
    }
    return out
}

internal fun simplifyRecapSegment(
    points: List<UnwrappedPoint>,
    maxPoints: Int = 2_000
): List<UnwrappedPoint> {
    if (points.size <= maxPoints) return points
    var toleranceMetres = 3.0
    var current = points
    while (current.size > maxPoints && toleranceMetres < 100_000.0) {
        current = douglasPeucker(points, toleranceMetres)
        toleranceMetres *= 2.0
    }
    if (current.size <= maxPoints) return current
    val step = (points.size - 1).toDouble() / (maxPoints - 1).toDouble()
    return List(maxPoints) { i ->
        points[(i * step).safeRoundToInt().coerceIn(0, points.lastIndex)]
    }
}

private fun douglasPeucker(points: List<UnwrappedPoint>, toleranceMetres: Double): List<UnwrappedPoint> {
    if (points.size <= 2) return points
    val keep = BooleanArray(points.size)
    keep[0] = true
    keep[points.lastIndex] = true
    val stack = ArrayDeque<Pair<Int, Int>>()
    stack.addLast(0 to points.lastIndex)
    val cosLat = kotlin.math.cos(Math.toRadians(points[points.size / 2].latitude)).coerceAtLeast(1e-3)
    while (stack.isNotEmpty()) {
        val (start, end) = stack.removeLast()
        if (end <= start + 1) continue
        val a = points[start]
        val b = points[end]
        val dx = (b.lon - a.lon) * 111_320.0 * cosLat
        val dy = (b.latitude - a.latitude) * 110_574.0
        val segLenSq = dx * dx + dy * dy
        var maxDist = -1.0
        var maxIdx = start
        for (i in (start + 1) until end) {
            val p = points[i]
            val px = (p.lon - a.lon) * 111_320.0 * cosLat
            val py = (p.latitude - a.latitude) * 110_574.0
            val dist = if (segLenSq < 1e-6) {
                kotlin.math.hypot(px, py)
            } else {
                val t = ((px * dx + py * dy) / segLenSq).coerceIn(0.0, 1.0)
                kotlin.math.hypot(px - t * dx, py - t * dy)
            }
            if (dist > maxDist) {
                maxDist = dist
                maxIdx = i
            }
        }
        if (maxDist > toleranceMetres) {
            keep[maxIdx] = true
            stack.addLast(start to maxIdx)
            stack.addLast(maxIdx to end)
        }
    }
    return points.filterIndexed { idx, _ -> keep[idx] }
}

@Composable
private fun ScrubChart(
    values: List<Double>,
    colour: Color,
    scrubbedIdx: Int,
    onScrub: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val scrubberColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
    Canvas(
        modifier = modifier.pointerInput(values) {
            detectHorizontalDragGestures(
                onDragEnd = { onScrub(-1) },
                onDragCancel = { onScrub(-1) }
            ) { change, _ ->
                if (size.width <= 0 || values.size < 2) return@detectHorizontalDragGestures
                val frac = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                onScrub((frac * (values.size - 1)).roundToInt().coerceIn(0, values.lastIndex))
            }
        }
    ) {
        if (values.size < 2) return@Canvas
        val minV = values.minOrNull() ?: 0.0
        val maxV = values.maxOrNull() ?: 1.0
        val span = (maxV - minV).coerceAtLeast(1.0)
        val path = Path()
        values.forEachIndexed { idx, v ->
            val x = size.width * idx.toFloat() / (values.size - 1).toFloat()
            val y = size.height - size.height * ((v - minV) / span).toFloat()
            if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color = colour, style = Stroke(width = 4f))
        if (scrubbedIdx in values.indices) {
            val sx = size.width * scrubbedIdx.toFloat() / (values.size - 1).toFloat()
            drawLine(scrubberColor, Offset(sx, 0f), Offset(sx, size.height), strokeWidth = 2f)
        }
    }
}

private fun shareFile(context: android.content.Context, file: File, mimeType: String, title: String) {
    runCatching {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(title, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, title))
    }
}
