package com.clusternav.android.vault

import android.content.Context
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.ByteArrayOutputStream
import java.io.FileDescriptor
import java.io.IOException
import java.util.Locale
import java.util.UUID

data class VaultPendingImport(
    val id: String = UUID.randomUUID().toString(),
    val data: ByteArray,
    val contentType: VaultDocument.ContentType
)

object VaultFileReader {
    fun read(context: Context, uri: Uri): VaultPendingImport {
        val mime = context.contentResolver.getType(uri).orEmpty().lowercase(Locale.ROOT)
        val isPdf = mime.contains("pdf") || uri.toString().lowercase(Locale.ROOT).endsWith(".pdf")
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
        if (type == VaultDocument.ContentType.PDF) {
            try {
                if (!isPdfBytes(bytes)) {
                    throw VaultException(VaultError.CORRUPT)
                }
                validatePdfReadable(context, uri, bytes)
            } catch (e: Throwable) {
                bytes.fill(0)
                throw e
            }
        }
        return VaultPendingImport(data = bytes, contentType = type)
    }

    private fun validatePdfReadable(context: Context, uri: Uri, bytes: ByteArray) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            var rawFd: FileDescriptor? = null
            var pfd: ParcelFileDescriptor? = null
            var renderer: PdfRenderer? = null
            try {
                val fd = Os.memfd_create("vault-validate", 0)
                rawFd = fd
                var written = 0
                while (written < bytes.size) {
                    val count = Os.write(fd, bytes, written, bytes.size - written)
                    if (count <= 0) throw VaultException(VaultError.CORRUPT)
                    written += count
                }
                Os.lseek(fd, 0L, OsConstants.SEEK_SET)
                val dup = ParcelFileDescriptor.dup(fd)
                pfd = dup
                val pdf = PdfRenderer(dup)
                renderer = pdf
                if (pdf.pageCount <= 0) throw VaultException(VaultError.CORRUPT)
            } catch (_: ErrnoException) {
                throw VaultException(VaultError.UNAVAILABLE)
            } catch (_: SecurityException) {
                throw VaultException(VaultError.CORRUPT)
            } catch (_: IOException) {
                throw VaultException(VaultError.CORRUPT)
            } finally {
                runCatching { renderer?.close() }
                runCatching { pfd?.close() }
                if (rawFd != null) runCatching { Os.close(rawFd) }
            }
        } else {
            try {
                val pfd = context.contentResolver.openFileDescriptor(uri, "r")
                    ?: throw VaultException(VaultError.CORRUPT)
                pfd.use {
                    PdfRenderer(it).use { pdf ->
                        if (pdf.pageCount <= 0) throw VaultException(VaultError.CORRUPT)
                    }
                }
            } catch (_: SecurityException) {
                throw VaultException(VaultError.CORRUPT)
            } catch (_: IOException) {
                throw VaultException(VaultError.CORRUPT)
            }
        }
    }

    fun isPdfBytes(bytes: ByteArray): Boolean {
        if (bytes.size < 5) return false
        val header = String(bytes, 0, 5, Charsets.US_ASCII)
        return header == "%PDF-"
    }
}
