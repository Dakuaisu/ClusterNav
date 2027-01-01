package com.clusternav.android.car

import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.view.Surface
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.clusternav.android.ClusterNavApplication
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.destinations.MapLinkParser
import com.clusternav.core.destinations.MapLinkResult
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.RideDestination
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.net.URLDecoder
import kotlin.math.cos

class ClusterNavCarSession : Session(), SurfaceCallback {
    private var surface: Surface? = null
    private var width: Int = 0
    private var height: Int = 0
    private var visibleArea: Rect? = null
    private var lastContent: CarMapContent = CarMapContent()
    private var pendingInitialIntent: Intent? = null
    private val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var navigateLookupJob: Job? = null

    private lateinit var hostSurface: CarTemplateSurface
    private lateinit var coordinator: CarNavigationCoordinator
    private lateinit var rootScreen: CarNavigationScreen
    private var navigationManagerRef: NavigationManager? = null
    private var appManagerRef: AppManager? = null

    override fun onCreateScreen(intent: Intent): Screen {
        val app = carContext.applicationContext as ClusterNavApplication
        val navigationManager = carContext.getCarService(NavigationManager::class.java)
        val appManager = carContext.getCarService(AppManager::class.java)
        navigationManagerRef = navigationManager
        appManagerRef = appManager
        appManager.setSurfaceCallback(this)

        hostSurface = CarTemplateSurface(
            carContext = carContext,
            appManager = appManager,
            navigationManager = navigationManager,
            onMapChanged = { content ->
                if (lastContent == content) return@CarTemplateSurface
                lastContent = content
                drawMap()
            }
        )
        rootScreen = CarNavigationScreen(carContext, hostSurface)
        hostSurface.attachRoot(rootScreen)
        coordinator = CarNavigationCoordinator(
            ports = AppContainerCarPorts(app.container),
            surface = hostSurface
        )
        runCatching {
            navigationManager.setNavigationManagerCallback(object : NavigationManagerCallback {
                override fun onStopNavigation() {
                    coordinator.cancelRoute()
                }
            })
        }

        pendingInitialIntent = intent
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                coordinator.connect()
                pendingInitialIntent?.let { initial ->
                    pendingInitialIntent = null
                    handleNavigateIntent(initial)
                }
            }

            override fun onDestroy(owner: LifecycleOwner) {
                // Disconnect cleans up Car templates/observers only; never ends the phone ride.
                navigateLookupJob?.cancel()
                navigateLookupJob = null
                sessionScope.cancel()
                coordinator.disconnect()
                runCatching { navigationManagerRef?.clearNavigationManagerCallback() }
                runCatching { appManagerRef?.setSurfaceCallback(null) }
                navigationManagerRef = null
                appManagerRef = null
                surface = null
            }
        })
        return rootScreen
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        pendingInitialIntent = null
        handleNavigateIntent(intent)
    }

    private fun handleNavigateIntent(intent: Intent?) {
        if (intent?.action != CarContext.ACTION_NAVIGATE) return
        val raw = intent.dataString ?: return
        navigateLookupJob?.cancel()
        navigateLookupJob = null
        val app = carContext.applicationContext as ClusterNavApplication
        val parsed = MapLinkParser.parse(raw) as? MapLinkResult.Place
        if (parsed != null) {
            app.container.ownNavigation.planTo(
                RideDestination(
                    coordinate = parsed.coordinate,
                    label = parsed.name?.trim()?.ifEmpty { null } ?: "Destination",
                    provenance = DestinationProvenance.SHARED
                )
            )
            return
        }
        val query = extractGeoQuery(raw) ?: return
        navigateLookupJob = sessionScope.launch {
            val result = app.container.placeLookup.search(query)
            if (result.isFailure) {
                try {
                    CarToast.makeText(carContext, "Couldn't look up destination right now.", CarToast.LENGTH_LONG).show()
                } catch (_: Exception) {
                }
                return@launch
            }
            val match = result.getOrNull()?.firstOrNull()
            if (match == null) {
                try {
                    CarToast.makeText(carContext, "No match found for \"$query\".", CarToast.LENGTH_LONG).show()
                } catch (_: Exception) {
                }
                return@launch
            }
            app.container.ownNavigation.planTo(
                RideDestination(
                    coordinate = match.coordinate,
                    label = match.title.trim().ifEmpty { query },
                    provenance = DestinationProvenance.SHARED
                )
            )
        }
    }

    private fun extractGeoQuery(raw: String): String? {
        if (!raw.startsWith("geo:", ignoreCase = true)) return null
        val queryPart = raw.substringAfter('?', missingDelimiterValue = "").takeIf { it.isNotEmpty() } ?: return null
        val param = queryPart.split('&')
            .firstOrNull { it.startsWith("q=", ignoreCase = true) }
            ?.substring(2)
            ?.takeIf { it.isNotBlank() }
            ?: return null
        return runCatching {
            URLDecoder.decode(param, Charsets.UTF_8.name()).trim().takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        surface = surfaceContainer.surface
        width = surfaceContainer.width
        height = surfaceContainer.height
        drawMap()
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        this.visibleArea = Rect(visibleArea)
        drawMap()
    }

    override fun onStableAreaChanged(stableArea: Rect) {
        drawMap()
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) {
        surface = null
    }

    private fun drawMap() {
        val target = surface ?: return
        if (!target.isValid || width <= 0 || height <= 0) return
        val canvas: Canvas = try {
            target.lockCanvas(null)
        } catch (_: Exception) {
            return
        } ?: return
        try {
            renderScene(canvas, width, height, visibleArea, lastContent)
        } finally {
            try {
                target.unlockCanvasAndPost(canvas)
            } catch (_: Exception) {
            }
        }
    }

    private fun renderScene(
        canvas: Canvas,
        w: Int,
        h: Int,
        area: Rect?,
        content: CarMapContent
    ) {
        canvas.drawColor(Color.rgb(18, 22, 28))
        val pts = mutableListOf<Coordinate>()
        pts.addAll(content.line)
        content.fix?.coordinate?.let { pts.add(it) }
        content.meeting?.let { pts.add(it) }
        content.markers.forEach { marker -> marker.position?.at?.let { pts.add(it) } }
        if (pts.isEmpty()) return

        val padLeft = (area?.left ?: 0) + 48f
        val padTop = (area?.top ?: 0) + 48f
        val padRight = (if (area != null) w - area.right else 0) + 48f
        val padBottom = (if (area != null) h - area.bottom else 0) + 48f
        val drawW = (w - padLeft - padRight).coerceAtLeast(100f)
        val drawH = (h - padTop - padBottom).coerceAtLeast(100f)

        val refLat = pts.map { it.latitude }.average()
        val lonScale = cos(Math.toRadians(refLat)).coerceAtLeast(0.1)
        val minX = pts.minOf { it.longitude * lonScale }
        val maxX = pts.maxOf { it.longitude * lonScale }
        val minY = pts.minOf { it.latitude }
        val maxY = pts.maxOf { it.latitude }
        val spanX = (maxX - minX).coerceAtLeast(0.002)
        val spanY = (maxY - minY).coerceAtLeast(0.002)
        val scale = minOf(drawW / spanX, drawH / spanY) * 0.85
        val cx = padLeft + drawW / 2f
        val cy = padTop + drawH / 2f
        val midX = (minX + maxX) / 2.0
        val midY = (minY + maxY) / 2.0

        fun projectX(c: Coordinate): Float = (cx + (c.longitude * lonScale - midX) * scale).toFloat()
        fun projectY(c: Coordinate): Float = (cy - (c.latitude - midY) * scale).toFloat()

        if (content.line.size >= 2) {
            val path = Path()
            path.moveTo(projectX(content.line.first()), projectY(content.line.first()))
            for (i in 1 until content.line.size) {
                path.lineTo(projectX(content.line[i]), projectY(content.line[i]))
            }
            val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (content.isPreview) Color.rgb(66, 165, 245) else Color.rgb(25, 195, 125)
                style = Paint.Style.STROKE
                strokeWidth = 10f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            canvas.drawPath(path, linePaint)
        }

        val groupPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 167, 38) }
        for (rider in content.markers) {
            val at = rider.position?.at ?: continue
            canvas.drawCircle(projectX(at), projectY(at), 11f, groupPaint)
        }

        content.meeting?.let { meeting ->
            val meetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(171, 71, 188) }
            canvas.drawCircle(projectX(meeting), projectY(meeting), 13f, meetPaint)
        }

        content.fix?.coordinate?.let { pos ->
            val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            val riderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(33, 150, 243) }
            canvas.drawCircle(projectX(pos), projectY(pos), 16f, ringPaint)
            canvas.drawCircle(projectX(pos), projectY(pos), 12f, riderPaint)
        }
    }
}
