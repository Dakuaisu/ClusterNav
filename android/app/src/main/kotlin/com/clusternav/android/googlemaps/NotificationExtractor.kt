package com.clusternav.android.googlemaps

import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.os.Build
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toDrawable
import android.service.notification.StatusBarNotification
import com.clusternav.core.googlemaps.RawNavigationNotification
import com.clusternav.core.googlemaps.TurnIconGlyph
import java.io.ByteArrayOutputStream
import kotlin.math.max

data class ExtractedNotification(
    val raw: RawNavigationNotification,
    val iconPngBytes: ByteArray? = null
)

object NotificationExtractor {
    private const val ICON_EXPORT_SIZE = 64

    fun extract(context: Context, sbn: StatusBarNotification): ExtractedNotification {
        val notification = sbn.notification ?: return ExtractedNotification(
            RawNavigationNotification(
                packageName = sbn.packageName,
                postedAtWallMs = sbn.postTime,
                isOngoing = sbn.isOngoing,
                notificationKey = sbn.key
            )
        )
        return extractFromNotification(
            context = context,
            packageName = sbn.packageName,
            notificationKey = sbn.key,
            postedAtWallMs = sbn.postTime,
            notification = notification,
            sbnOngoing = sbn.isOngoing
        )
    }

    fun extractFromNotification(
        context: Context,
        packageName: String,
        notificationKey: String?,
        postedAtWallMs: Long,
        notification: Notification,
        sbnOngoing: Boolean = false
    ): ExtractedNotification {
        val extras = notification.extras
        val isPromoted = if (Build.VERSION.SDK_INT >= 36) {
            (notification.flags and Notification.FLAG_PROMOTED_ONGOING) != 0
        } else {
            false
        }
        val isOngoing = sbnOngoing ||
            (notification.flags and Notification.FLAG_ONGOING_EVENT) != 0 ||
            isPromoted

        val shortCriticalText = if (Build.VERSION.SDK_INT >= 36) {
            runCatching { notification.shortCriticalText }.getOrNull()?.takeIf { it.isNotBlank() }
        } else {
            null
        }

        var progress: Int? = extras?.let {
            if (it.containsKey(Notification.EXTRA_PROGRESS)) it.getInt(Notification.EXTRA_PROGRESS) else null
        }
        var progressMax: Int? = extras?.let {
            if (it.containsKey(Notification.EXTRA_PROGRESS_MAX)) it.getInt(Notification.EXTRA_PROGRESS_MAX) else null
        }
        var progressTrackerIcon: Icon? = null
        if (Build.VERSION.SDK_INT >= 36) {
            val style = runCatching {
                Notification.Builder.recoverBuilder(context, notification).style
            }.getOrNull()
            if (style is Notification.ProgressStyle) {
                progress = style.progress
                progressMax = style.progressMax
                progressTrackerIcon = style.progressTrackerIcon
            }
        }

        val largeIconDrawable = loadLargeIconDrawable(context, packageName, notification, progressTrackerIcon)
        val bitmap = largeIconDrawable?.let { renderToSquareBitmap(it, ICON_EXPORT_SIZE) }
        val glyph = bitmap?.let { bmp ->
            val pixels = IntArray(bmp.width * bmp.height)
            bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            TurnIconGlyph.fromArgb(bmp.width, bmp.height, pixels)
        }
        val pngBytes = bitmap?.let { bmp ->
            runCatching {
                ByteArrayOutputStream().use { out ->
                    if (bmp.compress(Bitmap.CompressFormat.PNG, 100, out)) out.toByteArray() else null
                }
            }.getOrNull()
        }

        val textLines = extras?.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.mapNotNull { it?.toString()?.takeIf(String::isNotBlank) }
            .orEmpty()

        val raw = RawNavigationNotification(
            packageName = packageName,
            postedAtWallMs = postedAtWallMs,
            isOngoing = isOngoing,
            title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            subText = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString(),
            bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
            infoText = extras?.getCharSequence(Notification.EXTRA_INFO_TEXT)?.toString(),
            contentDescription = notification.tickerText?.toString(),
            notificationKey = notificationKey,
            category = notification.category,
            channelId = notification.channelId,
            titleBig = extras?.getCharSequence(Notification.EXTRA_TITLE_BIG)?.toString(),
            summaryText = extras?.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)?.toString(),
            textLines = textLines,
            shortCriticalText = shortCriticalText,
            isPromotedOngoing = isPromoted,
            template = extras?.getString(Notification.EXTRA_TEMPLATE),
            progress = progress,
            progressMax = progressMax,
            iconGlyph = glyph
        )
        return ExtractedNotification(raw = raw, iconPngBytes = pngBytes)
    }

    private fun loadLargeIconDrawable(
        context: Context,
        packageName: String,
        notification: Notification,
        trackerFallback: Icon?
    ): Drawable? {
        val extras = notification.extras
        val candidates = buildList<Any> {
            notification.getLargeIcon()?.let { add(it) }
            if (extras != null) {
                getExtraParcelable(extras, Notification.EXTRA_LARGE_ICON_BIG)?.let { add(it) }
                getExtraParcelable(extras, Notification.EXTRA_LARGE_ICON)?.let { add(it) }
            }
            trackerFallback?.let { add(it) }
        }
        for (candidate in candidates) {
            when (candidate) {
                is Bitmap -> return candidate.toDrawable(context.resources)
                is Icon -> {
                    val direct = runCatching { candidate.loadDrawable(context) }.getOrNull()
                    if (direct != null) return direct
                    val foreign = runCatching {
                        val pkgCtx = context.createPackageContext(packageName, 0)
                        candidate.loadDrawable(pkgCtx)
                    }.getOrNull()
                    if (foreign != null) return foreign
                }
            }
        }
        return null
    }

    private fun getExtraParcelable(extras: android.os.Bundle, key: String): Any? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { extras.getParcelable(key, Icon::class.java) }.getOrNull()
                ?: runCatching { extras.getParcelable(key, Bitmap::class.java) }.getOrNull()
        } else {
            @Suppress("DEPRECATION")
            runCatching { extras.getParcelable<android.os.Parcelable>(key) }.getOrNull()
        }

    private fun renderToSquareBitmap(drawable: Drawable, targetSize: Int): Bitmap? = runCatching {
        if (drawable is BitmapDrawable && drawable.bitmap != null && !drawable.bitmap.isRecycled) {
            val src = drawable.bitmap
            val maxDim = max(src.width, src.height)
            if (maxDim <= 0) return null
            val scale = targetSize.toFloat() / maxDim.toFloat()
            val w = (src.width * scale).toInt().coerceAtLeast(1)
            val h = (src.height * scale).toInt().coerceAtLeast(1)
            val out = createBitmap(targetSize, targetSize)
            val canvas = Canvas(out)
            val left = (targetSize - w) / 2
            val top = (targetSize - h) / 2
            val scaled = if (w == src.width && h == src.height) src else Bitmap.createScaledBitmap(src, w, h, true)
            canvas.drawBitmap(scaled, left.toFloat(), top.toFloat(), null)
            return out
        }
        val out = createBitmap(targetSize, targetSize)
        val canvas = Canvas(out)
        val iw = drawable.intrinsicWidth
        val ih = drawable.intrinsicHeight
        if (iw > 0 && ih > 0) {
            val maxDim = max(iw, ih)
            val scale = targetSize.toFloat() / maxDim.toFloat()
            val w = (iw * scale).toInt().coerceAtLeast(1)
            val h = (ih * scale).toInt().coerceAtLeast(1)
            val left = (targetSize - w) / 2
            val top = (targetSize - h) / 2
            drawable.setBounds(left, top, left + w, top + h)
        } else {
            drawable.setBounds(0, 0, targetSize, targetSize)
        }
        drawable.draw(canvas)
        out
    }.getOrNull()
}
