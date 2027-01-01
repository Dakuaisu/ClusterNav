package com.clusternav.android.ui.googlemaps

import android.content.ClipData
import android.content.Intent
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.clusternav.android.googlemaps.CapturedTurnIcon
import com.clusternav.android.googlemaps.GoogleMapsBridge
import com.clusternav.android.googlemaps.ImportLabelsResult
import com.clusternav.android.ui.theme.RidePalette
import com.clusternav.core.googlemaps.TurnIconLabel
import com.clusternav.core.protocol.Maneuver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.Locale

private val NameableManeuvers: List<Pair<Maneuver, String>> = listOf(
    Maneuver.STRAIGHT to "Straight",
    Maneuver.TURN_LEFT to "Turn left",
    Maneuver.TURN_RIGHT to "Turn right",
    Maneuver.SLIGHT_LEFT to "Slight left",
    Maneuver.SLIGHT_RIGHT to "Slight right",
    Maneuver.SHARP_LEFT to "Sharp left",
    Maneuver.SHARP_RIGHT to "Sharp right",
    Maneuver.U_TURN_LEFT to "U-turn left",
    Maneuver.U_TURN_RIGHT to "U-turn right",
    Maneuver.KEEP_LEFT to "Keep left",
    Maneuver.KEEP_RIGHT to "Keep right",
    Maneuver.FORK_LEFT to "Fork left",
    Maneuver.FORK_RIGHT to "Fork right",
    Maneuver.RAMP_LEFT to "Exit / ramp left",
    Maneuver.RAMP_RIGHT to "Exit / ramp right",
    Maneuver.MERGE to "Merge",
    Maneuver.ROUNDABOUT_CLOCKWISE to "Roundabout (CW)",
    Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE to "Roundabout (CCW)",
    Maneuver.ARRIVAL to "Arrival"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TurnIconCaptureCard(bridge: GoogleMapsBridge) {
    val context = LocalContext.current
    val captureEnabled by bridge.captureEnabled.collectAsStateWithLifecycle()
    val captureCount by bridge.captureCount.collectAsStateWithLifecycle()
    val capturedIcons by bridge.capturedIcons.collectAsStateWithLifecycle()
    val knownTurnCount by bridge.knownTurnCount.collectAsStateWithLifecycle()
    var namingIcon by remember { mutableStateOf<CapturedTurnIcon?>(null) }
    var importMessage by remember { mutableStateOf<String?>(null) }
    var confirmingClear by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val importGen = bridge.currentCaptureGeneration()
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val read = stream.read(buf)
                            if (read <= 0) break
                            total += read
                            if (total > GoogleMapsBridge.MAX_IMPORT_BYTES) {
                                return@use ByteArray(GoogleMapsBridge.MAX_IMPORT_BYTES + 1)
                            }
                            out.write(buf, 0, read)
                        }
                        out.toByteArray()
                    }
                }.getOrNull()
            }
            if (bytes == null) {
                importMessage = "Couldn't open that file."
                return@launch
            }
            importMessage = when (val res = withContext(Dispatchers.IO) { bridge.importIconLabels(bytes, expectedGeneration = importGen) }) {
                is ImportLabelsResult.Success -> "Imported ${res.added + res.updated} turn ${if (res.added + res.updated == 1) "name" else "names"} (${res.total} total)."
                is ImportLabelsResult.Failure -> res.reason
            }
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "$knownTurnCount ${if (knownTurnCount == 1) "turn" else "turns"} known by name",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "A turn picture appears here only while riding towards that turn in Google Maps.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(onClick = {
                    runCatching {
                        importLauncher.launch(arrayOf("application/zip", "application/json", "*/*"))
                    }.onFailure {
                        importMessage = "No file picker is available on this phone."
                    }
                }) { Text("Import names") }
            }
            importMessage?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("Capture Google Maps notifications", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Off by default. Saves notification details and turn-icon pictures locally ($captureCount ${if (captureCount == 1) "entry" else "entries"}, ${capturedIcons.size} ${if (capturedIcons.size == 1) "icon" else "icons"}) so you can name icons on this phone and share a zip bundle.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = captureEnabled, onCheckedChange = { bridge.setCaptureEnabled(it) })
            }

            if (capturedIcons.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    capturedIcons.take(20).forEach { icon ->
                        val bitmap by produceState<ImageBitmap?>(initialValue = null, icon.pngPath) {
                            value = withContext(Dispatchers.IO) {
                                runCatching { BitmapFactory.decodeFile(icon.pngPath)?.asImageBitmap() }.getOrNull()
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp))
                                .padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            bitmap?.let { bmp ->
                                Image(
                                    bitmap = bmp,
                                    contentDescription = "Captured turn icon ${icon.hash}",
                                    modifier = Modifier
                                        .size(44.dp)
                                        .background(Color(0xFF0F3D31), RoundedCornerShape(8.dp))
                                        .padding(4.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = icon.label?.let { label ->
                                        val exit = label.roundaboutExit?.let { " exit $it" }.orEmpty()
                                        label.maneuver.name.lowercase(Locale.ROOT).replace('_', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) } + exit
                                    } ?: "Unknown icon",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                val sample = listOfNotNull(icon.sampleTitle, icon.sampleText)
                                    .map { it.trim() }
                                    .filter { it.isNotEmpty() }
                                    .joinToString(" · ")
                                Text(
                                    text = sample.ifBlank { icon.hash },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Column(horizontalAlignment = Alignment.End) {
                                TextButton(onClick = { namingIcon = icon }) {
                                    Text(if (icon.label != null) "Rename" else "Name turn")
                                }
                                if (icon.label != null) {
                                    TextButton(onClick = { bridge.removeIconLabel(icon.hash) }) {
                                        Text("Remove")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (captureCount > 0 || capturedIcons.isNotEmpty() || knownTurnCount > 0) {
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (captureCount > 0 || capturedIcons.isNotEmpty()) {
                        OutlinedButton(onClick = {
                            scope.launch {
                                val zip = withContext(Dispatchers.IO) { bridge.exportCaptureBundle() } ?: return@launch
                                runCatching {
                                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", zip)
                                    val send = Intent(Intent.ACTION_SEND).apply {
                                        type = "application/zip"
                                        putExtra(Intent.EXTRA_SUBJECT, "ClusterNav Google Maps capture")
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        clipData = ClipData.newRawUri("ClusterNav Google Maps capture", uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(send, "Share Google Maps capture"))
                                }.onFailure {
                                    importMessage = "Couldn't share capture bundle."
                                }
                            }
                        }) { Text("Share capture (.zip)") }
                    }
                    OutlinedButton(onClick = { confirmingClear = true }) { Text("Delete capture & names") }
                }
            }
        }
    }

    if (confirmingClear) {
        AlertDialog(
            onDismissRequest = { confirmingClear = false },
            title = { Text("Delete capture & names?") },
            text = { Text("This removes captured Google Maps notifications, icons and saved turn names from this phone.") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmingClear = false
                        bridge.clearCapture()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RidePalette.Danger, contentColor = Color.White)
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { confirmingClear = false }) { Text("Cancel") }
            }
        )
    }

    namingIcon?.let { target ->
        var selectedManeuver by remember(target.hash) {
            mutableStateOf(target.label?.maneuver ?: Maneuver.TURN_LEFT)
        }
        var selectedExit by remember(target.hash) {
            mutableStateOf(target.label?.roundaboutExit)
        }
        val isRoundabout = selectedManeuver == Maneuver.ROUNDABOUT_CLOCKWISE ||
            selectedManeuver == Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE
        AlertDialog(
            onDismissRequest = { namingIcon = null },
            title = { Text("Name turn icon") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "Choosing a turn applies to this icon immediately in Google Maps mode.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        NameableManeuvers.forEach { (m, label) ->
                            FilterChip(
                                selected = selectedManeuver == m,
                                onClick = { selectedManeuver = m },
                                label = { Text(label) }
                            )
                        }
                    }
                    if (isRoundabout) {
                        Text("Roundabout exit (optional)", style = MaterialTheme.typography.labelMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(
                                selected = selectedExit == null,
                                onClick = { selectedExit = null },
                                label = { Text("None") }
                            )
                            (1..8).forEach { exitNum ->
                                FilterChip(
                                    selected = selectedExit == exitNum,
                                    onClick = { selectedExit = exitNum },
                                    label = { Text("$exitNum") }
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    bridge.assignIconLabel(
                        target.hash,
                        TurnIconLabel(
                            maneuver = selectedManeuver,
                            roundaboutExit = if (isRoundabout) selectedExit else null
                        )
                    )
                    namingIcon = null
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { namingIcon = null }) { Text("Cancel") }
            }
        )
    }
}
