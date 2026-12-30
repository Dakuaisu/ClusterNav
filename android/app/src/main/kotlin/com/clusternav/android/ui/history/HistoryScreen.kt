package com.clusternav.android.ui.history

import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.rounded.Share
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
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.clusternav.android.persistence.RideHistoryStore
import com.clusternav.android.persistence.RideTrackStore
import com.clusternav.android.persistence.RouteLibrary
import com.clusternav.android.persistence.SavedRoute
import com.clusternav.android.ui.ride.formatDistance
import com.clusternav.android.ui.ride.formatDurationSeconds
import com.clusternav.android.ui.theme.RidePalette
import com.clusternav.core.history.HistoryMetrics
import com.clusternav.core.history.RideSummary
import com.clusternav.core.history.RideTrack
import com.clusternav.core.routing.GPXExport
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    historyStore: RideHistoryStore,
    trackStore: RideTrackStore,
    routeLibrary: RouteLibrary
) {
    val active by historyStore.rides.collectAsState()
    val archived by historyStore.archived.collectAsState()
    var rangeTab by remember { mutableIntStateOf(0) }
    var search by remember { mutableStateOf("") }
    var filterMode by remember { mutableStateOf("all") }
    var selectedRide by remember { mutableStateOf<RideSummary?>(null) }

    selectedRide?.let { ride ->
        RideRecapDetailScreen(
            ride = ride,
            track = remember(ride.id) { trackStore.load(ride.id) },
            onArchive = {
                historyStore.archive(ride.id)
                selectedRide = null
            },
            onDelete = {
                historyStore.delete(ride.id)
                trackStore.delete(ride.id)
                selectedRide = null
            },
            onSaveRoute = { route -> routeLibrary.add(route) },
            onBack = { selectedRide = null }
        )
        return
    }

    val pool = if (rangeTab == 0) active else (active + archived).distinctBy { it.id }.sortedByDescending { it.startedAtMs }
    val metrics = remember(pool) { HistoryMetrics.compute(pool) }
    val filtered = remember(pool, search, filterMode) {
        pool.filter { ride ->
            val matchesQuery = search.isBlank() || ride.title.contains(search, ignoreCase = true)
            val matchesFilter = when (filterMode) {
                "free" -> ride.about?.isFree == true
                "group" -> ride.about?.inGroup == true
                "archived" -> archived.any { it.id == ride.id }
                else -> true
            }
            matchesQuery && matchesFilter
        }
    }
    val dayFmt = remember { SimpleDateFormat("EEE d MMM yyyy", Locale.UK) }
    val grouped = remember(filtered) {
        filtered.groupBy { dayFmt.format(Date(it.startedAtMs)) }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("History") }) }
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
                        SummaryStat("Distance", formatDistance(metrics.totalMetres.roundToInt()))
                        SummaryStat("Time", formatDurationSeconds(metrics.totalSeconds.roundToInt()))
                        SummaryStat("Longest", formatDistance(metrics.longestMetres.roundToInt()))
                    }
                }
            }
            item {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    label = { Text("Search rides") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("all" to "All", "free" to "Free", "group" to "Group", "archived" to "Archive").forEach { (key, label) ->
                        FilterChip(
                            selected = filterMode == key,
                            onClick = { filterMode = key },
                            label = { Text(label) }
                        )
                    }
                }
            }
            if (grouped.isEmpty()) {
                item {
                    Text(
                        "No recorded rides yet. Turn on Record ride history in Settings to keep local summaries.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 20.dp)
                    )
                }
            }
            grouped.forEach { (day, rides) ->
                item(key = "hdr-$day") {
                    Text(day, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(rides, key = { it.id.raw }) { ride ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { selectedRide = ride }
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text(ride.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                "${formatDistance(ride.estimatedMetres.roundToInt())} · ${formatDurationSeconds(ride.activeSeconds.roundToInt())}",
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
    ride: RideSummary,
    track: RideTrack?,
    onArchive: () -> Unit,
    onDelete: () -> Unit,
    onSaveRoute: (SavedRoute) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    var scrubbedIdx by remember { mutableIntStateOf(-1) }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    val speeds = remember(track) { track?.points?.mapNotNull { it.speedMps?.times(3.6) }.orEmpty() }
    val altitudes = remember(track) { track?.points?.mapNotNull { it.altitudeMetres }.orEmpty() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(ride.title) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = onArchive) { Icon(Icons.Rounded.Archive, contentDescription = "Archive") }
                    IconButton(onClick = onDelete) { Icon(Icons.Rounded.Delete, contentDescription = "Delete") }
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
                    SummaryStat("Distance", formatDistance(ride.estimatedMetres.roundToInt()))
                    SummaryStat("Time", formatDurationSeconds(ride.activeSeconds.roundToInt()))
                    SummaryStat("Outcome", ride.outcome.name.lowercase(Locale.ROOT).replace('_', ' '))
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
                    "Speed: ${speeds[scrubbedIdx].roundToInt()} km/h"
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
                Text("Elevation", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Card(modifier = Modifier.fillMaxWidth()) {
                    ScrubChart(
                        values = altitudes,
                        colour = RidePalette.Success,
                        scrubbedIdx = -1,
                        onScrub = {},
                        modifier = Modifier.fillMaxWidth().height(120.dp).padding(12.dp)
                    )
                }
            }

            Button(
                onClick = {
                    val file = RideRecapCardRenderer.renderPng(context, ride, track)
                    shareFile(context, file, "image/png", "Share ride picture")
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Rounded.Share, contentDescription = null)
                Text("  Share as a picture")
            }

            if (track != null && track.coordinates.size >= 2) {
                OutlinedButton(
                    onClick = {
                        val id = runCatching { UUID.fromString(ride.id.raw) }.getOrElse { UUID(0L, 0L) }
                        val trimmed = GPXExport.withoutEnds(track.coordinates, track.gapIndices, emptyList(), id)
                        if (trimmed == null) {
                            statusMessage = "This ride is too short to trim start and finish for privacy."
                            return@OutlinedButton
                        }
                        val xml = GPXExport.trimmedRide(trimmed.points, trimmed.gaps)
                        val file = File(File(context.cacheDir, "shares").apply { mkdirs() }, "ClusterNav-ride.gpx")
                        com.clusternav.android.persistence.SafeFileIO.writeWithTempReplace(file) { it.writeText(xml) }
                        shareFile(context, file, "application/gpx+xml", "Share trimmed GPX")
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Export privacy-trimmed GPX")
                }

                OutlinedButton(
                    onClick = {
                        val dateLabel = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM)
                            .format(java.util.Date(ride.startedAtMs))
                        onSaveRoute(
                            SavedRoute(
                                name = "Ride on $dateLabel",
                                points = track.coordinates,
                                gaps = track.gapIndices,
                                distanceMetres = ride.estimatedMetres,
                                createdAtMs = ride.startedAtMs
                            )
                        )
                        statusMessage = "Saved to your route library."
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Save as reusable route")
                }
            }
            statusMessage?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun RecapMapCanvas(track: RideTrack, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val pts = track.coordinates
        if (pts.size < 2) return@Canvas
        val minLat = pts.minOf { it.latitude }
        val maxLat = pts.maxOf { it.latitude }
        val minLon = pts.minOf { it.longitude }
        val maxLon = pts.maxOf { it.longitude }
        val latSpan = (maxLat - minLat).coerceAtLeast(1e-4)
        val lonSpan = (maxLon - minLon).coerceAtLeast(1e-4)
        val scale = minOf(size.width / lonSpan, size.height / latSpan)
        val ox = (size.width - lonSpan * scale).toFloat() / 2f
        val oy = (size.height - latSpan * scale).toFloat() / 2f
        val breaks = track.gapIndices.toSet()
        val path = Path()
        pts.forEachIndexed { idx, c ->
            val x = ox + ((c.longitude - minLon) * scale).toFloat()
            val y = oy + ((maxLat - c.latitude) * scale).toFloat()
            if (idx == 0 || idx in breaks) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color = RidePalette.CyanTurn, style = Stroke(width = 6f))
    }
}

@Composable
private fun ScrubChart(
    values: List<Double>,
    colour: Color,
    scrubbedIdx: Int,
    onScrub: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Canvas(
        modifier = modifier.pointerInput(values) {
            detectHorizontalDragGestures(
                onDragEnd = { onScrub(-1) },
                onDragCancel = { onScrub(-1) }
            ) { change, _ ->
                val frac = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                onScrub((frac * (values.size - 1)).roundToInt())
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
            drawLine(Color.White.copy(alpha = 0.7f), Offset(sx, 0f), Offset(sx, size.height), strokeWidth = 2f)
        }
    }
}

private fun shareFile(context: android.content.Context, file: File, mimeType: String, title: String) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, title))
}
