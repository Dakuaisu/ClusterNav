package com.clusternav.android.ui.group

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.clusternav.android.group.GroupRideController
import com.clusternav.android.ui.theme.RidePalette
import com.clusternav.core.group.GroupMessage
import com.clusternav.core.input.GroupQuickNote
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupSheet(
    controller: GroupRideController,
    onDismiss: () -> Unit,
    onFollowSharedPlan: ((GroupMessage.Plan) -> Unit)? = null
) {
    val context = LocalContext.current
    val state by controller.ui.collectAsState()
    var nameInput by remember { mutableStateOf(state.displayName) }

    ModalBottomSheet(onDismissRequest = {
        controller.dismissOffer()
        onDismiss()
    }) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Group ride", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            state.inviteProblem?.let { warning ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = warning,
                        color = RidePalette.Warning,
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
                Button(
                    onClick = { controller.startGroup(name = nameInput) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Start group ride")
                }
            } else {
                Text(
                    "Status: ${state.connection.name.lowercase()} · ${state.riders.size} other rider(s)",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                state.separationWarning?.let {
                    Text(it, color = RidePalette.Warning, fontWeight = FontWeight.SemiBold)
                }
                state.latestAlert?.let {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                }

                state.inviteLink?.let { link ->
                    val qr = remember(link) { generateQr(link, 360) }
                    if (qr != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Image(
                                bitmap = qr.asImageBitmap(),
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
                            context.startActivity(Intent.createChooser(send, "Share group invite"))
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

                Text("Quick messages", style = MaterialTheme.typography.titleSmall)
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
                        onClick = { controller.sendQuickNote(GroupQuickNote.HELP) },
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
                            TextButton(onClick = {
                                onFollowSharedPlan?.invoke(plan)
                                onDismiss()
                            }) { Text("Follow") }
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
}

private fun generateQr(text: String, size: Int): Bitmap? = try {
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size)
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    for (x in 0 until size) {
        for (y in 0 until size) {
            bmp.setPixel(x, y, if (matrix[x, y]) AndroidColor.BLACK else AndroidColor.WHITE)
        }
    }
    bmp
} catch (_: Exception) {
    null
}
