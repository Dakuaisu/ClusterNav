package com.clusternav.android.ui.ride

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.clusternav.core.group.GroupMessage
import kotlinx.coroutines.delay

fun GroupMessage.HazardKind.displayTitle(): String = when (this) {
    GroupMessage.HazardKind.POTHOLE -> "Pothole"
    GroupMessage.HazardKind.GRAVEL -> "Gravel"
    GroupMessage.HazardKind.WATER -> "Water"
    GroupMessage.HazardKind.POLICE -> "Police"
    GroupMessage.HazardKind.ROADBLOCK -> "Roadblock"
}

@Composable
fun HazardPickerStrip(
    onSelect: (GroupMessage.HazardKind) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    LaunchedEffect(Unit) {
        delay(6_000L)
        onDismiss()
    }
    Surface(
        shape = RoundedCornerShape(18.dp),
        color = Color(0xEE182030),
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                "Mark hazard — use only while stopped, or ask a pillion to.",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White.copy(alpha = 0.8f)
            )
            GroupMessage.HazardKind.entries.chunked(3).forEach { rowKinds ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    rowKinds.forEach { kind ->
                        FilledTonalButton(
                            onClick = {
                                onSelect(kind)
                                onDismiss()
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = Color(0xFFFF9500),
                                contentColor = Color.Black
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text(
                                kind.displayTitle(),
                                maxLines = 1,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }
}
