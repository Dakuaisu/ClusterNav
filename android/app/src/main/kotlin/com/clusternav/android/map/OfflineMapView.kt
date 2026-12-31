package com.clusternav.android.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.atan2
import kotlin.math.roundToInt
import androidx.core.graphics.createBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.clusternav.core.destinations.Coordinate
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import java.io.File
import kotlin.math.cos
import kotlin.math.ln

private object MapLibreInit {
    @Volatile
    private var initialised = false
    @Volatile
    private var failed = false

    fun ensure(context: Context): Boolean {
        if (initialised) return true
        if (failed) return false
        synchronized(this) {
            if (initialised) return true
            if (failed) return false
            return try {
                MapLibre.getInstance(context.applicationContext)
                initialised = true
                true
            } catch (_: Throwable) {
                failed = true
                false
            }
        }
    }
}

private object MapIcons {
    fun riderArrow(): Bitmap {
        val size = 72
        val bmp = createBitmap(size, size)
        val canvas = Canvas(bmp)
        val cx = size / 2f
        val path = Path().apply {
            moveTo(cx, 8f)
            lineTo(size - 14f, size - 12f)
            lineTo(cx, size - 24f)
            lineTo(14f, size - 12f)
            close()
        }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 6f
            strokeJoin = Paint.Join.ROUND
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = AndroidColor.rgb(0, 145, 255)
            style = Paint.Style.FILL
        }
        canvas.drawPath(path, stroke)
        canvas.drawPath(path, fill)
        return bmp
    }

    fun riderDot(): Bitmap {
        val size = 48
        val bmp = createBitmap(size, size)
        val canvas = Canvas(bmp)
        val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AndroidColor.WHITE }
        val blue = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AndroidColor.rgb(0, 145, 255) }
        canvas.drawCircle(size / 2f, size / 2f, 18f, white)
        canvas.drawCircle(size / 2f, size / 2f, 13f, blue)
        return bmp
    }

    fun pin(colour: Int): Bitmap {
        val size = 56
        val bmp = createBitmap(size, size)
        val canvas = Canvas(bmp)
        val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AndroidColor.WHITE }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colour }
        canvas.drawCircle(size / 2f, size / 2f - 4f, 18f, white)
        canvas.drawCircle(size / 2f, size / 2f - 4f, 13f, fill)
        val tail = Path().apply {
            moveTo(size / 2f - 9f, size / 2f + 6f)
            lineTo(size / 2f + 9f, size / 2f + 6f)
            lineTo(size / 2f, size - 4f)
            close()
        }
        canvas.drawPath(tail, fill)
        return bmp
    }
}

private const val SRC_ALT_ROUTES = "ride-alt-routes"
private const val SRC_ROUTE = "ride-route"
private const val SRC_PINS = "ride-pins"
private const val SRC_RIDER = "ride-rider"
private const val SRC_FRIENDS = "ride-friends"
private const val SRC_HAZARDS = "ride-hazards"
private const val LYR_ALT_CASING = "ride-alt-casing"
private const val LYR_ALT_LINE = "ride-alt-line"
private const val LYR_CASING = "ride-route-casing"
private const val LYR_LINE = "ride-route-line"
private const val LYR_PINS = "ride-pins"
private const val LYR_RIDER = "ride-rider"
private const val LYR_FRIENDS = "ride-friends"
private const val LYR_HAZARDS = "ride-hazards"

internal object OffscreenEdgeIndicator {
    data class Placement(val xPx: Float, val yPx: Float, val arrowDegrees: Float)

    fun layout(
        screenX: Float,
        screenY: Float,
        widthPx: Float,
        heightPx: Float,
        paddingPx: Float
    ): Placement? {
        if (widthPx <= 0f || heightPx <= 0f) return null
        if (screenX in 0f..widthPx && screenY in 0f..heightPx) return null
        val cx = widthPx / 2f
        val cy = heightPx / 2f
        val dx = screenX - cx
        val dy = screenY - cy
        if (dx == 0f && dy == 0f) return null
        val maxHalfW = (cx - paddingPx).coerceAtLeast(1f)
        val maxHalfH = (cy - paddingPx).coerceAtLeast(1f)
        val scaleX = if (dx != 0f) maxHalfW / kotlin.math.abs(dx) else Float.POSITIVE_INFINITY
        val scaleY = if (dy != 0f) maxHalfH / kotlin.math.abs(dy) else Float.POSITIVE_INFINITY
        val t = minOf(scaleX, scaleY)
        val edgeX = (cx + dx * t).coerceIn(paddingPx, (widthPx - paddingPx).coerceAtLeast(paddingPx))
        val edgeY = (cy + dy * t).coerceIn(paddingPx, (heightPx - paddingPx).coerceAtLeast(paddingPx))
        val degrees = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
        return Placement(edgeX, edgeY, degrees)
    }
}

private class OfflineMapHolder(
    val mapView: MapView,
    var onLongPress: (Coordinate) -> Unit,
    var onUserMoved: () -> Unit,
    var onMapFailure: () -> Unit,
    var onSelectAlternative: (Int) -> Unit,
    var onCameraChanged: () -> Unit = {}
) {
    var map: MapLibreMap? = null
    var loadedStyleKey: String? = null
    var pendingStyleJob: Job? = null
    var styleReady = false
    var currentScene = OfflineMapScene()
    var hasFramedRider = false
    var needsRouteFrame = false
    var isDisposed = false
    private val layoutListener = android.view.View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        if (!isDisposed && styleReady && needsRouteFrame && mapView.width > 0 && mapView.height > 0) {
            renderScene(currentScene, forceCamera = false)
        }
    }

    fun attach(onReady: () -> Unit) {
        mapView.getMapAsync { m ->
            if (isDisposed) return@getMapAsync
            map = m
            m.uiSettings.isLogoEnabled = false
            m.uiSettings.isAttributionEnabled = false
            m.uiSettings.isCompassEnabled = false
            m.addOnMapClickListener { latLng ->
                if (!isDisposed && styleReady) {
                    val screenPoint = m.projection.toScreenLocation(latLng)
                    val hitBox = RectF(
                        screenPoint.x - 36f,
                        screenPoint.y - 36f,
                        screenPoint.x + 36f,
                        screenPoint.y + 36f
                    )
                    val hits = m.queryRenderedFeatures(hitBox, LYR_ALT_LINE)
                    val idx = hits.firstOrNull()?.getNumberProperty("candidateIndex")?.toInt()
                    if (idx != null) {
                        onSelectAlternative(idx)
                        return@addOnMapClickListener true
                    }
                }
                false
            }
            m.addOnMapLongClickListener { latLng ->
                if (!isDisposed) {
                    Coordinate.of(latLng.latitude, latLng.longitude)?.let(onLongPress)
                }
                true
            }
            m.addOnCameraMoveStartedListener { reason ->
                if (!isDisposed && reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                    onUserMoved()
                }
            }
            m.addOnCameraMoveListener {
                if (!isDisposed) onCameraChanged()
            }
            m.addOnCameraIdleListener {
                if (!isDisposed) onCameraChanged()
            }
            mapView.addOnDidFailLoadingMapListener {
                if (!isDisposed) onMapFailure()
            }
            mapView.addOnLayoutChangeListener(layoutListener)
            onReady()
        }
    }

    fun detachLayoutListener() {
        pendingStyleJob?.cancel()
        pendingStyleJob = null
        mapView.removeOnLayoutChangeListener(layoutListener)
    }

    fun applyStyleIfNeeded(context: Context, scope: CoroutineScope, packFiles: List<File>, dark: Boolean) {
        if (isDisposed) return
        val m = map ?: return
        val key = packFiles.joinToString(";") { it.absolutePath } + "|$dark"
        if (loadedStyleKey == key) return
        loadedStyleKey = key
        styleReady = false
        pendingStyleJob?.cancel()
        val appContext = context.applicationContext
        val filesCopy = packFiles.toList()
        pendingStyleJob = scope.launch {
            val json = withContext(Dispatchers.IO) {
                val template = OfflineMapStyle.template(appContext, dark) ?: return@withContext null
                OfflineMapStyle.json(template, filesCopy)
            }
            if (isDisposed || loadedStyleKey != key) return@launch
            if (json == null) {
                loadedStyleKey = null
                onMapFailure()
                return@launch
            }
            m.setStyle(Style.Builder().fromJson(json)) { style ->
                if (isDisposed || loadedStyleKey != key) return@setStyle
                installLayers(style)
                styleReady = true
                renderScene(currentScene, forceCamera = true)
            }
        }
    }

    private fun installLayers(style: Style) {
        val altSrc = GeoJsonSource(SRC_ALT_ROUTES)
        val routeSrc = GeoJsonSource(SRC_ROUTE)
        val pinsSrc = GeoJsonSource(SRC_PINS)
        val riderSrc = GeoJsonSource(SRC_RIDER)
        val friendsSrc = GeoJsonSource(SRC_FRIENDS)
        val hazardsSrc = GeoJsonSource(SRC_HAZARDS)
        style.addSource(altSrc)
        style.addSource(routeSrc)
        style.addSource(pinsSrc)
        style.addSource(riderSrc)
        style.addSource(friendsSrc)
        style.addSource(hazardsSrc)

        val firstSymbolId = style.layers.firstOrNull { it is SymbolLayer }?.id
        val altCasing = LineLayer(LYR_ALT_CASING, SRC_ALT_ROUTES).withProperties(
            PropertyFactory.lineColor("#FFFFFF"),
            PropertyFactory.lineWidth(8f),
            PropertyFactory.lineOpacity(0.55f),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
        )
        val altLine = LineLayer(LYR_ALT_LINE, SRC_ALT_ROUTES).withProperties(
            PropertyFactory.lineColor("#64748B"),
            PropertyFactory.lineWidth(6f),
            PropertyFactory.lineOpacity(0.8f),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
        )
        val casing = LineLayer(LYR_CASING, SRC_ROUTE).withProperties(
            PropertyFactory.lineColor("#FFFFFF"),
            PropertyFactory.lineWidth(10f),
            PropertyFactory.lineOpacity(0.9f),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
        )
        val line = LineLayer(LYR_LINE, SRC_ROUTE).withProperties(
            PropertyFactory.lineColor("#0A84FF"),
            PropertyFactory.lineWidth(7f),
            PropertyFactory.lineOpacity(1f),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
        )
        if (firstSymbolId != null) {
            style.addLayerBelow(altCasing, firstSymbolId)
            style.addLayerBelow(altLine, firstSymbolId)
            style.addLayerBelow(casing, firstSymbolId)
            style.addLayerBelow(line, firstSymbolId)
        } else {
            style.addLayer(altCasing)
            style.addLayer(altLine)
            style.addLayer(casing)
            style.addLayer(line)
        }

        style.addImage("rider-arrow", MapIcons.riderArrow())
        style.addImage("rider-dot", MapIcons.riderDot())
        style.addImage("pin-default", MapIcons.pin(AndroidColor.rgb(94, 92, 230)))
        style.addImage("pin-stop", MapIcons.pin(AndroidColor.rgb(255, 159, 10)))
        style.addImage("pin-friend", MapIcons.pin(AndroidColor.rgb(48, 209, 88)))
        style.addImage("pin-meet", MapIcons.pin(AndroidColor.rgb(255, 214, 10)))
        style.addImage("pin-hazard", MapIcons.pin(AndroidColor.rgb(255, 149, 0)))

        style.addLayer(
            SymbolLayer(LYR_PINS, SRC_PINS).withProperties(
                PropertyFactory.iconImage(Expression.get("icon")),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.textField(Expression.get("title")),
                PropertyFactory.textFont(arrayOf("Noto Sans Medium")),
                PropertyFactory.textSize(13f),
                PropertyFactory.textColor("#5E5CE6"),
                PropertyFactory.textHaloColor("#FFFFFF"),
                PropertyFactory.textHaloWidth(1.5f),
                PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP),
                PropertyFactory.textOffset(arrayOf(0f, 1.2f)),
                PropertyFactory.textOptional(true)
            )
        )

        style.addLayer(
            SymbolLayer(LYR_FRIENDS, SRC_FRIENDS).withProperties(
                PropertyFactory.iconImage(Expression.get("icon")),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.textField(Expression.get("title")),
                PropertyFactory.textFont(arrayOf("Noto Sans Medium")),
                PropertyFactory.textSize(12f),
                PropertyFactory.textColor("#30D158"),
                PropertyFactory.textHaloColor("#000000"),
                PropertyFactory.textHaloWidth(1.5f),
                PropertyFactory.textAnchor(Property.TEXT_ANCHOR_BOTTOM),
                PropertyFactory.textOffset(arrayOf(0f, -1.2f)),
                PropertyFactory.textOptional(true)
            )
        )

        style.addLayer(
            SymbolLayer(LYR_HAZARDS, SRC_HAZARDS).withProperties(
                PropertyFactory.iconImage("pin-hazard"),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.textField(Expression.get("title")),
                PropertyFactory.textFont(arrayOf("Noto Sans Medium")),
                PropertyFactory.textSize(11f),
                PropertyFactory.textColor("#FF9500"),
                PropertyFactory.textHaloColor("#000000"),
                PropertyFactory.textHaloWidth(1.5f),
                PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP),
                PropertyFactory.textOffset(arrayOf(0f, 1.1f)),
                PropertyFactory.textOptional(true)
            )
        )

        style.addLayer(
            SymbolLayer(LYR_RIDER, SRC_RIDER).withProperties(
                PropertyFactory.iconImage(Expression.get("icon")),
                PropertyFactory.iconRotate(Expression.get("course")),
                PropertyFactory.iconRotationAlignment(Property.ICON_ROTATION_ALIGNMENT_MAP),
                PropertyFactory.iconAllowOverlap(true),
                PropertyFactory.iconIgnorePlacement(true)
            )
        )
    }

    fun renderScene(scene: OfflineMapScene, forceCamera: Boolean = false) {
        if (isDisposed) return
        val old = currentScene
        currentScene = scene
        val m = map ?: return
        val style = m.style ?: return
        if (!styleReady) return

        val lineChanged = scene.line !== old.line && scene.line != old.line
        if (forceCamera || (scene.alternativeLines !== old.alternativeLines && scene.alternativeLines != old.alternativeLines)) {
            val altSrc = style.getSourceAs<GeoJsonSource>(SRC_ALT_ROUTES)
            val features = scene.alternativeLines.mapNotNull { alt ->
                if (alt.points.size < 2) return@mapNotNull null
                val coords = alt.points.map { Point.fromLngLat(it.longitude, it.latitude) }
                Feature.fromGeometry(LineString.fromLngLats(coords)).apply {
                    addNumberProperty("candidateIndex", alt.index)
                }
            }
            altSrc?.setGeoJson(FeatureCollection.fromFeatures(features))
        }
        if (forceCamera || lineChanged) {
            val src = style.getSourceAs<GeoJsonSource>(SRC_ROUTE)
            if (scene.line.size >= 2) {
                val coords = scene.line.map { Point.fromLngLat(it.longitude, it.latitude) }
                src?.setGeoJson(LineString.fromLngLats(coords))
            } else {
                src?.setGeoJson(FeatureCollection.fromFeatures(emptyArray()))
            }
        }
        if (forceCamera || scene.pins != old.pins) {
            val features = scene.pins.map { pin ->
                Feature.fromGeometry(Point.fromLngLat(pin.coordinate.longitude, pin.coordinate.latitude)).apply {
                    addStringProperty("icon", if (pin.symbol == "stop") "pin-stop" else if (pin.symbol == "meet") "pin-meet" else "pin-default")
                    addStringProperty("title", pin.title)
                }
            }
            style.getSourceAs<GeoJsonSource>(SRC_PINS)?.setGeoJson(FeatureCollection.fromFeatures(features))
        }
        if (forceCamera || scene.friendMarkers != old.friendMarkers) {
            val features = scene.friendMarkers.map { pin ->
                Feature.fromGeometry(Point.fromLngLat(pin.coordinate.longitude, pin.coordinate.latitude)).apply {
                    addStringProperty("icon", if (pin.symbol == "meet") "pin-meet" else "pin-friend")
                    addStringProperty("title", pin.title)
                }
            }
            style.getSourceAs<GeoJsonSource>(SRC_FRIENDS)?.setGeoJson(FeatureCollection.fromFeatures(features))
        }
        if (forceCamera || scene.hazardMarkers != old.hazardMarkers) {
            val features = scene.hazardMarkers.map { pin ->
                Feature.fromGeometry(Point.fromLngLat(pin.coordinate.longitude, pin.coordinate.latitude)).apply {
                    addStringProperty("title", pin.title)
                }
            }
            style.getSourceAs<GeoJsonSource>(SRC_HAZARDS)?.setGeoJson(FeatureCollection.fromFeatures(features))
        }
        if (forceCamera || scene.rider != old.rider) {
            val rider = scene.rider
            val src = style.getSourceAs<GeoJsonSource>(SRC_RIDER)
            if (rider == null) {
                src?.setGeoJson(FeatureCollection.fromFeatures(emptyArray()))
            } else {
                val f = Feature.fromGeometry(Point.fromLngLat(rider.coordinate.longitude, rider.coordinate.latitude)).apply {
                    addStringProperty("icon", if (rider.course != null) "rider-arrow" else "rider-dot")
                    addNumberProperty("course", rider.course ?: 0.0)
                }
                src?.setGeoJson(f)
            }
        }

        if (forceCamera || scene.insets != old.insets) {
            m.setPadding(scene.insets.leftPx, scene.insets.topPx, scene.insets.rightPx, scene.insets.bottomPx)
        }
        when (scene.framing) {
            MapFraming.FREE -> needsRouteFrame = false
            MapFraming.ROUTE -> {
                val wantsFrame = forceCamera || needsRouteFrame || lineChanged ||
                    (scene.alternativeLines !== old.alternativeLines && scene.alternativeLines != old.alternativeLines) ||
                    scene.framing != old.framing ||
                    scene.insets != old.insets
                if (scene.line.size >= 2 && wantsFrame) {
                    val viewW = mapView.width
                    val viewH = mapView.height
                    if (viewW <= 0 || viewH <= 0) {
                        needsRouteFrame = true
                        return
                    }
                    needsRouteFrame = false
                    val availW = viewW - scene.insets.leftPx - scene.insets.rightPx
                    val availH = viewH - scene.insets.topPx - scene.insets.bottomPx
                    val builder = LatLngBounds.Builder()
                    scene.line.forEach { builder.include(LatLng(it.latitude, it.longitude)) }
                    scene.alternativeLines.forEach { alt -> alt.points.forEach { builder.include(LatLng(it.latitude, it.longitude)) } }
                    val update = runCatching {
                        val bounds = builder.build()
                        val pad = minOf(64, (availW / 4).coerceAtLeast(0), (availH / 4).coerceAtLeast(0))
                        val degenerate = bounds.latitudeSpan < 1e-6 && bounds.longitudeSpan < 1e-6
                        if (availW <= 32 || availH <= 32 || degenerate) {
                            CameraUpdateFactory.newLatLngZoom(bounds.center, 14.0)
                        } else {
                            CameraUpdateFactory.newLatLngBounds(bounds, pad)
                        }
                    }.getOrNull() ?: return
                    runCatching {
                        if (scene.animates && !forceCamera) m.animateCamera(update, 600) else m.moveCamera(update)
                    }
                }
            }
            MapFraming.RIDER -> {
                needsRouteFrame = false
                val target = scene.pose?.centre ?: scene.rider?.coordinate ?: scene.focusPlace
                if (target != null && (forceCamera || scene.rider != old.rider || scene.pose != old.pose || scene.framing != old.framing || !hasFramedRider)) {
                    val zoom = scene.pose?.let { distanceToZoom(it.distanceMetres, target.latitude) } ?: 15.0
                    val position = CameraPosition.Builder()
                        .target(LatLng(target.latitude, target.longitude))
                        .zoom(zoom)
                        .tilt(scene.pose?.pitch ?: 0.0)
                        .bearing(scene.pose?.heading ?: scene.rider?.course ?: 0.0)
                        .build()
                    val update = CameraUpdateFactory.newCameraPosition(position)
                    hasFramedRider = true
                    if (scene.animates && !forceCamera) m.animateCamera(update, 900) else m.moveCamera(update)
                }
            }
        }
    }

    private fun distanceToZoom(distanceMetres: Double, latitude: Double): Double {
        val clamped = distanceMetres.coerceIn(100.0, 50_000.0)
        val metersPerPixel = clamped / 900.0
        val latFactor = 156_543.03392 * cos(Math.toRadians(latitude)).coerceAtLeast(0.1)
        return (ln(latFactor / metersPerPixel) / ln(2.0)).coerceIn(3.0, 18.5)
    }
}

@Composable
fun OfflineMapView(
    packFile: File,
    scene: OfflineMapScene,
    modifier: Modifier = Modifier,
    packFiles: List<File> = listOf(packFile),
    creditStartPadding: Dp = 10.dp,
    creditBottomPadding: Dp = 10.dp,
    onLongPress: (Coordinate) -> Unit = {},
    onUserMovedMap: () -> Unit = {},
    onFailure: () -> Unit = {},
    onCreditsClick: () -> Unit = {},
    onSelectAlternative: (Int) -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mapScope = rememberCoroutineScope()
    var mapReady by remember(context, lifecycleOwner) { mutableStateOf(false) }
    val cameraRevision = remember(context, lifecycleOwner) { mutableIntStateOf(0) }

    val holder = remember(context, lifecycleOwner) {
        if (!MapLibreInit.ensure(context)) {
            null
        } else {
            runCatching {
                val mv = MapView(context)
                mv.onCreate(null)
                OfflineMapHolder(
                    mapView = mv,
                    onLongPress = onLongPress,
                    onUserMoved = onUserMovedMap,
                    onMapFailure = onFailure,
                    onSelectAlternative = onSelectAlternative
                )
            }.getOrNull()
        }
    }
    if (holder == null) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(Color(0xFF1E293B))
                .semantics { contentDescription = "Offline map unavailable" },
            contentAlignment = Alignment.Center
        ) {
            Text("Map preview unavailable on this runtime", color = Color.White, fontSize = 12.sp)
        }
        return
    }
    holder.onLongPress = onLongPress
    holder.onUserMoved = onUserMovedMap
    holder.onMapFailure = onFailure
    holder.onSelectAlternative = onSelectAlternative
    holder.onCameraChanged = {
        if (holder.currentScene.friendMarkers.any { it.symbol == "friend" }) {
            cameraRevision.intValue += 1
        }
    }

    DisposableEffect(lifecycleOwner, holder) {
        holder.isDisposed = false
        holder.attach {
            mapReady = true
            holder.applyStyleIfNeeded(context, mapScope, packFiles, scene.dark)
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> holder.mapView.onStart()
                Lifecycle.Event.ON_RESUME -> holder.mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> holder.mapView.onPause()
                Lifecycle.Event.ON_STOP -> holder.mapView.onStop()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            holder.isDisposed = true
            holder.detachLayoutListener()
            lifecycleOwner.lifecycle.removeObserver(observer)
            holder.mapView.onPause()
            holder.mapView.onStop()
            holder.mapView.onDestroy()
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        AndroidView(
            factory = { holder.mapView },
            modifier = Modifier
                .fillMaxSize()
                .semantics { contentDescription = "Offline map" },
            update = {
                if (mapReady) {
                    holder.applyStyleIfNeeded(context, mapScope, packFiles, scene.dark)
                    holder.renderScene(scene)
                }
            }
        )
        if (scene.friendMarkers.any { it.symbol == "friend" }) {
            OffscreenFriendIndicators(
                holder = holder,
                friendMarkers = scene.friendMarkers,
                mapReady = mapReady,
                cameraRevisionProvider = { cameraRevision.intValue }
            )
        }
        Text(
            text = "Offline map · © OpenStreetMap",
            color = Color.White,
            fontSize = 11.sp,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = creditStartPadding, bottom = creditBottomPadding)
                .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(10.dp))
                .clickable(onClick = onCreditsClick)
                .padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun OffscreenFriendIndicators(
    holder: OfflineMapHolder,
    friendMarkers: List<MapPin>,
    mapReady: Boolean,
    cameraRevisionProvider: () -> Int
) {
    val cameraRevision = cameraRevisionProvider()
    val offscreenFriends = remember(friendMarkers, mapReady, cameraRevision) {
        val m = holder.map ?: return@remember emptyList()
        val width = holder.mapView.width.takeIf { it > 0 } ?: return@remember emptyList()
        val height = holder.mapView.height.takeIf { it > 0 } ?: return@remember emptyList()
        friendMarkers.filter { it.symbol == "friend" }.mapNotNull { pin ->
            val pt = runCatching { m.projection.toScreenLocation(LatLng(pin.coordinate.latitude, pin.coordinate.longitude)) }.getOrNull()
                ?: return@mapNotNull null
            val placement = OffscreenEdgeIndicator.layout(
                screenX = pt.x,
                screenY = pt.y,
                widthPx = width.toFloat(),
                heightPx = height.toFloat(),
                paddingPx = 44f
            ) ?: return@mapNotNull null
            pin to placement
        }
    }
    offscreenFriends.take(5).forEach { (pin, placement) ->
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .offset {
                    IntOffset(
                        (placement.xPx - 36f).roundToInt().coerceAtLeast(0),
                        (placement.yPx - 14f).roundToInt().coerceAtLeast(0)
                    )
                }
                .background(Color(0xCC0F172A), RoundedCornerShape(10.dp))
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                contentDescription = null,
                tint = Color(0xFF30D158),
                modifier = Modifier
                    .size(12.dp)
                    .rotate(placement.arrowDegrees)
            )
            Spacer(Modifier.width(4.dp))
            Text(text = pin.title, color = Color.White, fontSize = 11.sp)
        }
    }
}
