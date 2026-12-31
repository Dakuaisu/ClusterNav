package com.clusternav.android.vault

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.max

object VaultImage {
    const val MAX_PIXEL_SIZE = 3_000
    const val JPEG_QUALITY = 85

    fun toNormalizedJpeg(data: ByteArray): ByteArray {
        if (data.isEmpty()) throw VaultException(VaultError.INVALID_IMAGE)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw VaultException(VaultError.INVALID_IMAGE)
        }
        var sample = 1
        while (max(bounds.outWidth / (sample * 2), bounds.outHeight / (sample * 2)) >= MAX_PIXEL_SIZE) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = BitmapFactory.decodeByteArray(data, 0, data.size, opts)
            ?: throw VaultException(VaultError.INVALID_IMAGE)
        var result: Bitmap? = null
        try {
            val orientation = readExifOrientation(data)
            val matrix = Matrix()
            var hasTransform = false
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> {
                    matrix.postRotate(90f)
                    hasTransform = true
                }
                ExifInterface.ORIENTATION_ROTATE_180 -> {
                    matrix.postRotate(180f)
                    hasTransform = true
                }
                ExifInterface.ORIENTATION_ROTATE_270 -> {
                    matrix.postRotate(270f)
                    hasTransform = true
                }
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> {
                    matrix.postScale(-1f, 1f)
                    hasTransform = true
                }
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                    matrix.postScale(1f, -1f)
                    hasTransform = true
                }
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    matrix.postRotate(90f)
                    matrix.postScale(-1f, 1f)
                    hasTransform = true
                }
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    matrix.postRotate(270f)
                    matrix.postScale(-1f, 1f)
                    hasTransform = true
                }
            }
            val longest = max(decoded.width, decoded.height)
            if (longest > MAX_PIXEL_SIZE) {
                val ratio = MAX_PIXEL_SIZE.toFloat() / longest.toFloat()
                matrix.postScale(ratio, ratio)
                hasTransform = true
            }
            val outputBitmap = if (hasTransform) {
                Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
            } else {
                decoded
            }
            result = outputBitmap
            val out = ByteArrayOutputStream()
            val ok = outputBitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            if (!ok) throw VaultException(VaultError.INVALID_IMAGE)
            return out.toByteArray()
        } finally {
            if (result != null && result !== decoded) result.recycle()
            decoded.recycle()
        }
    }

    private fun readExifOrientation(data: ByteArray): Int = runCatching {
        ExifInterface(ByteArrayInputStream(data)).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL
        )
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
}
