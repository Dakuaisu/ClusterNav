package com.clusternav.android.ui.vault

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.clusternav.android.ui.theme.RidePalette
import com.clusternav.android.vault.DocumentVault
import com.clusternav.android.vault.VaultDocument
import com.clusternav.android.vault.VaultError
import com.clusternav.android.vault.VaultException
import com.clusternav.android.vault.VaultFileReader
import com.clusternav.android.vault.VaultPendingImport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VaultScreen(
    vault: DocumentVault,
    isSceneActive: Boolean,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by vault.state.collectAsState()
    val documents by vault.documents.collectAsState()
    val missing by vault.missingDocuments.collectAsState()
    val problem by vault.problem.collectAsState()
    val deletionNeedsRetry by vault.deletionNeedsRetry.collectAsState()
    val remindersEnabled = vault.reminders?.enabled?.collectAsState()?.value ?: false
    val reminderProblem = vault.reminders?.problem?.collectAsState()?.value

    var viewingId by remember { mutableStateOf<String?>(null) }
    var pendingImport by remember { mutableStateOf<VaultPendingImport?>(null) }
    var editingDoc by remember { mutableStateOf<VaultDocument?>(null) }
    var confirmingDeleteAll by remember { mutableStateOf(false) }
    var showingRebind by remember { mutableStateOf(false) }
    var rebindSucceeded by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(state, isSceneActive) {
        if (state != DocumentVault.State.UNLOCKED || !isSceneActive) {
            pendingImport = null
            editingDoc = null
            viewingId = null
            showingRebind = false
            confirmingDeleteAll = false
        }
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                val imported = withContext(Dispatchers.IO) { VaultFileReader.read(context, uri) }
                if (state == DocumentVault.State.UNLOCKED && isSceneActive) {
                    pendingImport = imported
                }
            } catch (e: VaultException) {
                message = when (e.error) {
                    VaultError.TOO_LARGE -> "A document can be at most 15 MB."
                    VaultError.CORRUPT -> "This PDF can't be read. If it has a password, remove that first."
                    else -> "Couldn't read that file. Try again."
                }
            } catch (_: Exception) {
                message = "Couldn't read that file. Try again."
            }
        }
    }

    viewingId?.let { id ->
        VaultDocumentViewer(
            vault = vault,
            documentId = id,
            isSceneActive = isSceneActive,
            onBack = { viewingId = null }
        )
        return
    }

    if (!isSceneActive) {
        Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Documents") },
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
            (problem ?: message)?.let { msg ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(msg, color = RidePalette.Warning, modifier = Modifier.padding(14.dp))
                }
            }
            if (rebindSucceeded) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        if (state == DocumentVault.State.UNLOCKED) "The document key was rebound."
                        else "The document key was rebound. Unlock the documents again.",
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }

            when (state) {
                DocumentVault.State.EMPTY, DocumentVault.State.LOCKED -> {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Documents stay only on this phone and are not in a backup. A new or reset phone won't have them.")
                            if (!deletionNeedsRetry) {
                                Button(
                                    onClick = {
                                        message = null
                                        rebindSucceeded = false
                                        scope.launch {
                                            if (vault.unlock("Open the documents on this phone") &&
                                                vault.takeBiometricRebindOffer() && isSceneActive
                                            ) {
                                                showingRebind = true
                                            }
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text("Unlock documents") }
                            }
                        }
                    }
                }
                DocumentVault.State.KEY_LOST -> {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            "These documents can no longer be opened on this phone.",
                            modifier = Modifier.padding(14.dp)
                        )
                    }
                }
                DocumentVault.State.UNLOCKED -> {
                    if (documents.isEmpty()) {
                        Text("No documents on this phone yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        documents.forEach { doc ->
                            val isMissing = doc.id in missing
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !isMissing) {
                                        vault.touch()
                                        viewingId = doc.id
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(doc.title, fontWeight = FontWeight.Medium)
                                        Text(
                                            if (isMissing) "File missing" else doc.kind.title,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    TextButton(onClick = { editingDoc = doc }) { Text("Edit") }
                                    TextButton(onClick = {
                                        try {
                                            vault.delete(doc.id)
                                        } catch (_: Exception) {
                                            message = "Couldn't delete the document."
                                        }
                                    }) { Text("Delete", color = RidePalette.Danger) }
                                }
                            }
                        }
                    }

                    Button(
                        onClick = {
                            vault.touch()
                            filePicker.launch(arrayOf("application/pdf", "image/*"))
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Choose a PDF or image") }
                    OutlinedButton(
                        onClick = { vault.lock() },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Lock documents") }
                    Text(
                        "The original stays where it was. Copies stay only on this phone, are not backed up and won't be on a new or reset phone. Turning off the phone's screen lock makes them unreadable for good.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (vault.reminders != null) {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text("Expiry reminders", modifier = Modifier.weight(1f), fontWeight = FontWeight.Medium)
                                    Switch(checked = remindersEnabled, onCheckedChange = { vault.setExpiryReminders(it) })
                                }
                                Text(
                                    "Reminders can appear while the vault is locked. They show the kind of document, not its title.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                reminderProblem?.let {
                                    Text(it, style = MaterialTheme.typography.bodySmall, color = RidePalette.Warning)
                                }
                            }
                        }
                    }
                }
            }

            if (vault.canDeleteAll) {
                TextButton(onClick = { confirmingDeleteAll = true }) {
                    Text("Delete all documents", color = RidePalette.Danger)
                }
            }
        }
    }

    pendingImport?.let { imported ->
        VaultMetadataDialog(
            imported = imported,
            document = null,
            onSave = { kind, title, expiryMs ->
                try {
                    vault.add(imported.data, kind, title, expiryMs, imported.contentType, System.currentTimeMillis())
                    null
                } catch (e: VaultException) {
                    when (e.error) {
                        VaultError.TOO_LARGE -> "A document can be at most 15 MB."
                        VaultError.TOO_MANY -> "The vault holds at most 20 documents."
                        else -> "Couldn't save the document. Unlock the vault and try again."
                    }
                }
            },
            onDismiss = { pendingImport = null }
        )
    }

    editingDoc?.let { doc ->
        VaultMetadataDialog(
            imported = null,
            document = doc,
            onSave = { kind, title, expiryMs ->
                try {
                    vault.update(doc.id, kind, title, expiryMs)
                    null
                } catch (_: Exception) {
                    "Couldn't save the document. Unlock the vault and try again."
                }
            },
            onDismiss = { editingDoc = null }
        )
    }

    if (showingRebind) {
        AlertDialog(
            onDismissRequest = { showingRebind = false },
            title = { Text("Biometric settings may have changed") },
            text = { Text("You can try to bind the documents to the current biometric settings. You may need the screen lock after a change.") },
            confirmButton = {
                Button(onClick = {
                    showingRebind = false
                    scope.launch {
                        val ok = vault.rebind("Rebind your documents to the current biometric settings")
                        rebindSucceeded = ok
                        message = if (ok) null else "Unlock the documents again to continue."
                    }
                }) { Text("Try to rebind") }
            },
            dismissButton = { TextButton(onClick = { showingRebind = false }) { Text("Not now") } }
        )
    }

    if (confirmingDeleteAll) {
        AlertDialog(
            onDismissRequest = { confirmingDeleteAll = false },
            title = { Text("Delete all documents?") },
            text = { Text("This removes the sealed files and their key from this phone.") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmingDeleteAll = false
                        message = null
                        rebindSucceeded = false
                        scope.launch {
                            try {
                                vault.deleteAll()
                            } catch (_: Exception) {
                                message = "Couldn't remove all documents and their key. Try again."
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RidePalette.Danger, contentColor = Color.White)
                ) { Text("Delete all") }
            },
            dismissButton = { TextButton(onClick = { confirmingDeleteAll = false }) { Text("Cancel") } }
        )
    }
}
