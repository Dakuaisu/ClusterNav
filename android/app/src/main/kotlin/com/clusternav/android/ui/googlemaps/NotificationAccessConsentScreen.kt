package com.clusternav.android.ui.googlemaps

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationAccessConsentScreen(
    onAgreeAndOpenSettings: () -> Unit,
    onDecline: () -> Unit
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Notification access") },
                navigationIcon = {
                    IconButton(onClick = onDecline) {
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
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                "How ClusterNav uses Notification Access",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "• Google Maps only: ClusterNav ignores notifications from every other app.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        "• Live turns only: it reads the current turn arrow, distance, road name and arrival time solely to display them on your connected motorcycle dashboard.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        "• Stays on your phone: notification text is never uploaded, sold or shared with any server. You can turn off access at any time in Android Settings.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Text(
                        "• Optional diagnostic capture is off by default and only writes a local file if you explicitly enable it in Google Maps mode or Diagnostics.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            Button(
                onClick = onAgreeAndOpenSettings,
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) {
                Text("Agree and open Settings")
            }
            OutlinedButton(
                onClick = onDecline,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Not now")
            }
        }
    }
}
