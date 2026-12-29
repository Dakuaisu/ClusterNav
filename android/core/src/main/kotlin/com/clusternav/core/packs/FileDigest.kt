package com.clusternav.core.packs

import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

object FileDigest {
    private const val PIECE_BYTES = 1 shl 20

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(PIECE_BYTES)
        FileInputStream(file).use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString(separator = "") { "%02x".format(it) }
    }
}
