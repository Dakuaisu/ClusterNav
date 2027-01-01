package com.clusternav.android.ui.garage

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.clusternav.android.garage.GarageReminders
import com.clusternav.android.garage.GarageStore
import com.clusternav.android.ui.theme.LocalRideSemanticColors
import com.clusternav.android.ui.theme.RidePalette
import com.clusternav.core.garage.FuelEntry
import com.clusternav.core.garage.ServiceItem
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GarageScreen(
    store: GarageStore,
    reminders: GarageReminders,
    rememberedBikeId: String?,
    rememberedBikeName: String?,
    onOpenVault: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val semantic = LocalRideSemanticColors.current
    val bikes by store.bikes.collectAsStateWithLifecycle()
    val selectedId by store.selectedBikeId.collectAsStateWithLifecycle()
    val isBlocked by store.isBlocked.collectAsStateWithLifecycle()
    val problem by store.problem.collectAsStateWithLifecycle()
    val remindersOn by reminders.enabled.collectAsStateWithLifecycle()
    val reminderProblem by reminders.problem.collectAsStateWithLifecycle()

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        reminders.setEnabled(true, System.currentTimeMillis())
    }

    val nowMs = System.currentTimeMillis()
    val selectedBike = bikes.firstOrNull { it.id == selectedId }

    var addBikeInit by remember { mutableStateOf<Pair<String, String?>?>(null) }
    var showOdometer by remember { mutableStateOf(false) }
    var showFuel by remember { mutableStateOf(false) }
    var editingFuel by remember { mutableStateOf<FuelEntry?>(null) }
    var removingFuel by remember { mutableStateOf<FuelEntry?>(null) }
    var removingService by remember { mutableStateOf<ServiceItem?>(null) }
    var showService by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var renameText by remember { mutableStateOf("") }
    var confirmingDeleteBike by remember { mutableStateOf(false) }
    var confirmingDiscard by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Garage") },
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
            problem?.let { msg ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(msg, color = semantic.warning, style = MaterialTheme.typography.bodyMedium)
                        if (store.isDiscardable) {
                            TextButton(onClick = { confirmingDiscard = true }) {
                                Text("Discard stored garage", color = semantic.danger)
                            }
                        }
                    }
                }
            }

            if (store.dueCount(nowMs) > 0) {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "Service is due or coming up",
                        modifier = Modifier.padding(14.dp),
                        color = semantic.warning,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            if (bikes.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    bikes.forEach { bike ->
                        FilterChip(
                            selected = bike.id == selectedId,
                            onClick = { store.selectBike(bike.id) },
                            label = { Text(bike.name) }
                        )
                    }
                }
            }

            if (selectedBike != null) {
                val estimate = store.estimatedOdometer(selectedBike.id) ?: selectedBike.odometerKm
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(selectedBike.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Estimated odometer")
                            Text("${GarageFormat.number(estimate)} km", fontWeight = FontWeight.SemiBold)
                        }
                        Text(
                            "Distance is estimated from GPS, not read from the bike. Set the odometer to correct it.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        androidx.compose.foundation.layout.FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            OutlinedButton(onClick = { showOdometer = true }) { Text("Set odometer") }
                            OutlinedButton(onClick = { renameText = selectedBike.name; renaming = true }) { Text("Rename") }
                            TextButton(onClick = { confirmingDeleteBike = true }) { Text("Delete", color = RidePalette.Danger) }
                        }
                    }
                }

                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Service", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        selectedBike.serviceItems.forEachIndexed { idx, item ->
                            if (idx > 0) HorizontalDivider()
                            val status = item.status(estimate, nowMs)
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(item.kind.title, fontWeight = FontWeight.Medium)
                                        Text(
                                            when (status) {
                                                ServiceItem.Status.OVERDUE -> "Overdue"
                                                ServiceItem.Status.DUE_SOON -> "Due soon"
                                                ServiceItem.Status.FINE -> "Up to date"
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (status == ServiceItem.Status.FINE) MaterialTheme.colorScheme.onSurfaceVariant else semantic.warning
                                        )
                                    }
                                    TextButton(onClick = {
                                        store.completeService(item.id, selectedBike.id, System.currentTimeMillis())
                                        reminders.refreshDates(System.currentTimeMillis())
                                    }) { Text("Done") }
                                    TextButton(onClick = { removingService = item }) {
                                        Text("Remove", color = semantic.danger)
                                    }
                                }
                                if (item.kind == ServiceItem.Kind.EngineOil) {
                                    val km = (item.everyKm ?: 5_000.0).toInt()
                                    androidx.compose.foundation.layout.FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                        itemVerticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("Every $km km", style = MaterialTheme.typography.bodySmall)
                                        OutlinedButton(
                                            enabled = km > 3_000,
                                            onClick = { store.setOilInterval((km - 500).toDouble(), item.id, selectedBike.id) }
                                        ) { Text("-500") }
                                        OutlinedButton(
                                            enabled = km < 5_000,
                                            onClick = { store.setOilInterval((km + 500).toDouble(), item.id, selectedBike.id) }
                                        ) { Text("+500") }
                                    }
                                }
                            }
                        }
                        OutlinedButton(
                            enabled = selectedBike.serviceItems.size < GarageStore.MAX_SERVICE_ITEMS,
                            onClick = { showService = true },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Add a service") }
                    }
                }

                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Fuel", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        selectedBike.recentFuelAverage?.let { avg ->
                            Text(
                                "${GarageFormat.number(avg.kilometresPerLitre)} km/L · ${GarageFormat.currency(avg.costPerKilometre)}/km",
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        selectedBike.fuelEntries.asReversed().forEach { entry ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(entry.dateMs)))
                                    Text(
                                        "${GarageFormat.number(entry.odometerKm)} km · ${GarageFormat.number(entry.litres)} L · ${GarageFormat.currency(entry.cost)}" +
                                            if (entry.isFull) " · full" else "",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                TextButton(onClick = { editingFuel = entry }) { Text("Edit") }
                                TextButton(onClick = { removingFuel = entry }) { Text("Delete", color = RidePalette.Danger) }
                            }
                        }
                        OutlinedButton(
                            enabled = selectedBike.fuelEntries.size < GarageStore.MAX_FUEL_ENTRIES,
                            onClick = { showFuel = true },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Add fuel") }
                    }
                }
            } else if (!isBlocked) {
                Text("No bikes in your garage yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            Button(
                enabled = !isBlocked && bikes.size < GarageStore.MAX_BIKES,
                onClick = { addBikeInit = "" to null },
                modifier = Modifier.fillMaxWidth()
            ) { Text("Add a bike") }

            if (rememberedBikeId != null && bikes.none { it.linkedBikeId == rememberedBikeId }) {
                val label = rememberedBikeName?.takeIf { it.isNotBlank() } ?: "your bike"
                OutlinedButton(
                    enabled = !isBlocked && bikes.size < GarageStore.MAX_BIKES,
                    onClick = { addBikeInit = label to rememberedBikeId },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Add $label to your garage") }
            }

            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onOpenVault, modifier = Modifier.fillMaxWidth()) {
                        Text("Documents (Vault)")
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Service reminders", fontWeight = FontWeight.Medium)
                            Text(
                                "Optional local reminders are quiet and never spoken during a ride.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = remindersOn,
                            onCheckedChange = { on ->
                                if (on && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                                    PackageManager.PERMISSION_GRANTED
                                ) {
                                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    reminders.setEnabled(on, System.currentTimeMillis())
                                }
                            }
                        )
                    }
                    reminderProblem?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = semantic.warning)
                    }
                }
            }
        }
    }

    addBikeInit?.let { (initName, linkedId) ->
        AddBikeDialog(
            initialName = initName,
            linkedBikeId = linkedId,
            onSave = { bike -> if (store.addBike(bike)) { reminders.refreshDates(System.currentTimeMillis()); null } else store.problem.value ?: "Couldn't add this bike." },
            onDismiss = { addBikeInit = null }
        )
    }

    if (showOdometer && selectedBike != null) {
        OdometerDialog(
            estimate = store.estimatedOdometer(selectedBike.id) ?: selectedBike.odometerKm,
            onSave = { km -> if (store.setOdometer(km, selectedBike.id, System.currentTimeMillis())) { reminders.refreshDates(System.currentTimeMillis()); null } else store.problem.value ?: "Enter a valid odometer reading." },
            onDismiss = { showOdometer = false }
        )
    }

    if (showFuel && selectedBike != null) {
        FuelDialog(
            initialOdometer = store.estimatedOdometer(selectedBike.id) ?: selectedBike.odometerKm,
            editing = null,
            onSave = { entry -> if (store.addFuel(entry, selectedBike.id)) { reminders.refreshDates(System.currentTimeMillis()); null } else store.problem.value ?: "Check the amounts and use an odometer no lower than the previous entry." },
            onDismiss = { showFuel = false }
        )
    }

    editingFuel?.let { entry ->
        if (selectedBike != null) {
            FuelDialog(
                initialOdometer = entry.odometerKm,
                editing = entry,
                onSave = { updated -> if (store.updateFuel(updated, selectedBike.id)) { reminders.refreshDates(System.currentTimeMillis()); null } else store.problem.value ?: "Check the amounts and use an odometer between the entries before and after." },
                onDismiss = { editingFuel = null }
            )
        }
    }

    removingFuel?.let { entry ->
        AlertDialog(
            onDismissRequest = { removingFuel = null },
            title = { Text("Delete this fuel entry?") },
            text = { Text("The odometer stays as it is. Use Set odometer if it is wrong.") },
            confirmButton = {
                Button(
                    onClick = {
                        selectedBike?.let { store.removeFuel(entry.id, it.id) }
                        removingFuel = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RidePalette.Danger, contentColor = Color.White)
                ) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { removingFuel = null }) { Text("Cancel") } }
        )
    }

    removingService?.let { item ->
        AlertDialog(
            onDismissRequest = { removingService = null },
            title = { Text("Remove service item?") },
            text = { Text("Remove ${item.kind.title} from ${selectedBike?.name ?: "this bike"}?") },
            confirmButton = {
                Button(
                    onClick = {
                        selectedBike?.let {
                            store.removeService(item.id, it.id)
                            reminders.refreshDates(System.currentTimeMillis())
                        }
                        removingService = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RidePalette.Danger, contentColor = Color.White)
                ) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { removingService = null }) { Text("Cancel") } }
        )
    }

    if (showService && selectedBike != null) {
        AddServiceDialog(
            estimate = store.estimatedOdometer(selectedBike.id) ?: selectedBike.odometerKm,
            onSave = { item -> if (store.addService(item, selectedBike.id)) { reminders.refreshDates(System.currentTimeMillis()); null } else store.problem.value ?: "Couldn't add this service." },
            onDismiss = { showService = false }
        )
    }

    if (renaming && selectedBike != null) {
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text("Rename bike") },
            text = {
                OutlinedTextField(value = renameText, onValueChange = { renameText = it }, label = { Text("Bike name") }, singleLine = true)
            },
            confirmButton = {
                Button(onClick = { store.renameBike(selectedBike.id, renameText); renaming = false }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } }
        )
    }

    if (confirmingDeleteBike && selectedBike != null) {
        AlertDialog(
            onDismissRequest = { confirmingDeleteBike = false },
            title = { Text("Delete ${selectedBike.name}?") },
            text = { Text("This removes its service and fuel records from this phone. Your documents and the dashboard connection stay.") },
            confirmButton = {
                Button(
                    onClick = { store.removeBike(selectedBike.id); confirmingDeleteBike = false },
                    colors = ButtonDefaults.buttonColors(containerColor = RidePalette.Danger, contentColor = Color.White)
                ) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmingDeleteBike = false }) { Text("Cancel") } }
        )
    }

    if (confirmingDiscard) {
        AlertDialog(
            onDismissRequest = { confirmingDiscard = false },
            title = { Text("Discard stored garage?") },
            text = { Text("This removes the stored bikes, service items and fuel entries from this phone.") },
            confirmButton = {
                Button(
                    onClick = { store.discardStored(); confirmingDiscard = false },
                    colors = ButtonDefaults.buttonColors(containerColor = RidePalette.Danger, contentColor = Color.White)
                ) { Text("Discard") }
            },
            dismissButton = { TextButton(onClick = { confirmingDiscard = false }) { Text("Cancel") } }
        )
    }
}
