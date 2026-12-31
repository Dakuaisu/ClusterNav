package com.clusternav.android.persistence

import androidx.core.util.AtomicFile
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

object SafeFileIO {
    class FileTooLargeException(message: String) : IOException(message)
    private val moveLock = Any()

    fun writeTextAtomic(target: File, content: String) {
        writeBytesAtomic(target, content.toByteArray(Charsets.UTF_8))
    }

    fun writeBytesAtomic(target: File, bytes: ByteArray) {
        if (target.isDirectory) {
            throw IOException("Cannot write file over directory: ${target.path}")
        }
        val parent = target.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw IOException("Could not create directory: ${parent.path}")
        }
        val atomic = AtomicFile(target)
        var stream: FileOutputStream? = null
        try {
            stream = atomic.startWrite()
            stream.write(bytes)
            stream.flush()
            runCatching { stream.fd.sync() }
            atomic.finishWrite(stream)
            // On Windows NTFS, AtomicFile.finishWrite's renameTo can fail silently when target already exists.
            val pendingNew = File("${target.path}.new")
            if (pendingNew.exists()) {
                moveReplaceAtomic(pendingNew, target)
                val backup = File("${target.path}.bak")
                if (backup.exists()) backup.delete()
            }
        } catch (e: IOException) {
            stream?.let { atomic.failWrite(it) }
            throw e
        } catch (e: Throwable) {
            stream?.let { atomic.failWrite(it) }
            throw IOException("Atomic write failed for ${target.path}", e)
        }
    }

    fun bakFile(target: File): File = File(target.parentFile, "${target.name}.bak")

    fun existsAtomic(target: File): Boolean =
        target.isFile || bakFile(target).isFile

    fun readBytesAtomic(target: File): ByteArray? {
        val bak = bakFile(target)
        if (!target.exists() && !bak.exists()) return null
        if (target.isDirectory) {
            throw IOException("Cannot read directory as file: ${target.path}")
        }
        val atomic = AtomicFile(target)
        return atomic.readFully()
    }

    fun readBytesAtomicLimited(target: File, maxBytes: Int): ByteArray? {
        val bak = bakFile(target)
        val hasTarget = target.exists()
        val hasBak = bak.exists()
        if (!hasTarget && !hasBak) return null
        if (target.isDirectory) {
            throw IOException("Cannot read directory as file: ${target.path}")
        }
        val sourceLen = when {
            hasTarget -> target.length()
            else -> bak.length()
        }
        if (sourceLen > maxBytes.toLong()) {
            throw FileTooLargeException("File exceeds maximum size of $maxBytes bytes: ${target.path}")
        }
        val bytes = readBytesAtomic(target) ?: return null
        if (bytes.size > maxBytes) {
            throw FileTooLargeException("File exceeds maximum size of $maxBytes bytes: ${target.path}")
        }
        return bytes
    }

    fun deleteAtomic(target: File): Boolean {
        val bak = bakFile(target)
        val pendingNew = File("${target.path}.new")
        if (pendingNew.isFile) pendingNew.delete()
        if (target.exists()) target.delete()
        if (bak.exists()) bak.delete()
        return !target.exists() && !bak.exists()
    }

    fun readTextAtomic(target: File): String? =
        readBytesAtomic(target)?.toString(Charsets.UTF_8)

    /**
     * Replaces [target] with [source] without deleting [target] first.
     * Suitable for native/MapLibre/Valhalla/FileProvider files where an AtomicFile .bak
     * naming convention is not appropriate.
     */
    fun moveReplaceAtomic(source: File, target: File) {
        val parent = target.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw IOException("Could not create directory: ${parent.path}")
        }
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }
    }

    fun writeWithTempReplace(target: File, write: (File) -> Unit) {
        val parent = target.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw IOException("Could not create directory: ${parent.path}")
        }
        val tmp = File.createTempFile("tmp-${target.name}.", ".tmp", parent)
        try {
            write(tmp)
            synchronized(moveLock) {
                moveReplaceAtomic(tmp, target)
            }
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        }
    }
}
