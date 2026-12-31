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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.clusternav.android.BuildConfig
import com.clusternav.android.input.HandlebarCoordinator
import com.clusternav.core.input.HandlebarButton
import com.clusternav.core.input.HandlebarPress
import com.clusternav.core.input.RiderAction

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HandlebarButtonsScreen(
    coordinator: HandlebarCoordinator,
    includeDashboardButtons: Boolean,
    showGroupActions: Boolean = BuildConfig.RELAY_HOST.isNotBlank(),
    onBack: () -> Unit
) {
    val bindings by coordinator.bindings.collectAsStateWithLifecycle()
    val lastPressed by coordinator.lastPressed.collectAsStateWithLifecycle()
    val usesDashboard by coordinator.usesDashboardButtons.collectAsStateWithLifecycle()

    DisposableEffect(coordinator) {
        coordinator.learningMode = true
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
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Press a button on the remote or the dashboard to see what it sends, then choose what it does. Off a ride, a press is only shown here.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            lastPressed?.let { (btn, press) ->
                                "Last button: ${btn.displayName} · ${if (press == HandlebarPress.LONG) "long press" else "short press"}"
                            } ?: "Last button: None yet",
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (lastPressed != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.Medium
                        )
                        lastPressed?.let { (btn, press) ->
                            ActionPickerRow(
                                label = "It does",
                                current = bindings.action(btn, press),
                                showGroupActions = showGroupActions,
                                onSelect = { action -> coordinator.setBinding(action, btn, press) }
                            )
                        }
                    }
                }
            }

            if (includeDashboardButtons) {
                item {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "Use the dashboard's buttons",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f)
                                )
                                Switch(
                                    checked = usesDashboard,
                                    onCheckedChange = { coordinator.setUsesDashboardButtons(it) }
                                )
                            }
                            Text(
                                "Experimental: off by default. Buttons do something only during a ride.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            items(triggers, key = { it.stored }) { trigger ->
                BindingCard(
                    button = trigger.button,
                    press = trigger.press,
                    current = bindings.action(trigger.button, trigger.press),
                    showGroupActions = showGroupActions,
                    onSelect = { action -> coordinator.setBinding(action, trigger.button, trigger.press) }
                )
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun BindingCard(
    button: HandlebarButton,
    press: HandlebarPress,
    current: RiderAction?,
    showGroupActions: Boolean,
    onSelect: (RiderAction?) -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            ActionPickerRow(
                label = button.displayName + if (press == HandlebarPress.LONG) " (long press)" else " (short press)",
                current = current,
                showGroupActions = showGroupActions,
                onSelect = onSelect
            )
        }
    }
}

@Composable
private fun ActionPickerRow(
    label: String,
    current: RiderAction?,
    showGroupActions: Boolean,
    onSelect: (RiderAction?) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val actions = remember(showGroupActions) {
        if (showGroupActions) RiderAction.entries else RiderAction.entries.filter { it.note == null }
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        Column {
            OutlinedButton(onClick = { expanded = true }) {
                Text(current?.title ?: "Nothing")
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                DropdownMenuItem(
                    text = { Text("Nothing") },
                    onClick = {
                        expanded = false
                        onSelect(null)
                    }
                )
                actions.forEach { action ->
                    DropdownMenuItem(
                        text = { Text(action.title) },
                        onClick = {
                            expanded = false
                            onSelect(action)
                        }
                    )
                }
            }
        }
    }
}
