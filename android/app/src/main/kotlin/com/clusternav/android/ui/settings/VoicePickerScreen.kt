package com.clusternav.android.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.clusternav.android.persistence.RideSettingsStore
import com.clusternav.android.voice.AndroidVoiceGuide

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoicePickerScreen(
    voice: AndroidVoiceGuide,
    settingsStore: RideSettingsStore,
    onBack: () -> Unit
) {
    val settings by settingsStore.settings.collectAsStateWithLifecycle()
    val voices by voice.availableVoices.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) { voice.refreshVoices() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Voice") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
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
            contentPadding = PaddingValues(top = 8.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            settingsStore.update { it.copy(voiceName = null, voiceLanguageCode = null) }
                            voice.configure(settings.voiceEnabled, settings.voiceStyle, null, null, settings.allowSpeakerFallback)
                        }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Phone default voice", style = MaterialTheme.typography.titleSmall)
                        if (settings.voiceName == null) {
                            Icon(Icons.Rounded.Check, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
            if (voices.isEmpty()) {
                item {
                    Text(
                        "No offline English or Spanish voices were reported by this phone's Text-to-Speech engine.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text("Helmet headsets", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Keep your headset firmware up to date. Look for Audio Multitasking on Sena or Parallel Audio Streaming on Cardo. Helmet wake settings have not been checked on a Cardo or Sena or tried on the road.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            items(voices, key = { it.name }) { info ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            settingsStore.update { it.copy(voiceName = info.name, voiceLanguageCode = info.languageTag) }
                            voice.configure(settings.voiceEnabled, settings.voiceStyle, info.name, info.languageTag, settings.allowSpeakerFallback)
                        }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(info.displayLabel, style = MaterialTheme.typography.bodyMedium)
                        }
                        IconButton(onClick = {
                            val sample = if (info.isSpanish) {
                                "En 300 metros, gira a la derecha."
                            } else {
                                "In 300 metres, turn right."
                            }
                            voice.previewVoice(info.name, info.languageTag, sample)
                        }) {
                            Icon(Icons.Rounded.VolumeUp, contentDescription = "Preview voice ${info.displayLabel}")
                        }
                        if (settings.voiceName == info.name) {
                            Icon(Icons.Rounded.Check, contentDescription = "Selected", tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
    }
}
