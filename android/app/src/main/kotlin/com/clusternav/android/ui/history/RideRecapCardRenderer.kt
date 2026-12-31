package com.clusternav.android.ui.history

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import androidx.core.graphics.createBitmap
import com.clusternav.android.ui.ride.formatDistance
import com.clusternav.android.ui.ride.formatDurationSeconds
import com.clusternav.core.history.RideSummary
import com.clusternav.core.history.RideTrack
import com.clusternav.core.routing.GPXExport
import java.io.File
import java.io.FileOutputStream
import java.text.DateFormat
import java.util.Date
import java.util.UUID
import kotlin.math.roundToInt

data class RideCardSpec(
    val titleText: String,
    val distanceText: String,
    val durationText: String,
    val footerText: String,
    val fileName: String = "Ride.png"
)

object RideRecapCardRenderer {
    /**
     * Builds the share picture text without place or destination names (matching Swift RideCard).
     */
    fun buildSpec(ride: RideSummary): RideCardSpec = RideCardSpec(
        titleText = DateFormat.getDateInstance(DateFormat.FULL).format(Date(ride.startedAtMs)),
        distanceText = formatDistance(ride.estimatedMetres.roundToInt()),
        durationText = formatDurationSeconds(ride.activeSeconds.roundToInt()),
        footerText = "ClusterNav · Start and finish trimmed for privacy",
        fileName = "Ride.png"
    )

    fun renderPng(context: Context, ride: RideSummary, track: RideTrack?): File {
        val width = 1080
        val height = 1080
        val bmp = createBitmap(width, height)
        return try {
            val canvas = Canvas(bmp)

            val bgPaint = Paint().apply {
                shader = LinearGradient(
                    0f, 0f, width.toFloat(), height.toFloat(),
                    intArrayOf(Color.rgb(8, 17, 36), Color.rgb(16, 33, 66), Color.rgb(6, 12, 24)),
                    null,
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

            val rawPoints = track?.coordinates.orEmpty()
            val parsedId = runCatching { UUID.fromString(ride.id.raw) }.getOrElse { UUID(0L, 0L) }
            val trimmed = GPXExport.withoutEnds(rawPoints, track?.gapIndices.orEmpty(), emptyList(), parsedId)
            val drawPoints = trimmed?.points ?: emptyList()

            if (drawPoints.size >= 2) {
                val minLat = drawPoints.minOf { it.latitude }
                val maxLat = drawPoints.maxOf { it.latitude }
                val minLon = drawPoints.minOf { it.longitude }
                val maxLon = drawPoints.maxOf { it.longitude }
                val latSpan = (maxLat - minLat).coerceAtLeast(1e-4)
                val lonSpan = (maxLon - minLon).coerceAtLeast(1e-4)
                val padX = 110f
                val topY = 180f
                val boxW = width - 2 * padX
                val boxH = 540f
                val scale = minOf(boxW / lonSpan, boxH / latSpan)
                val offsetX = padX + (boxW - lonSpan * scale).toFloat() / 2f
                val offsetY = topY + (boxH - latSpan * scale).toFloat() / 2f
                val breaks = trimmed?.gaps?.toSet().orEmpty()

                val path = Path()
                drawPoints.forEachIndexed { idx, coord ->
                    val x = offsetX + ((coord.longitude - minLon) * scale).toFloat()
                    val y = offsetY + ((maxLat - coord.latitude) * scale).toFloat()
                    if (idx == 0 || idx in breaks) path.moveTo(x, y) else path.lineTo(x, y)
                }
                val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(140, 34, 211, 238)
                    style = Paint.Style.STROKE
                    strokeWidth = 24f
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                    maskFilter = BlurMaskFilter(18f, BlurMaskFilter.Blur.NORMAL)
                }
                val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.rgb(34, 211, 238)
                    style = Paint.Style.STROKE
                    strokeWidth = 9f
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                }
                canvas.drawPath(path, glowPaint)
                canvas.drawPath(path, corePaint)
            }

            val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 56f
                isFakeBoldText = true
            }
            val metricPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(34, 211, 238)
                textSize = 72f
                isFakeBoldText = true
            }
            val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(174, 188, 214)
                textSize = 30f
            }

            val spec = buildSpec(ride)
            canvas.drawText(spec.titleText.take(32), 80f, 110f, titlePaint)
            canvas.drawText(spec.distanceText, 80f, 860f, metricPaint)
            canvas.drawText("DISTANCE", 80f, 905f, labelPaint)
            canvas.drawText(spec.durationText, 560f, 860f, metricPaint)
            canvas.drawText("RIDING TIME", 560f, 905f, labelPaint)
            canvas.drawText(spec.footerText, 80f, 1005f, labelPaint)

            val dir = File(context.cacheDir, "shares").apply { mkdirs() }
            val outFile = File(dir, spec.fileName)
            com.clusternav.android.persistence.SafeFileIO.writeWithTempReplace(outFile) { tmp ->
                FileOutputStream(tmp).use { out ->
                    bmp.compress(Bitmap.CompressFormat.PNG, 95, out)
                }
            }
            outFile
        } finally {
            bmp.recycle()
        }
    }
}
