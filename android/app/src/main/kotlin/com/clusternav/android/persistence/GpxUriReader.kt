package com.clusternav.android.persistence

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import com.clusternav.core.routing.GPXFile
import java.io.ByteArrayOutputStream
import java.io.InputStream

sealed class GpxReadResult {
    data class Ok(val bytes: ByteArray) : GpxReadResult()
    data object TooLarge : GpxReadResult()
    data object Unreadable : GpxReadResult()
}

object GpxUriReader {
    private const val BUFFER_BYTES = 64 * 1024

    fun readBounded(
        contentResolver: ContentResolver,
        uri: Uri,
        maxBytes: Int = GPXFile.MAX_BYTES
    ): GpxReadResult {
        val reportedSize = runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (idx >= 0 && cursor.moveToFirst() && !cursor.isNull(idx)) cursor.getLong(idx) else null
            }
        }.getOrNull()
        if (reportedSize != null && reportedSize > maxBytes.toLong()) {
            return GpxReadResult.TooLarge
        }

        val afdLength = runCatching {
            contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
        }.getOrNull()
        if (afdLength != null && afdLength >= 0L && afdLength > maxBytes.toLong()) {
            return GpxReadResult.TooLarge
        }

        return try {
            val stream = contentResolver.openInputStream(uri) ?: return GpxReadResult.Unreadable
            stream.use { readBoundedStream(it, maxBytes) }
        } catch (_: Exception) {
            GpxReadResult.Unreadable
        }
    }

    fun readBoundedStream(
        stream: InputStream,
        maxBytes: Int = GPXFile.MAX_BYTES
    ): GpxReadResult {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(BUFFER_BYTES)
        var total = 0L
        while (true) {
            val remainingAllowed = (maxBytes.toLong() + 1L) - total
            if (remainingAllowed <= 0L) return GpxReadResult.TooLarge
            val toRead = minOf(buf.size.toLong(), remainingAllowed).toInt()
            val n = stream.read(buf, 0, toRead)
            if (n <= 0) break
            total += n
            if (total > maxBytes.toLong()) {
                return GpxReadResult.TooLarge
            }
            out.write(buf, 0, n)
        }
        return GpxReadResult.Ok(out.toByteArray())
    }
}
