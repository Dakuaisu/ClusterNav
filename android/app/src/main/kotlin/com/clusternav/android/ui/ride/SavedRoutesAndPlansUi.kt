package com.clusternav.android.ui.ride

import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AltRoute
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.clusternav.android.persistence.RidePlanStore
import com.clusternav.android.persistence.RouteLibrary
import com.clusternav.android.persistence.SavedRoute
import com.clusternav.android.ui.theme.RidePalette
import com.clusternav.core.destinations.RidePlan
import com.clusternav.core.routing.ElevationProfile
import com.clusternav.core.routing.GPXExport
import com.clusternav.core.routing.RouteWaypoint
import com.clusternav.core.session.SavedRouteRef
import java.io.File
import java.util.Locale

internal fun gpxDisplayName(contentResolver: ContentResolver, uri: Uri, fallback: String): String {
    val queried = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && !cursor.isNull(idx)) cursor.getString(idx) else null
            } else {
                null
            }
        }
    }.getOrNull()
    val raw = queried?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment?.substringAfterLast('/')
    return raw?.substringBeforeLast('.')?.trim()?.ifBlank { fallback } ?: fallback
}

fun shareGpxContent(context: Context, name: String, gpxXml: String): Boolean = try {
    val file = writeGpxShareFile(context, name, gpxXml)
    launchGpxShareIntent(context, file, name)
} catch (_: Exception) {
    false
}

private suspend fun shareGpxContentAsync(context: Context, name: String, gpxXml: String): Boolean {
    val file = withContext(Dispatchers.IO) {
        runCatching { writeGpxShareFile(context, name, gpxXml) }.getOrNull()
    } ?: return false
    return launchGpxShareIntent(context, file, name)
}

internal fun writeGpxShareFile(context: Context, name: String, gpxXml: String): File {
    val exportDir = File(context.cacheDir, "shares/gpx/${java.util.UUID.randomUUID()}").apply { mkdirs() }
    val safe = name.replace(Regex("[/\\\\:?%*|\"<>\\p{Cntrl}\\r\\n]+"), " ")
        .trim()
        .trim('.')
        .ifEmpty { "Route" }
    val file = File(exportDir, "$safe.gpx")
    com.clusternav.android.persistence.SafeFileIO.writeWithTempReplace(file) { tmp -> tmp.writeText(gpxXml) }
    return file
}

private fun launchGpxShareIntent(context: Context, file: File, name: String): Boolean = try {
    val safe = file.nameWithoutExtension.ifEmpty { name.ifEmpty { "Route" } }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "application/gpx+xml"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(safe, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "Share $safe").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
} catch (_: Exception) {
    false
}

fun savedRouteDetailLine(route: SavedRoute): String {
    var detail = formatDistance(route.distanceMetres.safeRoundToInt())
    val climb = route.elevation?.ascent
    if (climb != null && climb >= 50.0) {
        detail += " · ${climb.safeRoundToInt()} m of climbing"
    }
    if (route.waypoints.isNotEmpty()) {
        val count = route.waypoints.size
        detail += " · $count ${if (count == 1) "pin" else "pins"}"
    }
    return if (route.longestGapMetres > 500.0) {
        "$detail · has a ${formatDistance(route.longestGapMetres.safeRoundToInt())} gap with no road shown"
    } else {
        detail
    }
}

@Composable
fun RidePlansSection(
    planStore: RidePlanStore,
    onUsePlan: (RidePlan) -> Unit,
    onDeletePlan: (String) -> Unit
) {
    val planList by planStore.plans.collectAsStateWithLifecycle()
    if (planList.items.isEmpty()) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmingDelete by remember { mutableStateOf<RidePlan?>(null) }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Ride plans", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        planList.items.forEach { plan ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onUsePlan(plan) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Rounded.Bookmark, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(plan.name, fontWeight = FontWeight.Medium)
                        Text(
                            plan.summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = {
                        scope.launch {
                            val xml = withContext(Dispatchers.IO) { GPXExport.plan(plan) }
                            shareGpxContentAsync(context, plan.name, xml)
                        }
                    }) {
                        Icon(Icons.Rounded.Share, contentDescription = "Share ${plan.name}")
                    }
                    IconButton(onClick = { confirmingDelete = plan }) {
                        Icon(Icons.Rounded.Delete, contentDescription = "Delete ${plan.name}")
                    }
                }
            }
        }
        Text(
            "A plan keeps the destination, stops and route choices. Sharing sends the places and their names; a friend opens the file in ClusterNav.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    confirmingDelete?.let { plan ->
        AlertDialog(
            onDismissRequest = { confirmingDelete = null },
            title = { Text("Delete ride plan?") },
            text = { Text("Remove \"${plan.name}\" from your ride plans?") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmingDelete = null
                        onDeletePlan(plan.id)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RidePalette.Danger, contentColor = Color.White)
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { confirmingDelete = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
fun SavedRoutesSection(
    routeLibrary: RouteLibrary,
    routeMessage: String?,
    onImportBytes: (ByteArray, String) -> Unit,
    onImportError: (String) -> Unit,
    onRideRoute: (SavedRouteRef) -> Unit,
    onClearMessage: () -> Unit = {}
) {
    val routes by routeLibrary.routes.collectAsStateWithLifecycle()
    val problem by routeLibrary.problem.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var expandedId by remember { mutableStateOf<String?>(null) }
    var renamingId by remember { mutableStateOf<String?>(null) }
    var renameText by remember { mutableStateOf("") }
    var confirmingDeleteRoute by remember { mutableStateOf<SavedRoute?>(null) }
    var confirmingDiscard by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val res = com.clusternav.android.persistence.GpxUriReader.readBounded(context.contentResolver, uri)
                val name = if (res is com.clusternav.android.persistence.GpxReadResult.Ok) {
                    gpxDisplayName(context.contentResolver, uri, fallback = "GPX route")
                } else {
                    "GPX route"
                }
                res to name
            }
            when (val result = loaded.first) {
                is com.clusternav.android.persistence.GpxReadResult.TooLarge ->
                    onImportError(RouteLibrary.problemMessage(com.clusternav.core.routing.GPXFile.Problem.TooLarge()))
                is com.clusternav.android.persistence.GpxReadResult.Unreadable ->
                    onImportError("That file couldn't be opened.")
                is com.clusternav.android.persistence.GpxReadResult.Ok -> {
                    onImportBytes(result.bytes, loaded.second)
                }
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("GPX routes", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        routes.forEach { route ->
            val isExpanded = expandedId == route.id
            val isRenaming = renamingId == route.id
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onRideRoute(SavedRouteRef(route.id, reversed = false)) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.AltRoute, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(route.name, fontWeight = FontWeight.Medium)
                            Text(
                                savedRouteDetailLine(route),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = {
                            scope.launch {
                                val xml = withContext(Dispatchers.IO) { routeLibrary.gpx(route.id, withoutEnds = false) }
                                if (xml != null) shareGpxContentAsync(context, route.name, xml)
                            }
                        }) {
                            Icon(Icons.Rounded.Share, contentDescription = "Share ${route.name}")
                        }
                        IconButton(onClick = {
                            expandedId = if (isExpanded) null else route.id
                            if (isExpanded) renamingId = null
                        }) {
                            Icon(
                                if (isExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = "Options for ${route.name}"
                            )
                        }
                    }
                    if (isExpanded) {
                        HorizontalDivider()
                        if (isRenaming) {
                            OutlinedTextField(
                                value = renameText,
                                onValueChange = { renameText = it },
                                label = { Text("Route name") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = {
                                    val targetId = route.id
                                    val newName = renameText
                                    renamingId = null
                                    expandedId = null
                                    scope.launch {
                                        withContext(Dispatchers.IO) {
                                            routeLibrary.rename(targetId, newName)
                                        }
                                    }
                                }) { Text("Save") }
                                TextButton(onClick = { renamingId = null }) { Text("Cancel") }
                            }
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                OutlinedButton(
                                    onClick = {
                                        expandedId = null
                                        onRideRoute(SavedRouteRef(route.id, reversed = true))
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("Ride it in reverse") }
                                if (route.generated == true) {
                                    OutlinedButton(
                                        onClick = {
                                            val targetId = route.id
                                            expandedId = null
                                            scope.launch {
                                                withContext(Dispatchers.IO) {
                                                    routeLibrary.keepGenerated(targetId)
                                                }
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text("Keep this round trip") }
                                }
                                if (route.canShareWithoutEnds) {
                                    OutlinedButton(
                                        onClick = {
                                            scope.launch {
                                                val trimmed = withContext(Dispatchers.IO) {
                                                    routeLibrary.gpx(route.id, withoutEnds = true)
                                                }
                                                if (trimmed != null) {
                                                    shareGpxContentAsync(context, "Route", trimmed)
                                                } else {
                                                    onImportError("Too little is left of this route without its ends.")
                                                }
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) { Text("Share without at least 500 m at each end") }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(onClick = {
                                        renameText = route.name
                                        renamingId = route.id
                                    }) { Text("Rename") }
                                    TextButton(onClick = {
                                        confirmingDeleteRoute = route
                                    }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
                                }
                            }
                        }
                    }
                }
            }
        }

        OutlinedButton(
            onClick = {
                runCatching {
                    picker.launch(arrayOf("application/gpx+xml", "application/xml", "text/xml", "*/*"))
                }.onFailure {
                    onImportError("No file picker is available on this phone.")
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
            Text("  Import a GPX file")
        }

        routeMessage?.takeIf { it != problem }?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        problem?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (routeLibrary.isDiscardable) {
            if (confirmingDiscard) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Discard unreadable routes?", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        confirmingDiscard = false
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                routeLibrary.discardStored()
                            }
                        }
                    }) { Text("Discard", color = MaterialTheme.colorScheme.error) }
                    TextButton(onClick = { confirmingDiscard = false }) { Text("Cancel") }
                }
            } else {
                TextButton(onClick = { confirmingDiscard = true }) {
                    Text("Discard saved routes", color = MaterialTheme.colorScheme.error)
                }
            }
        }
        Text(
            "Follows the line in the file. Turns are worked out from its shape, so there are no road names. Sharing sends the whole line, which may begin at your home; options can leave out both ends.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    confirmingDeleteRoute?.let { route ->
        AlertDialog(
            onDismissRequest = { confirmingDeleteRoute = null },
            title = { Text("Remove GPX route?") },
            text = { Text("Remove \"${route.name}\" from your saved routes?") },
            confirmButton = {
                Button(
                    onClick = {
                        val targetId = route.id
                        confirmingDeleteRoute = null
                        expandedId = null
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                routeLibrary.delete(targetId)
                            }
                            onClearMessage()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RidePalette.Danger, contentColor = Color.White)
                ) { Text("Remove") }
            },
            dismissButton = {
                TextButton(onClick = { confirmingDeleteRoute = null }) { Text("Cancel") }
            }
        )
    }
}

@Composable
fun ElevationProfileCard(profile: ElevationProfile) {
    val lineColor = MaterialTheme.colorScheme.primary
    val fillColor = lineColor.copy(alpha = 0.16f)
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Climb", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            if (profile.samples.size >= 2) {
                val minEle = profile.samples.minOrNull() ?: 0.0
                val maxEle = profile.samples.maxOrNull() ?: 0.0
                val span = (maxEle - minEle).coerceAtLeast(1.0)
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(76.dp)
                ) {
                    val stroke = Path()
                    val fill = Path()
                    val count = profile.samples.size
                    profile.samples.forEachIndexed { idx, value ->
                        val x = size.width * idx.toFloat() / (count - 1).toFloat()
                        val norm = ((value - minEle) / span).toFloat().coerceIn(0f, 1f)
                        val y = size.height - norm * (size.height - 8f) - 4f
                        if (idx == 0) {
                            stroke.moveTo(x, y)
                            fill.moveTo(x, size.height)
                            fill.lineTo(x, y)
                        } else {
                            stroke.lineTo(x, y)
                            fill.lineTo(x, y)
                        }
                    }
                    fill.lineTo(size.width, size.height)
                    fill.close()
                    drawPath(fill, fillColor)
                    drawPath(stroke, lineColor, style = Stroke(width = 3f))
                    drawLine(
                        color = lineColor.copy(alpha = 0.25f),
                        start = Offset(0f, size.height - 1f),
                        end = Offset(size.width, size.height - 1f),
                        strokeWidth = 1f
                    )
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Up ${profile.ascent.safeRoundToInt()} m", style = MaterialTheme.typography.bodySmall)
                Text("Down ${profile.descent.safeRoundToInt()} m", style = MaterialTheme.typography.bodySmall)
                Text("Highest ${profile.highest.safeRoundToInt()} m", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
fun RouteWaypointsCard(waypoints: List<RouteWaypoint>) {
    if (waypoints.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    val count = waypoints.size
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    "$count ${if (count == 1) "place" else "places"} along the way",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Icon(
                    if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null
                )
            }
            if (expanded) {
                HorizontalDivider()
                waypoints.forEach { pin ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.Place, contentDescription = null, modifier = Modifier.size(16.dp))
                            val label = pin.name.ifBlank {
                                pin.kind.name.lowercase(Locale.ROOT).replaceFirstChar { it.titlecase(Locale.ROOT) }
                            }
                            Text(label, style = MaterialTheme.typography.bodySmall)
                        }
                        Text(
                            formatDistance(pin.alongMetres.safeRoundToInt()),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
