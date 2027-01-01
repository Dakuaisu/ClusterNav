package com.clusternav.android.ui.garage

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.clusternav.core.garage.ServiceItem

@Composable
internal fun AddServiceDialog(
    estimate: Double,
    onSave: (ServiceItem) -> String?,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf("") }
    var kmText by remember { mutableStateOf("") }
    var daysText by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add a service") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Service name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = kmText,
                    onValueChange = { kmText = it },
                    label = { Text("Every km (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = daysText,
                    onValueChange = { daysText = it },
                    label = { Text("Every days (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            Button(onClick = {
                val title = name.trim()
                val everyKm = if (kmText.isBlank()) null else GarageFormat.parse(kmText)
                val everyDays = if (daysText.isBlank()) null else daysText.trim().toIntOrNull()
                if (title.isEmpty() || (everyKm == null && everyDays == null) ||
                    (kmText.isNotBlank() && (everyKm == null || everyKm <= 0.0)) ||
                    (daysText.isNotBlank() && (everyDays == null || everyDays <= 0))
                ) {
                    problem = "Enter a name and at least one positive interval."
                    return@Button
                }
                val item = ServiceItem(
                    kind = ServiceItem.Kind.Named(title),
                    everyKm = everyKm,
                    everyDays = everyDays,
                    lastDoneKm = estimate,
                    lastDoneAtMs = System.currentTimeMillis()
                )
                val err = onSave(item)
                if (err == null) onDismiss() else problem = err
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
