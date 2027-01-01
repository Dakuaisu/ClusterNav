package com.clusternav.android.ui.garage

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.ui.unit.dp
import com.clusternav.core.garage.FuelEntry
import com.clusternav.core.garage.GarageBike
import com.clusternav.core.garage.ServiceItem
import java.text.NumberFormat
import java.util.Locale

internal object GarageFormat {
    fun number(value: Double): String =
        NumberFormat.getNumberInstance(Locale.getDefault()).apply {
            maximumFractionDigits = 2
            minimumFractionDigits = 0
        }.format(value)

    fun editable(value: Double): String =
        NumberFormat.getNumberInstance(Locale.getDefault()).apply {
            isGroupingUsed = false
            maximumFractionDigits = 3
            minimumFractionDigits = 0
        }.format(value)

    fun currency(value: Double): String = runCatching {
        NumberFormat.getCurrencyInstance(Locale.getDefault()).format(value)
    }.getOrElse { number(value) }

    fun parse(text: String): Double? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val locale = Locale.getDefault()
        val syms = java.text.DecimalFormatSymbols.getInstance(locale)
        val dec = syms.decimalSeparator
        val grp = syms.groupingSeparator
        val normalized = if (grp.isWhitespace()) {
            trimmed.replace('\u00A0', grp).replace('\u202F', grp).replace(' ', grp)
        } else {
            trimmed
        }
        val decEsc = Regex.escape(dec.toString())
        val grpEsc = Regex.escape(grp.toString())
        val groupedRegex = Regex("^[-+]?\\d{1,3}(?:$grpEsc\\d{2,3})*$grpEsc\\d{3}(?:$decEsc\\d+)?$")
        val ungroupedRegex = Regex("^[-+]?\\d+(?:$decEsc\\d+)?$")
        if (groupedRegex.matches(normalized) || ungroupedRegex.matches(normalized)) {
            val localeFmt = NumberFormat.getNumberInstance(locale).apply { isGroupingUsed = true }
            val pos = java.text.ParsePosition(0)
            val parsed = localeFmt.parse(normalized, pos)?.toDouble()
            if (parsed != null && pos.index == normalized.length && parsed.isFinite()) {
                return parsed
            }
        }
        val rootRegex = Regex("^[-+]?\\d+(?:\\.\\d+)?$")
        if (rootRegex.matches(trimmed)) {
            return trimmed.toDoubleOrNull()?.takeIf { it.isFinite() }
        }
        return null
    }
}

@Composable
internal fun AddBikeDialog(
    initialName: String,
    linkedBikeId: String?,
    onSave: (GarageBike) -> String?,
    onDismiss: () -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    var odometer by remember { mutableStateOf("0") }
    var problem by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add a bike") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Bike name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = odometer,
                    onValueChange = { odometer = it },
                    label = { Text("Odometer (km)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            Button(onClick = {
                val title = name.trim()
                val reading = GarageFormat.parse(odometer)
                if (title.isEmpty() || reading == null || reading < 0.0) {
                    problem = "Enter a name and a valid odometer reading."
                    return@Button
                }
                val nowMs = System.currentTimeMillis()
                val bike = GarageBike(
                    name = title,
                    linkedBikeId = linkedBikeId,
                    odometerKm = reading,
                    odometerSetAtMs = nowMs,
                    serviceItems = ServiceItem.defaults(reading, nowMs)
                )
                val err = onSave(bike)
                if (err == null) onDismiss() else problem = err
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
internal fun OdometerDialog(
    estimate: Double,
    onSave: (Double) -> String?,
    onDismiss: () -> Unit
) {
    var reading by remember { mutableStateOf(GarageFormat.editable(estimate)) }
    var problem by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Set odometer") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = reading,
                    onValueChange = { reading = it },
                    label = { Text("Odometer (km)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            Button(onClick = {
                val value = GarageFormat.parse(reading)
                if (value == null || value < 0.0) {
                    problem = "Enter a valid odometer reading."
                    return@Button
                }
                val err = onSave(value)
                if (err == null) onDismiss() else problem = err
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

@Composable
internal fun FuelDialog(
    initialOdometer: Double,
    editing: FuelEntry?,
    onSave: (FuelEntry) -> String?,
    onDismiss: () -> Unit
) {
    var reading by remember { mutableStateOf(GarageFormat.editable(editing?.odometerKm ?: initialOdometer)) }
    var litres by remember { mutableStateOf(editing?.let { GarageFormat.editable(it.litres) }.orEmpty()) }
    var cost by remember { mutableStateOf(editing?.let { GarageFormat.editable(it.cost) }.orEmpty()) }
    var full by remember { mutableStateOf(editing?.isFull ?: true) }
    var problem by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (editing == null) "Add fuel" else "Edit fuel") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = reading,
                    onValueChange = { reading = it },
                    label = { Text("Odometer (km)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = litres,
                    onValueChange = { litres = it },
                    label = { Text("Litres") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = cost,
                    onValueChange = { cost = it },
                    label = { Text("Cost") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Full tank")
                    Switch(checked = full, onCheckedChange = { full = it })
                }
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            Button(onClick = {
                val odo = GarageFormat.parse(reading)
                val lit = GarageFormat.parse(litres)
                val amt = GarageFormat.parse(cost)
                if (odo == null || lit == null || amt == null) {
                    problem = "Enter the odometer, litres and cost."
                    return@Button
                }
                val entry = FuelEntry(
                    id = editing?.id ?: java.util.UUID.randomUUID().toString(),
                    dateMs = editing?.dateMs ?: System.currentTimeMillis(),
                    odometerKm = odo,
                    litres = lit,
                    cost = amt,
                    isFull = full
                )
                val err = onSave(entry)
                if (err == null) onDismiss() else problem = err
            }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
