package com.clusternav.wear

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import kotlinx.coroutines.delay
import kotlin.math.ceil

@Composable
fun WearRideScreen(model: WearCompanionModel) {
    val snapshot by model.snapshot.collectAsState()
    val reachable by model.reachable.collectAsState()
    val actionMessage by model.actionMessage.collectAsState()
    val navStatus by model.navigation.status.collectAsState()

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000L)
            nowMs = System.currentTimeMillis()
        }
    }

    MaterialTheme {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val crash = snapshot?.currentCrash(nowMs)
                if (crash != null) {
                    Text(
                        text = "Possible crash",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center
                    )
                    val deadlineMs = crash.deadlineMs
                    if (deadlineMs != null && deadlineMs > nowMs) {
                        val secs = ceil((deadlineMs - nowMs) / 1_000.0).toInt().coerceAtLeast(0)
                        Text(
                            text = "$secs s",
                            color = Color(0xFFFFB74D),
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold
                        )
                    } else {
                        Text(
                            text = "Check the phone for emergency options.",
                            color = Color.LightGray,
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                    Button(
                        onClick = { model.okay(crash.id) },
                        enabled = reachable
                    ) {
                        Text("I'm OK")
                    }
                } else if (snapshot?.crash != null) {
                    Text(
                        text = "Phone status is out of date. Check the phone.",
                        color = Color.White,
                        textAlign = TextAlign.Center
                    )
                } else if (snapshot != null && snapshot!!.guidanceIsFresh(nowMs)) {
                    Text(
                        text = snapshot!!.directionAccessibilityLabel(),
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = snapshot!!.distance.orEmpty(),
                        color = Color(0xFF4FC3F7),
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold
                    )
                } else {
                    Text(
                        text = "Waiting for current directions",
                        color = Color.White,
                        textAlign = TextAlign.Center
                    )
                }

                val running = navStatus == WearNavigationSession.Status.ACTIVE ||
                    navStatus == WearNavigationSession.Status.REQUESTING
                Button(
                    onClick = {
                        if (running) model.navigation.stop() else model.navigation.start()
                    }
                ) {
                    Text(if (running) "Stop" else "Start")
                }

                val statusText = when (navStatus) {
                    WearNavigationSession.Status.STOPPED -> "Start navigation on the watch."
                    WearNavigationSession.Status.REQUESTING -> "Waiting for location permission."
                    WearNavigationSession.Status.ACTIVE -> "Watch navigation is active."
                    WearNavigationSession.Status.DENIED -> "Allow location for ClusterNav in Settings."
                }
                Text(
                    text = statusText,
                    color = Color.Gray,
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center
                )
                if (!reachable) {
                    Text(
                        text = "Phone not reachable. Check the phone.",
                        color = Color.LightGray,
                        fontSize = 11.sp,
                        textAlign = TextAlign.Center
                    )
                }
                actionMessage?.let { msg ->
                    Text(
                        text = msg,
                        color = Color(0xFFFFD54F),
                        fontSize = 11.sp,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}
