package com.clusternav.android.ui.vault

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.clusternav.android.vault.VaultDocument
import com.clusternav.android.vault.VaultPendingImport
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun VaultMetadataDialog(
    imported: VaultPendingImport?,
    document: VaultDocument?,
    onSave: (kind: VaultDocument.Kind, title: String, expiryMs: Long?, onResult: (String?) -> Unit) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val zone = remember { ZoneId.systemDefault() }
    var kind by remember { mutableStateOf(document?.kind ?: VaultDocument.Kind.REGISTRATION) }
    var title by remember { mutableStateOf(document?.title.orEmpty()) }
    var hasExpiry by remember { mutableStateOf(document?.expiryMs != null) }
    var expiryText by remember {
        mutableStateOf(
            document?.expiryMs?.let {
                Instant.ofEpochMilli(it).atZone(zone).toLocalDate().format(DateTimeFormatter.ISO_LOCAL_DATE)
            }.orEmpty()
        )
    }
    var saving by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(if (document == null) "Add document" else "Edit document") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (imported != null) {
                    Text(
                        "${if (imported.contentType == VaultDocument.ContentType.PDF) "PDF" else "Image"} · ${Formatter.formatShortFileSize(context, imported.data.size.toLong())}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    VaultDocument.Kind.entries.forEach { k ->
                        FilterChip(selected = kind == k, onClick = { kind = k }, label = { Text(k.title) })
                    }
                }
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Title (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Has an expiry date")
                    Switch(checked = hasExpiry, onCheckedChange = { hasExpiry = it })
                }
                if (hasExpiry) {
                    OutlinedTextField(
                        value = expiryText,
                        onValueChange = { expiryText = it },
                        label = { Text("Expiry (YYYY-MM-DD)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (imported != null) {
                    Text(
                        "The original stays where it was. This copy stays only on this phone and is not in a backup. Turning off the screen lock makes it unreadable for good.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            Button(
                enabled = !saving,
                onClick = {
                    val parsedExpiry = if (hasExpiry) {
                        val ms = runCatching {
                            val date = LocalDate.parse(expiryText.trim(), DateTimeFormatter.ISO_LOCAL_DATE)
                            if (date.year !in 1900..2200) return@runCatching null
                            date.atStartOfDay(zone).toInstant().toEpochMilli()
                        }.getOrNull()
                        if (ms == null) {
                            problem = "Use YYYY-MM-DD for the expiry date."
                            return@Button
                        }
                        ms
                    } else {
                        null
                    }
                    saving = true
                    problem = null
                    onSave(kind, title, parsedExpiry) { err ->
                        saving = false
                        if (err != null) problem = err
                    }
                }
            ) { Text("Save") }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = onDismiss) { Text("Cancel") } }
    )
}
