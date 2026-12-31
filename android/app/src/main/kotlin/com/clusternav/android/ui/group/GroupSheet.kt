package com.clusternav.android.ui.group

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.graphics.createBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.clusternav.android.group.GroupRideController
import com.clusternav.android.ui.theme.LocalRideSemanticColors
import com.clusternav.android.ui.theme.RidePalette
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.group.GroupMessage
import com.clusternav.core.input.GroupQuickNote
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun GroupSheet(
    controller: GroupRideController,
    onDismiss: () -> Unit,
    onFollowSharedPlan: ((GroupMessage.Plan) -> Unit)? = null,
    currentDestination: Pair<Coordinate, String>? = null,
    currentRoutePlaces: List<Pair<Coordinate, String>> = emptyList(),
    onRideToMeet: ((Coordinate) -> Unit)? = null
) {
    val context = LocalContext.current
    val semantic = LocalRideSemanticColors.current
    val state by controller.ui.collectAsStateWithLifecycle()
    var nameInput by remember { mutableStateOf(state.displayName) }
    var confirmingHelp by remember { mutableStateOf(false) }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = {
            controller.dismissOffer()
            onDismiss()
        },
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Group ride", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            state.inviteProblem?.let { warning ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = warning,
                        color = semantic.warning,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
            val offered = state.offeredInvite
            if (!state.active && offered != null) {
                Text(
                    "Joining shares your name, live position, speed, direction and any messages you send with everyone who has this invitation.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    label = { Text("Your rider name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = { controller.acceptOfferedInvite(nameInput) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Join this group")
                }
                OutlinedButton(
                    onClick = {
                        controller.dismissOffer()
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Don't join")
                }
            } else if (!state.active) {
                OutlinedTextField(
                    value = nameInput,
                    onValueChange = { nameInput = it },
                    label = { Text("Your rider name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (state.rejoinable != null) {
                    Button(
                        onClick = { controller.rejoinGroup() },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Rejoin your last group") }
                    TextButton(onClick = { controller.forgetRejoinable() }) {
                        Text("Forget last group")
                    }
                }
                Button(
                    onClick = { controller.startGroup(name = nameInput) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Start group ride")
                }
            } else {
                Text(
                    "Status: ${state.connection.name.lowercase(Locale.ROOT)} · ${state.riders.size} other rider(s)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                state.separationWarning?.let {
                    Text(it, color = semantic.warning, fontWeight = FontWeight.SemiBold)
                }
                state.latestAlert?.let { alert ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                alert,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (state.hasHelpAlert) semantic.danger else MaterialTheme.colorScheme.primary,
                                fontWeight = if (state.hasHelpAlert) FontWeight.Bold else FontWeight.Normal,
                                modifier = Modifier.weight(1f)
                            )
                            if (state.hasHelpAlert) {
                                TextButton(onClick = { controller.dismissBanner() }) { Text("Dismiss") }
                            }
                        }
                    }
                }

                if (state.riders.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        state.riders.forEach { rider ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                val title = rider.name + (rider.role?.let { " · ${it.name.lowercase(Locale.ROOT).replaceFirstChar { c -> c.titlecase(Locale.ROOT) }}" } ?: "")
                                Text(title, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                                Text(
                                    state.riderDistances[rider.id] ?: "Waiting for GPS",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                state.inviteLink?.let { link ->
                    val qr by produceState<Bitmap?>(initialValue = null, link) {
                        value = withContext(Dispatchers.Default) { generateQr(link, 360) }
                    }
                    qr?.let { bmp ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "Group ride QR code",
                                modifier = Modifier.size(160.dp)
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            val send = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_TEXT, "Join my ClusterNav group ride: $link")
                            }
                            runCatching { context.startActivity(Intent.createChooser(send, "Share group invite")) }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Share invite link")
                    }
                }

                Text("Your role", style = MaterialTheme.typography.titleSmall)
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    listOf(null to "Rider", GroupMessage.Role.LEAD to "Lead", GroupMessage.Role.SWEEP to "Sweep")
                        .forEachIndexed { idx, (role, label) ->
                            SegmentedButton(
                                selected = state.role == role,
                                onClick = { controller.setRole(role) },
                                shape = SegmentedButtonDefaults.itemShape(idx, 3)
                            ) { Text(label) }
                        }
                }

                Text("Warn when apart", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(0.0 to "Off", 1_000.0 to "1 km", 2_000.0 to "2 km", 5_000.0 to "5 km").forEach { (metres, label) ->
                        FilterChip(
                            selected = state.warnMetres == metres,
                            onClick = { controller.setWarnMetres(metres) },
                            label = { Text(label) }
                        )
                    }
                }

                Text("Meeting point", style = MaterialTheme.typography.titleSmall)
                val meetAt = state.meet?.at
                if (meetAt != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        if (onRideToMeet != null) {
                            Button(
                                onClick = {
                                    onRideToMeet(meetAt)
                                    onDismiss()
                                },
                                modifier = Modifier.weight(1f)
                            ) { Text("Ride there") }
                        }
                        OutlinedButton(onClick = { controller.clearMeetingPoint() }, modifier = Modifier.weight(1f)) {
                            Text("Call it off")
                        }
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        if (state.canMeetHere) {
                            OutlinedButton(
                                onClick = { controller.setMeetingPointHere() },
                                modifier = Modifier.weight(1f)
                            ) { Text("Meet where I am") }
                        }
                        if (currentDestination != null) {
                            OutlinedButton(
                                onClick = { controller.setMeetingPoint(currentDestination.first) },
                                modifier = Modifier.weight(1f)
                            ) { Text("Meet at ${currentDestination.second}") }
                        }
                    }
                }

                if (currentRoutePlaces.isNotEmpty()) {
                    OutlinedButton(
                        onClick = { controller.sharePlan(currentRoutePlaces) },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Share current route") }
                }

                Text("Mark a hazard", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Use these only while stopped, or ask a pillion to.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    com.clusternav.core.group.GroupMessage.HazardKind.entries.take(3).forEach { kind ->
                        OutlinedButton(
                            onClick = { controller.markHazard(kind) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(kind.wireValue.replaceFirstChar { it.titlecase(Locale.ROOT) }, maxLines = 1)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    com.clusternav.core.group.GroupMessage.HazardKind.entries.drop(3).forEach { kind ->
                        OutlinedButton(
                            onClick = { controller.markHazard(kind) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(kind.wireValue.replaceFirstChar { it.titlecase(Locale.ROOT) }, maxLines = 1)
                        }
                    }
                }

                Text("Quick messages", style = MaterialTheme.typography.titleSmall)
                if (state.noteIsWaiting) {
                    Text("Waiting for relay confirmation…", style = MaterialTheme.typography.bodySmall, color = semantic.warning)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = { controller.sendQuickNote(GroupQuickNote.FUEL) }, modifier = Modifier.weight(1f)) {
                        Text("Fuel")
                    }
                    OutlinedButton(onClick = { controller.sendQuickNote(GroupQuickNote.WAIT) }, modifier = Modifier.weight(1f)) {
                        Text("Wait")
                    }
                    OutlinedButton(onClick = { controller.sendQuickNote(GroupQuickNote.PULL_OVER) }, modifier = Modifier.weight(1f)) {
                        Text("Stop")
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(onClick = { controller.sendQuickNote(GroupQuickNote.GO_ON) }, modifier = Modifier.weight(1f)) {
                        Text("Go on")
                    }
                    OutlinedButton(onClick = { controller.sendQuickNote(GroupQuickNote.ALL_GOOD) }, modifier = Modifier.weight(1f)) {
                        Text("All good")
                    }
                    Button(
                        onClick = { confirmingHelp = true },
                        colors = ButtonDefaults.buttonColors(containerColor = RidePalette.Danger, contentColor = Color.White),
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Help")
                    }
                }

                state.offeredInvite?.let {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("Another invitation", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Button(
                                onClick = { controller.acceptOfferedInvite(nameInput) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Leave this group and join the other")
                            }
                            OutlinedButton(
                                onClick = { controller.dismissOffer() },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Stay in this one")
                            }
                        }
                    }
                }

                state.sharedPlan?.let { plan ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("Route from ${plan.by}", modifier = Modifier.weight(1f))
                            if (onFollowSharedPlan != null) {
                                TextButton(onClick = {
                                    onFollowSharedPlan(plan)
                                    onDismiss()
                                }) { Text("Follow") }
                            }
                        }
                    }
                }

                OutlinedButton(
                    onClick = { controller.leaveGroup() },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Leave group")
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }

    if (confirmingHelp) {
        AlertDialog(
            onDismissRequest = { confirmingHelp = false },
            title = { Text("Ask the group for help?") },
            text = { Text("Everyone in the group will hear an urgent alert with your name and last position.") },
            confirmButton = {
                Button(
                    onClick = {
                        confirmingHelp = false
                        controller.sendQuickNote(GroupQuickNote.HELP)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = RidePalette.Danger, contentColor = Color.White)
                ) { Text("Send help alert") }
            },
            dismissButton = {
                TextButton(onClick = { confirmingHelp = false }) { Text("Cancel") }
            }
        )
    }
}

private fun generateQr(text: String, size: Int): Bitmap? = try {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
    val pixels = IntArray(size * size)
    for (y in 0 until size) {
        val rowOffset = y * size
        for (x in 0 until size) {
            pixels[rowOffset + x] = if (matrix[x, y]) AndroidColor.BLACK else AndroidColor.WHITE
        }
    }
    createBitmap(size, size).apply {
        setPixels(pixels, 0, size, 0, 0, size, size)
    }
} catch (_: Exception) {
    null
}
