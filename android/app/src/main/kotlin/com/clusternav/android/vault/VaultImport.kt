package com.clusternav.android.vault

import android.content.Context
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.util.UUID

data class VaultPendingImport(
    val id: String = UUID.randomUUID().toString(),
    val data: ByteArray,
    val contentType: VaultDocument.ContentType
)

object VaultFileReader {
    fun read(context: Context, uri: Uri): VaultPendingImport {
        val mime = context.contentResolver.getType(uri).orEmpty().lowercase()
        val isPdf = mime.contains("pdf") || uri.toString().lowercase().endsWith(".pdf")
        val type = if (isPdf) VaultDocument.ContentType.PDF else VaultDocument.ContentType.IMAGE
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw VaultException(VaultError.UNAVAILABLE)
        val bytes = stream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8_192)
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                total += read
                if (type == VaultDocument.ContentType.PDF && total > DocumentVault.MAX_BYTES) {
                    throw VaultException(VaultError.TOO_LARGE)
                }
                if (total > DocumentVault.MAX_BYTES * 2) {
                    throw VaultException(VaultError.TOO_LARGE)
                }
                out.write(buf, 0, read)
            }
            out.toByteArray()
        }
        if (type == VaultDocument.ContentType.PDF && !isPdfBytes(bytes)) {
            throw VaultException(VaultError.CORRUPT)
        }
        return VaultPendingImport(data = bytes, contentType = type)
    }

    fun isPdfBytes(bytes: ByteArray): Boolean {
        if (bytes.size < 5) return false
        val header = String(bytes, 0, 5, Charsets.US_ASCII)
        return header == "%PDF-"
    }
}
