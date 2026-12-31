package com.clusternav.android.ui.settings

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.clusternav.android.hazards.HazardPackStore
import com.clusternav.android.hazards.InstalledHazardPack
import com.clusternav.android.ui.theme.RidePalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HazardPacksScreen(
    store: HazardPackStore,
    onChange: () -> Unit = {},
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var packs by remember { mutableStateOf<List<InstalledHazardPack>>(emptyList()) }
    var hasUnreadable by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<InstalledHazardPack?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }

    suspend fun refresh() {
        try {
            val loaded = withContext(Dispatchers.IO) {
                store.installedPacks() to store.unreadablePacks().isNotEmpty()
            }
            packs = loaded.first
            hasUnreadable = loaded.second
        } catch (e: Exception) {
            problem = e.message ?: "Couldn't read hazard data."
        }
    }

    LaunchedEffect(Unit) { refresh() }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                withContext(Dispatchers.IO) { store.importFromUri(context, uri) }
                onChange()
                refresh()
            } catch (e: Exception) {
                problem = e.message ?: "Couldn't import this hazard pack."
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Hazard data") },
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
            Text("Installed", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            if (packs.isEmpty()) {
                Text(
                    "No road alert data installed.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                packs.forEach { pack ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(pack.metadata.region, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                "${pack.metadata.sourceDate} · ${pack.metadata.count} places · ${Formatter.formatShortFileSize(context, pack.bytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                "${pack.metadata.attribution} (${pack.metadata.licence})",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = { removing = pack }) {
                                    Text("Remove", color = RidePalette.Danger)
                                }
                            }
                        }
                    }
                }
            }

            if (hasUnreadable) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            "Some hazard data on this phone can't be read. Remove it and import it again.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Button(
                            onClick = {
                                scope.launch {
                                    try {
                                        withContext(Dispatchers.IO) { store.removeUnreadable() }
                                        refresh()
                                    } catch (e: Exception) {
                                        problem = e.message ?: "Couldn't remove unreadable data."
                                    }
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = RidePalette.Danger, contentColor = Color.White)
                        ) { Text("Remove unreadable data") }
                    }
                }
            }

            Button(
                onClick = {
                    runCatching {
                        importer.launch(arrayOf("*/*"))
                    }.onFailure {
                        problem = "No file picker is available on this phone."
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Import hazard data") }
            Text(
                "Choose a hazard pack (.sqlite) from Files. The original stays where it is.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Text("© OpenStreetMap contributors", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
            Text(
                "Each pack shows the data's date. Not every speed breaker or camera is mapped.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    removing?.let { pack ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("Remove hazard data?") },
            text = { Text("Remove ${pack.metadata.region} from this phone?") },
            confirmButton = {
                Button(
                    onClick = {
                        val id = pack.id
                        removing = null
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { store.remove(id) }
                                onChange()
                                refresh()
                            } catch (e: Exception) {
                                problem = e.message ?: "Couldn't remove hazard data."
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RidePalette.Danger, contentColor = Color.White)
                ) { Text("Remove") }
            },
            dismissButton = {
                TextButton(onClick = { removing = null }) { Text("Cancel") }
            }
        )
    }

    problem?.let { msg ->
        AlertDialog(
            onDismissRequest = { problem = null },
            title = { Text("Hazard data") },
            text = { Text(msg) },
            confirmButton = { TextButton(onClick = { problem = null }) { Text("OK") } }
        )
    }
}
