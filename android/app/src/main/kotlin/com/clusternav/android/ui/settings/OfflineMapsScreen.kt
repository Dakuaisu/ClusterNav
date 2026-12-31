package com.clusternav.android.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.clusternav.android.navigation.OnDeviceRouter
import com.clusternav.android.navigation.RouterState
import com.clusternav.android.packs.OfflinePackStore
import com.clusternav.android.packs.PackStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfflineMapsScreen(
    store: OfflinePackStore,
    router: OnDeviceRouter? = null,
    onBack: () -> Unit
) {
    val routerStateFlow = remember(router) { router?.state ?: MutableStateFlow<RouterState?>(null) }
    val routerState by routerStateFlow.collectAsStateWithLifecycle()
    val revision by store.revision.collectAsStateWithLifecycle()
    val catalogue by store.catalogue.collectAsStateWithLifecycle()
    val isFetching by store.isFetchingList.collectAsStateWithLifecycle()
    val listProblem by store.listProblem.collectAsStateWithLifecycle()
    val storeProblem by store.problem.collectAsStateWithLifecycle()
    val usesMobileData by store.usesMobileData.collectAsStateWithLifecycle()
    var message by remember { mutableStateOf<String?>(null) }
    var confirmRemoveRegion by remember { mutableStateOf<Pair<String, String>?>(null) }
    var confirmRemoveAll by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        store.refreshCatalogue()
    }

    // Read revision so state updates recompose this screen whenever transfer/install progress ticks.
    val installed = remember(revision) { store.installed }
    val offered = remember(revision) { store.offered }
    val catalogueById = remember(catalogue) { catalogue?.regions.orEmpty().associateBy { it.id } }
    val updates = remember(revision) { store.updates }
    val installedBytes = remember(revision) { store.installedBytes }
    val freeBytes by produceState<Long?>(initialValue = null, installed.size, offered.size) {
        value = withContext(Dispatchers.IO) { store.freeBytes }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Offline maps") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { store.refreshCatalogue() }, enabled = !isFetching) {
                        if (isFetching) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Refresh list")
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
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Use mobile data", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "Packs can be hundreds of megabytes. Data Saver always pauses downloads.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(checked = usesMobileData, onCheckedChange = { store.setUsesMobileData(it) })
                        }
                        Text(
                            buildString {
                                append("Installed: ${OfflinePackStore.formatBytes(installedBytes)}")
                                freeBytes?.let { append(" · Free: ${OfflinePackStore.formatBytes(it)}") }
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            storeProblem?.let { err ->
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(err, color = MaterialTheme.colorScheme.error)
                            Button(onClick = { confirmRemoveAll = true }) { Text("Remove all offline maps") }
                        }
                    }
                }
            }

            val brokenRouter = routerState as? RouterState.Broken
            if (brokenRouter != null) {
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            "Offline routing failed its self-check (error ${brokenRouter.code}). Remove and re-download the region.",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
            }

            message?.let { err ->
                item {
                    Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }

            if (listProblem != null) {
                item {
                    val label = when (listProblem) {
                        OfflinePackStore.ListProblem.UNREACHABLE -> "Couldn't reach the offline maps list. Showing any saved list."
                        OfflinePackStore.ListProblem.UNREADABLE -> "The offline maps list couldn't be read."
                        OfflinePackStore.ListProblem.NEWER_APP -> "A newer version of ClusterNav is needed for this maps list."
                        null -> ""
                    }
                    Text(label, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }

            if (updates.isNotEmpty()) {
                item {
                    Button(
                        onClick = { message = store.updateAll() },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Update all (${OfflinePackStore.formatBytes(store.updateBytes)})")
                    }
                }
            }

            if (installed.isNotEmpty()) {
                item {
                    Text("Installed", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
                items(installed, key = { "inst-${it.id}" }) { region ->
                    RegionCard(
                        name = region.name,
                        detail = buildString {
                            append(OfflinePackStore.formatBytes(region.bytes))
                            if (region.map != null && region.routing != null) append(" · Map & routes")
                            else if (region.map != null) append(" · Map only")
                        },
                        status = store.statusOf(region.id),
                        heldBack = store.heldBackReason(region.id),
                        canDownload = catalogueById[region.id]?.needsNewerApp != true,
                        onDownload = { message = store.download(region.id) },
                        onStop = { store.stop(region.id) },
                        onRemove = { confirmRemoveRegion = region.id to region.name }
                    )
                }
            }

            for ((group, regions) in offered) {
                item {
                    Text(group, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
                }
                items(regions, key = { "off-${it.id}" }) { region ->
                    val bytes = (region.map?.bytes ?: 0L) + (region.routing?.bytes ?: 0L)
                    RegionCard(
                        name = region.name,
                        detail = buildString {
                            append(OfflinePackStore.formatBytes(bytes))
                            if (region.map != null && region.routing != null) append(" · Map & routes")
                            else if (region.needsNewerApp) append(" · Needs newer app")
                        },
                        status = store.statusOf(region.id),
                        heldBack = store.heldBackReason(region.id),
                        canDownload = !region.needsNewerApp,
                        onDownload = { message = store.download(region.id) },
                        onStop = { store.stop(region.id) },
                        onRemove = { confirmRemoveRegion = region.id to region.name }
                    )
                }
            }

            item {
                Text(
                    "Map and routing data © OpenStreetMap contributors, Open Database Licence 1.0.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }

    confirmRemoveRegion?.let { (id, name) ->
        AlertDialog(
            onDismissRequest = { confirmRemoveRegion = null },
            title = { Text("Remove $name?") },
            text = { Text("This deletes the downloaded map and routing files for $name from this phone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemoveRegion = null
                    store.remove(id)
                }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemoveRegion = null }) { Text("Cancel") }
            }
        )
    }
    if (confirmRemoveAll) {
        AlertDialog(
            onDismissRequest = { confirmRemoveAll = false },
            title = { Text("Remove all offline maps?") },
            text = { Text("This deletes every downloaded map and routing region from this phone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemoveAll = false
                    store.removeAll()
                }) { Text("Remove all", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemoveAll = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun RegionCard(
    name: String,
    detail: String,
    status: PackStatus,
    heldBack: String?,
    canDownload: Boolean = true,
    onDownload: () -> Unit,
    onStop: () -> Unit,
    onRemove: () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                when (status) {
                    PackStatus.Available -> Button(enabled = canDownload, onClick = onDownload) { Text("Download") }
                    is PackStatus.Downloading -> OutlinedButton(onClick = onStop) { Text("Stop") }
                    is PackStatus.Stopped -> Button(enabled = canDownload, onClick = onDownload) { Text("Resume") }
                    PackStatus.Checking -> Text("Checking…", style = MaterialTheme.typography.labelMedium)
                    PackStatus.Installing -> Text("Installing…", style = MaterialTheme.typography.labelMedium)
                    is PackStatus.Installed -> Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        if (status.updateAvailable) {
                            Button(enabled = canDownload, onClick = onDownload) { Text("Update") }
                        }
                        TextButton(onClick = onRemove) { Text("Remove") }
                    }
                    is PackStatus.Failed -> Button(enabled = canDownload, onClick = onDownload) { Text("Retry") }
                }
            }
            when (status) {
                is PackStatus.Downloading -> {
                    val progress = if (status.of > 0L) (status.received.toFloat() / status.of.toFloat()).coerceIn(0f, 1f) else 0f
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    Text(
                        heldBack ?: "${OfflinePackStore.formatBytes(status.received)} of ${OfflinePackStore.formatBytes(status.of)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                is PackStatus.Stopped -> {
                    Text(
                        "Stopped at ${OfflinePackStore.formatBytes(status.received)} of ${OfflinePackStore.formatBytes(status.of)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                is PackStatus.Failed -> {
                    Text(status.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                else -> Unit
            }
        }
    }
}
