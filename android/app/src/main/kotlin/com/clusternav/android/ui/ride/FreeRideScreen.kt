package com.clusternav.android.ui.ride

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.location.LocationOwner
import com.clusternav.android.ui.theme.RidePalette
import com.clusternav.core.domain.RideClock
import com.clusternav.core.history.RideAccumulator
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FreeRideScreen(
    location: AndroidLocationSource,
    clock: RideClock,
    recordByDefault: Boolean,
    onFinish: (record: Boolean, startedAtMs: Long, elapsedSeconds: Double, metres: Double) -> Unit,
    onBack: () -> Unit
) {
    val sample by location.latestSample.collectAsState()
    val startedAtMs = remember { clock.wallNowMs }
    var elapsedSec by remember { mutableLongStateOf(0L) }
    var recordThisRide by remember { mutableStateOf(recordByDefault) }
    val accumulator = remember { RideAccumulator() }
    var distanceMetres by remember { mutableStateOf(0.0) }

    DisposableEffect(Unit) {
        location.acquire(LocationOwner.FREE_RIDE)
        onDispose { location.release(LocationOwner.FREE_RIDE) }
    }

    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000L)
            elapsedSec = ((clock.wallNowMs - startedAtMs) / 1_000L).coerceAtLeast(0L)
        }
    }

    LaunchedEffect(sample) {
        val fix = location.latestFix.value?.fix ?: return@LaunchedEffect
        accumulator.add(fix)
        distanceMetres = accumulator.estimatedMetres
    }

    val speedKmh = ((sample?.cleanSpeed ?: 0.0) * 3.6).roundToInt()

    Scaffold(
        containerColor = RidePalette.CockpitBg,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = RidePalette.CockpitBg,
                    titleContentColor = Color.White,
                    navigationIconContentColor = Color.White
                ),
                title = { Text("Just ride") },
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
                .background(RidePalette.CockpitBg)
                .padding(padding)
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("$speedKmh", color = RidePalette.CyanTurn, fontSize = 96.sp, fontWeight = FontWeight.Bold)
                Text("km/h", color = Color.White.copy(alpha = 0.7f), fontSize = 20.sp)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                Metric("Time", formatDurationSeconds(elapsedSec.toInt()))
                Metric("Distance", formatDistance(distanceMetres.roundToInt()))
                Metric("Altitude", sample?.cleanAltitude?.let { "${it.roundToInt()} m" } ?: "—")
            }

            Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Record in ride history", color = Color.White, style = MaterialTheme.typography.titleSmall)
                    Switch(checked = recordThisRide, onCheckedChange = { recordThisRide = it })
                }
                Button(
                    onClick = { onFinish(recordThisRide, startedAtMs, elapsedSec.toDouble(), distanceMetres) },
                    colors = ButtonDefaults.buttonColors(containerColor = RidePalette.Danger, contentColor = Color.White),
                    modifier = Modifier.fillMaxWidth().height(54.dp)
                ) {
                    Text("End free ride", fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun Metric(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text(label, color = Color.White.copy(alpha = 0.65f), fontSize = 12.sp)
    }
}
