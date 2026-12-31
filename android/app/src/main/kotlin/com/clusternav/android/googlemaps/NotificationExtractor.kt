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

    fun extract(context: Context, sbn: StatusBarNotification, includePngBytes: Boolean = true): ExtractedNotification {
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
            sbnOngoing = sbn.isOngoing,
            includePngBytes = includePngBytes
        )
    }

    fun extractFromNotification(
        context: Context,
        packageName: String,
        notificationKey: String?,
        postedAtWallMs: Long,
        notification: Notification,
        sbnOngoing: Boolean = false,
        includePngBytes: Boolean = true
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
            runCatching { if (it.containsKey(Notification.EXTRA_PROGRESS)) it.getInt(Notification.EXTRA_PROGRESS) else null }.getOrNull()
        }
        var progressMax: Int? = extras?.let {
            runCatching { if (it.containsKey(Notification.EXTRA_PROGRESS_MAX)) it.getInt(Notification.EXTRA_PROGRESS_MAX) else null }.getOrNull()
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
        var glyph: TurnIconGlyph? = null
        var pngBytes: ByteArray? = null
        if (bitmap != null) {
            try {
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                glyph = TurnIconGlyph.fromArgb(bitmap.width, bitmap.height, pixels)
                if (includePngBytes) {
                    pngBytes = runCatching {
                        ByteArrayOutputStream().use { out ->
                            if (bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) out.toByteArray() else null
                        }
                    }.getOrNull()
                }
            } finally {
                bitmap.recycle()
            }
        }

        val textLines = extras?.let {
            runCatching {
                it.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
                    ?.mapNotNull { line -> line?.toString()?.takeIf(String::isNotBlank) }
            }.getOrNull()
        }.orEmpty()

        val raw = RawNavigationNotification(
            packageName = packageName,
            postedAtWallMs = postedAtWallMs,
            isOngoing = isOngoing,
            title = safeCharSequence(extras, Notification.EXTRA_TITLE),
            text = safeCharSequence(extras, Notification.EXTRA_TEXT),
            subText = safeCharSequence(extras, Notification.EXTRA_SUB_TEXT),
            bigText = safeCharSequence(extras, Notification.EXTRA_BIG_TEXT),
            infoText = safeCharSequence(extras, Notification.EXTRA_INFO_TEXT),
            contentDescription = notification.tickerText?.toString(),
            notificationKey = notificationKey,
            category = notification.category,
            channelId = notification.channelId,
            titleBig = safeCharSequence(extras, Notification.EXTRA_TITLE_BIG),
            summaryText = safeCharSequence(extras, Notification.EXTRA_SUMMARY_TEXT),
            textLines = textLines,
            shortCriticalText = shortCriticalText,
            isPromotedOngoing = isPromoted,
            template = extras?.let { runCatching { it.getString(Notification.EXTRA_TEMPLATE) }.getOrNull() },
            progress = progress,
            progressMax = progressMax,
            iconGlyph = glyph
        )
        return ExtractedNotification(raw = raw, iconPngBytes = pngBytes)
    }

    private fun safeCharSequence(extras: android.os.Bundle?, key: String): String? =
        extras?.let { runCatching { it.getCharSequence(key)?.toString() }.getOrNull() }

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
            val rawSrc = drawable.bitmap
            val maxDim = max(rawSrc.width, rawSrc.height)
            if (maxDim <= 0) return null
            val needsCopy = rawSrc.config == Bitmap.Config.HARDWARE
            val src = if (needsCopy) rawSrc.copy(Bitmap.Config.ARGB_8888, false) ?: return null else rawSrc
            var scaled: Bitmap? = null
            try {
                val scale = targetSize.toFloat() / maxDim.toFloat()
                val w = (src.width * scale).toInt().coerceAtLeast(1)
                val h = (src.height * scale).toInt().coerceAtLeast(1)
                val out = createBitmap(targetSize, targetSize)
                val canvas = Canvas(out)
                val left = (targetSize - w) / 2
                val top = (targetSize - h) / 2
                val drawn = if (w == src.width && h == src.height) {
                    src
                } else {
                    Bitmap.createScaledBitmap(src, w, h, true).also { scaled = it }
                }
                canvas.drawBitmap(drawn, left.toFloat(), top.toFloat(), null)
                return out
            } finally {
                if (scaled !== null && scaled !== src && scaled !== rawSrc) {
                    scaled?.recycle()
                }
                if (needsCopy && src !== rawSrc) {
                    src.recycle()
                }
            }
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
