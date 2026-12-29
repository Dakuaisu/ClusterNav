package com.clusternav.android.ui.settings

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.clusternav.android.input.HandlebarCoordinator
import com.clusternav.core.input.HandlebarPress
import com.clusternav.core.input.RiderAction

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HandlebarButtonsScreen(
    coordinator: HandlebarCoordinator,
    includeDashboardButtons: Boolean,
    onBack: () -> Unit
) {
    val bindings by coordinator.bindings.collectAsState()
    val lastPressed by coordinator.lastPressed.collectAsState()
    var learning by remember { mutableStateOf(false) }

    DisposableEffect(learning) {
        coordinator.learningMode = learning
        onDispose { coordinator.learningMode = false }
    }

    val triggers = remember(bindings, includeDashboardButtons) {
        bindings.triggers(dashboard = includeDashboardButtons)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Handlebar buttons") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (!bindings.isStandard) {
                        TextButton(onClick = { coordinator.resetBindings() }) { Text("Reset") }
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
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Listen for button presses", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "Press any Bluetooth remote key or dashboard button to see it recognised without triggering actions.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(checked = learning, onCheckedChange = { learning = it })
                        }
                        lastPressed?.let { (btn, press) ->
                            Text(
                                "Last press: ${btn.displayName} (${if (press == HandlebarPress.LONG) "long" else "short"})",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
            items(triggers, key = { it.stored }) { trigger ->
                var expanded by remember { mutableStateOf(false) }
                val current = bindings.action(trigger.button, trigger.press)
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(trigger.button.displayName, fontWeight = FontWeight.SemiBold)
                            Text(
                                if (trigger.press == HandlebarPress.LONG) "Long press" else "Short press",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Column {
                            OutlinedButton(onClick = { expanded = true }) {
                                Text(current?.title ?: "Nothing")
                            }
                            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                DropdownMenuItem(
                                    text = { Text("Nothing") },
                                    onClick = {
                                        expanded = false
                                        coordinator.setBinding(null, trigger.button, trigger.press)
                                    }
                                )
                                RiderAction.entries.forEach { action ->
                                    DropdownMenuItem(
                                        text = { Text(action.title) },
                                        onClick = {
                                            expanded = false
                                            coordinator.setBinding(action, trigger.button, trigger.press)
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}
