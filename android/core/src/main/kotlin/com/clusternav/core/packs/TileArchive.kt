package com.clusternav.core.packs

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

object TileArchive {
    sealed class Problem(message: String) : Exception(message) {
        class Truncated : Problem("Archive ended early")
        class BadHeader : Problem("Archive header is corrupt")
        class UnexpectedEntry(val path: String) : Problem("Unexpected entry: $path")
        class TooLarge(val path: String) : Problem("Tile too large: $path")
        class Storage(cause: Throwable? = null) : Problem("Could not read or write tile storage", ) {
            init {
                if (cause != null) initCause(cause)
            }
        }
    }

    data class Tile(val path: String, val bytes: Long)

    private const val BLOCK = 512
    private const val PIECE = 1 shl 20
    private const val LARGEST_TILE = 1L shl 30
    private val COUNTS = intArrayOf(4_050, 64_800, 1_036_800)
    private val TILE_REGEX = Regex("([0-2])/((?:[0-9]{3}/){1,2}[0-9]{3})\\.gph")

    fun unpack(
        archive: File,
        intoFolder: File,
        finish: (File) -> Unit = {}
    ): List<Tile> {
        try {
            return read(archive, intoFolder, finish)
        } catch (problem: Problem) {
            throw problem
        } catch (io: IOException) {
            throw Problem.Storage(io)
        } catch (ex: SecurityException) {
            throw Problem.Storage(ex)
        }
    }

    private fun read(archive: File, intoFolder: File, finish: (File) -> Unit): List<Tile> {
        val tiles = mutableListOf<Tile>()
        val header = ByteArray(BLOCK)
        val trailer = ByteArray(BLOCK)
        val buffer = ByteArray(PIECE)
        val rootCanonical = intoFolder.canonicalFile

        FileInputStream(archive).use { input ->
            while (true) {
                readExactly(input, header)
                if (header.all { it.toInt() == 0 }) {
                    readExactly(input, trailer)
                    if (!trailer.all { it.toInt() == 0 }) throw Problem.BadHeader()
                    return tiles
                }
                val tile = parseMember(header)
                val target = File(intoFolder, tile.path)
                val canonicalParent = target.parentFile?.canonicalFile
                val rootPath = rootCanonical.toPath()
                if (canonicalParent == null ||
                    !canonicalParent.toPath().startsWith(rootPath) ||
                    !target.canonicalFile.toPath().startsWith(rootPath)
                ) {
                    throw Problem.UnexpectedEntry(tile.path)
                }
                val parent = target.parentFile ?: throw Problem.Storage()
                if (!parent.exists() && !parent.mkdirs()) throw Problem.Storage()
                val part = File(parent, "${target.name}.part")
                try {
                    FileOutputStream(part).use { output ->
                        var left = tile.bytes
                        while (left > 0L) {
                            val toRead = minOf(left, buffer.size.toLong()).toInt()
                            val n = input.read(buffer, 0, toRead)
                            if (n <= 0) throw Problem.Truncated()
                            output.write(buffer, 0, n)
                            left -= n.toLong()
                        }
                        val remainder = (tile.bytes % BLOCK).toInt()
                        if (remainder != 0) {
                            val pad = BLOCK - remainder
                            readExactly(input, ByteArray(pad))
                        }
                    }
                    finish(part)
                    try {
                        Files.move(
                            part.toPath(),
                            target.toPath(),
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.ATOMIC_MOVE
                        )
                    } catch (_: AtomicMoveNotSupportedException) {
                        Files.move(
                            part.toPath(),
                            target.toPath(),
                            StandardCopyOption.REPLACE_EXISTING
                        )
                    }
                } catch (e: Throwable) {
                    part.delete()
                    throw e
                }
                tiles.add(tile)
            }
        }
    }

    private fun readExactly(input: FileInputStream, dest: ByteArray) {
        var offset = 0
        while (offset < dest.size) {
            val n = input.read(dest, offset, dest.size - offset)
            if (n <= 0) throw Problem.Truncated()
            offset += n
        }
    }

    private fun parseMember(header: ByteArray): Tile {
        var sum = 0
        for (i in 0 until BLOCK) {
            sum += if (i in 148 until 156) 32 else (header[i].toInt() and 0xFF)
        }
        val storedChecksum = parseOctal(header, 148, 156) ?: throw Problem.BadHeader()
        if (storedChecksum != sum.toLong()) throw Problem.BadHeader()

        val nameEnd = (0 until 100).firstOrNull { header[it].toInt() == 0 } ?: 100
        val name = header.copyOfRange(0, nameEnd).decodeToString()
        val typeFlag = header[156].toInt() and 0xFF
        val prefixAllZero = (345 until 500).all { header[it].toInt() == 0 }
        if ((typeFlag != '0'.code && typeFlag != 0) || !prefixAllZero || !isTile(name)) {
            throw Problem.UnexpectedEntry(name)
        }
        val bytes = parseOctal(header, 124, 136) ?: throw Problem.BadHeader()
        if (bytes > LARGEST_TILE) throw Problem.TooLarge(name)
        return Tile(path = name, bytes = bytes)
    }

    private fun parseOctal(header: ByteArray, start: Int, endExclusive: Int): Long? {
        var i = start
        while (i < endExclusive && header[i] == 32.toByte()) i++
        val sb = StringBuilder()
        while (i < endExclusive && header[i] != 0.toByte() && header[i] != 32.toByte()) {
            sb.append((header[i].toInt() and 0xFF).toChar())
            i++
        }
        if (sb.isEmpty()) return null
        val value = sb.toString().toLongOrNull(8) ?: return null
        return value.takeIf { it >= 0L }
    }

    fun isTile(path: String): Boolean {
        val match = TILE_REGEX.matchEntire(path) ?: return false
        val level = match.groupValues[1].toIntOrNull() ?: return false
        val group = match.groupValues[2]
        val expectedLength = if (level == 2) 11 else 7
        if (group.length != expectedLength) return false
        val number = group.replace("/", "").toIntOrNull() ?: return false
        return number < COUNTS[level]
    }
}
