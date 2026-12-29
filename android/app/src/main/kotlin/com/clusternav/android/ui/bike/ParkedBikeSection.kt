package com.clusternav.android.ui.bike

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.persistence.ParkedBikeStore
import com.clusternav.android.persistence.RideSettingsStore
import com.clusternav.core.domain.RideClock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ParkedBikeSection(
    parkedStore: ParkedBikeStore,
    locationSource: AndroidLocationSource,
    settingsStore: RideSettingsStore,
    clock: RideClock
) {
    val context = LocalContext.current
    val parked by parkedStore.parked.collectAsState()
    val settings by settingsStore.settings.collectAsState()
    val latestSample by locationSource.latestSample.collectAsState()
    val timeFmt = SimpleDateFormat("d MMM, HH:mm", Locale.UK)

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Parked bike", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            val current = parked
            if (current != null) {
                Text(
                    String.format(Locale.ROOT, "%.5f, %.5f", current.coordinate.latitude, current.coordinate.longitude),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    "Saved ${timeFmt.format(Date(current.savedAtMs))} · ${if (current.automatic) "automatic" else "manual"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val uri = Uri.parse(
                            String.format(
                                Locale.ROOT,
                                "geo:%f,%f?q=%f,%f(Parked%%20bike)",
                                current.coordinate.latitude,
                                current.coordinate.longitude,
                                current.coordinate.latitude,
                                current.coordinate.longitude
                            )
                        )
                        context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                    }) {
                        Text("Walk back")
                    }
                    TextButton(onClick = { parkedStore.clear() }) {
                        Text("Clear")
                    }
                }
            } else {
                Text(
                    "No parked spot saved yet. ClusterNav saves it automatically when the bike disconnects after you stop.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            OutlinedButton(
                onClick = {
                    val coord = latestSample?.coordinate ?: return@OutlinedButton
                    parkedStore.saveManual(coord, clock.wallNowMs)
                },
                enabled = latestSample != null
            ) {
                Text("Save current spot")
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Save in background", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Needs background location permission so disconnect saves while the screen is locked.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = settings.parkedBackgroundSave,
                    onCheckedChange = { enabled -> settingsStore.update { it.copy(parkedBackgroundSave = enabled) } }
                )
            }
        }
    }
}
