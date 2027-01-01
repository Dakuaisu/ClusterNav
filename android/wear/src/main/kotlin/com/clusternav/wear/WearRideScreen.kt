package com.clusternav.wear

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.foundation.rotary.rotaryScrollable
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TimeText
import com.clusternav.core.watch.WatchSnapshot
import com.clusternav.core.watch.WatchTiming
import kotlinx.coroutines.delay
import kotlin.math.ceil

internal fun wearSessionFooterText(running: Boolean): String = if (running) {
    "Watch alerts and screen are active. Not tried on the road."
} else {
    "Start watch session to keep alerts on wrist. Not tried on the road."
}

internal fun nextAmbientExpiryAtMs(snapshot: WatchSnapshot?, nowMs: Long): Long? {
    val s = snapshot ?: return null
    val guidanceExpiry = if (s.confirmedArrival != true && s.guidanceIsFresh(nowMs)) {
        s.guidanceExpiresAtMs
    } else {
        null
    }
    val crashExpiry = if (s.displayCrash(nowMs) != null) {
        val target = try {
            Math.addExact(s.capturedAtMs, WatchTiming.MAX_CRASH_DISPLAY_AGE_MS)
        } catch (_: ArithmeticException) {
            null
        }
        target?.takeIf { it > nowMs }
    } else {
        null
    }
    return listOfNotNull(guidanceExpiry, crashExpiry).minOrNull()
}

@Composable
fun WearRideScreen(
    model: WearCompanionModel,
    isAmbient: Boolean = false,
    burnInProtection: Boolean = false,
    ambientTick: Int = 0
) {
    val snapshot by model.snapshot.collectAsStateWithLifecycle()
    val reachable by model.reachable.collectAsStateWithLifecycle()
    val actionMessage by model.actionMessage.collectAsStateWithLifecycle()
    val navStatus by model.navigation.status.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var ambientExpiryTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(isAmbient, snapshot) {
        nowMs = System.currentTimeMillis()
    }
    val displayNowMs = if (isAmbient) {
        remember(ambientTick, ambientExpiryTick, isAmbient, snapshot) { System.currentTimeMillis() }
    } else {
        nowMs
    }
    LaunchedEffect(isAmbient, snapshot, ambientTick, ambientExpiryTick) {
        if (!isAmbient) return@LaunchedEffect
        val currentMs = System.currentTimeMillis()
        val expiryAt = nextAmbientExpiryAtMs(snapshot, currentMs) ?: return@LaunchedEffect
        val waitMs = (expiryAt - currentMs).coerceAtLeast(0L) + 10L
        delay(waitMs)
        ambientExpiryTick += 1
    }
    val hasActiveTickContent = snapshot?.crash != null || snapshot?.guidanceExpiresAtMs != null
    LaunchedEffect(lifecycleOwner, isAmbient, hasActiveTickContent) {
        if (isAmbient || !hasActiveTickContent) return@LaunchedEffect
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                nowMs = System.currentTimeMillis()
                delay(1_000L)
            }
        }
    }

    MaterialTheme {
        if (isAmbient) {
            val shiftX = if (burnInProtection) ((ambientTick % 5) - 2) * 2 else 0
            val shiftY = if (burnInProtection) (((ambientTick / 5) % 5) - 2) * 2 else 0
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black),
                contentAlignment = Alignment.Center
            ) {
                val crash = snapshot?.displayCrash(displayNowMs)
                Column(
                    modifier = Modifier.offset(x = shiftX.dp, y = shiftY.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (crash != null) {
                        Text("Possible crash", color = Color.White, fontWeight = FontWeight.Bold)
                    } else if (snapshot != null && snapshot!!.guidanceIsFresh(displayNowMs)) {
                        Text(
                            text = snapshot!!.distance.orEmpty(),
                            color = Color.White,
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = snapshot!!.directionAccessibilityLabel(),
                            color = Color.LightGray,
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center
                        )
                    } else {
                        Text("ClusterNav", color = Color.LightGray, fontSize = 14.sp)
                    }
                }
            }
            return@MaterialTheme
        }

        val scrollState = rememberScrollState()
        val rotaryFocus = remember { FocusRequester() }
        LaunchedEffect(isAmbient) {
            if (!isAmbient) {
                try {
                    rotaryFocus.requestFocus()
                } catch (_: Exception) {
                }
            }
        }
        AppScaffold(timeText = { TimeText() }) {
            ScreenScaffold(scrollState = scrollState) { contentPadding ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .rotaryScrollable(
                            behavior = RotaryScrollableDefaults.behavior(scrollState),
                            focusRequester = rotaryFocus
                        )
                        .verticalScroll(scrollState)
                        .padding(contentPadding)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val crash = snapshot?.displayCrash(nowMs)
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
                        val active = snapshot!!
                        ManeuverGlyph(
                            symbol = active.symbol,
                            description = active.directionAccessibilityLabel(),
                            modifier = Modifier.size(36.dp)
                        )
                        Text(
                            text = active.directionAccessibilityLabel(),
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = active.distance.orEmpty(),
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

                    val running = navStatus == WearNavigationSession.Status.ACTIVE
                    Button(
                        onClick = {
                            if (running) model.navigation.stop() else model.navigation.start()
                        }
                    ) {
                        Text(if (running) "Stop" else "Start")
                    }

                    Text(
                        text = wearSessionFooterText(running),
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
}

@Composable
private fun ManeuverGlyph(
    symbol: String?,
    description: String,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.semantics { contentDescription = description }) {
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = w * 0.12f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val tint = if (symbol == "flag.checkered") Color(0xFF81C784) else Color(0xFF4FC3F7)
        val path = Path()
        when (symbol) {
            "arrow.turn.up.left", "arrow.up.left" -> {
                path.moveTo(w * 0.65f, h * 0.85f)
                path.lineTo(w * 0.65f, h * 0.38f)
                path.lineTo(w * 0.28f, h * 0.38f)
                drawPath(path, tint, style = stroke)
                val head = Path().apply {
                    moveTo(w * 0.42f, h * 0.20f)
                    lineTo(w * 0.24f, h * 0.38f)
                    lineTo(w * 0.42f, h * 0.56f)
                }
                drawPath(head, tint, style = stroke)
            }
            "arrow.turn.up.right", "arrow.up.right" -> {
                path.moveTo(w * 0.35f, h * 0.85f)
                path.lineTo(w * 0.35f, h * 0.38f)
                path.lineTo(w * 0.72f, h * 0.38f)
                drawPath(path, tint, style = stroke)
                val head = Path().apply {
                    moveTo(w * 0.58f, h * 0.20f)
                    lineTo(w * 0.76f, h * 0.38f)
                    lineTo(w * 0.58f, h * 0.56f)
                }
                drawPath(head, tint, style = stroke)
            }
            "arrow.uturn.left", "arrow.uturn.right" -> {
                val left = symbol == "arrow.uturn.left"
                val xStart = if (left) w * 0.70f else w * 0.30f
                val xEnd = if (left) w * 0.30f else w * 0.70f
                path.moveTo(xStart, h * 0.82f)
                path.lineTo(xStart, h * 0.32f)
                path.cubicTo(xStart, h * 0.12f, xEnd, h * 0.12f, xEnd, h * 0.32f)
                path.lineTo(xEnd, h * 0.72f)
                drawPath(path, tint, style = stroke)
                drawLine(tint, Offset(xEnd - w * 0.12f, h * 0.58f), Offset(xEnd, h * 0.72f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(tint, Offset(xEnd + w * 0.12f, h * 0.58f), Offset(xEnd, h * 0.72f), strokeWidth = stroke.width, cap = StrokeCap.Round)
            }
            "arrow.triangle.turn.up.right.circle" -> {
                drawCircle(
                    color = tint,
                    radius = w * 0.22f,
                    center = Offset(w * 0.5f, h * 0.52f),
                    style = stroke
                )
                drawLine(tint, Offset(w * 0.5f, h * 0.88f), Offset(w * 0.5f, h * 0.74f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(tint, Offset(w * 0.66f, h * 0.36f), Offset(w * 0.84f, h * 0.18f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                val head = Path().apply {
                    moveTo(w * 0.66f, h * 0.18f)
                    lineTo(w * 0.84f, h * 0.18f)
                    lineTo(w * 0.84f, h * 0.36f)
                }
                drawPath(head, tint, style = stroke)
            }
            "arrow.triangle.merge" -> {
                drawLine(tint, Offset(w * 0.5f, h * 0.85f), Offset(w * 0.5f, h * 0.20f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                path.moveTo(w * 0.22f, h * 0.82f)
                path.quadraticTo(w * 0.25f, h * 0.50f, w * 0.5f, h * 0.38f)
                drawPath(path, tint, style = stroke)
                val head = Path().apply {
                    moveTo(w * 0.34f, h * 0.34f)
                    lineTo(w * 0.5f, h * 0.18f)
                    lineTo(w * 0.66f, h * 0.34f)
                }
                drawPath(head, tint, style = stroke)
            }
            "ferry" -> {
                val hull = Path().apply {
                    moveTo(w * 0.14f, h * 0.58f)
                    lineTo(w * 0.86f, h * 0.58f)
                    lineTo(w * 0.74f, h * 0.76f)
                    lineTo(w * 0.26f, h * 0.76f)
                    close()
                }
                drawPath(hull, tint)
                drawRect(
                    color = tint,
                    topLeft = Offset(w * 0.30f, h * 0.34f),
                    size = Size(w * 0.40f, h * 0.20f),
                    style = stroke
                )
                drawLine(tint, Offset(w * 0.16f, h * 0.86f), Offset(w * 0.84f, h * 0.86f), strokeWidth = stroke.width * 0.7f, cap = StrokeCap.Round)
            }
            "flag.checkered" -> {
                drawLine(tint, Offset(w * 0.30f, h * 0.85f), Offset(w * 0.30f, h * 0.18f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                path.moveTo(w * 0.30f, h * 0.20f)
                path.lineTo(w * 0.78f, h * 0.34f)
                path.lineTo(w * 0.30f, h * 0.52f)
                path.close()
                drawPath(path, tint)
            }
            "arrow.up" -> {
                drawLine(tint, Offset(w * 0.5f, h * 0.85f), Offset(w * 0.5f, h * 0.20f), strokeWidth = stroke.width, cap = StrokeCap.Round)
                path.moveTo(w * 0.28f, h * 0.40f)
                path.lineTo(w * 0.50f, h * 0.18f)
                path.lineTo(w * 0.72f, h * 0.40f)
                drawPath(path, tint, style = stroke)
            }
            else -> Unit
        }
    }
}
