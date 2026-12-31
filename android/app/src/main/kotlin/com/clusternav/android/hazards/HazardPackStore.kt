package com.clusternav.android.hazards

import android.content.Context
import android.net.Uri
import com.clusternav.core.destinations.Coordinate
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

data class InstalledHazardPack(
    val id: String,
    val metadata: HazardPackMetadata,
    val bytes: Long
)

class HazardPackStore(
    storageDir: File,
    private val openPack: (File) -> HazardPack = { HazardPack.open(it) }
) {
    private data class Entry(
        val item: InstalledHazardPack,
        val pack: HazardPack
    )

    private val folder = File(storageDir, "Hazards")
    private val lock = Any()
    private var entries: MutableMap<String, Entry>? = null
    private var unreadable: MutableList<String> = mutableListOf()

    fun installedPacks(): List<InstalledHazardPack> = synchronized(lock) {
        loadIfNeededLocked()
        entries!!.values
            .map { it.item }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.metadata.region })
    }

    fun unreadablePacks(): List<String> = synchronized(lock) {
        loadIfNeededLocked()
        unreadable.toList()
    }

    fun removeUnreadable() = synchronized(lock) {
        loadIfNeededLocked()
        val iterator = unreadable.listIterator(unreadable.size)
        while (iterator.hasPrevious()) {
            val id = iterator.previous()
            val target = File(folder, id)
            if (target.exists() && !target.delete()) {
                throw HazardPack.Failure.Unreadable()
            }
            iterator.remove()
        }
    }

    fun importFromUri(context: Context, uri: Uri): InstalledHazardPack {
        val stream = context.contentResolver.openInputStream(uri)
            ?: throw HazardPack.Failure.Unreadable()
        return stream.use { importStream(it) }
    }

    fun importFile(source: File): InstalledHazardPack {
        if (!source.isFile || Files.isSymbolicLink(source.toPath())) {
            throw HazardPack.Failure.Invalid()
        }
        return source.inputStream().use { importStream(it) }
    }

    private fun importStream(input: InputStream): InstalledHazardPack = synchronized(lock) {
        loadIfNeededLocked()
        val temp = File(folder, ".imp-${UUID.randomUUID().toString().take(8)}.sqlite")
        try {
            copyValidatedSqlite(input, temp)
            val region = openPack(temp).use { probe -> probe.metadata.region }

            val previous = entries!!.values.firstOrNull { it.item.metadata.region == region }
            val id = previous?.item?.id ?: "${UUID.randomUUID()}.sqlite"
            val destination = File(folder, id)
            val bytes = temp.length()
            val backup = if (previous != null) File(folder, ".backup-${UUID.randomUUID().toString().take(8)}.sqlite") else null
            if (backup != null && destination.exists()) {
                Files.copy(destination.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            // Close the previous handle before replacing on filesystems that lock open files (e.g. Windows JVM tests).
            previous?.pack?.close()
            try {
                try {
                    Files.move(
                        temp.toPath(),
                        destination.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING
                    )
                } catch (_: Exception) {
                    Files.move(temp.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
                val reopened = openPack(destination)
                val item = InstalledHazardPack(id = id, metadata = reopened.metadata, bytes = bytes)
                entries!![id] = Entry(item = item, pack = reopened)
                backup?.delete()
                return item
            } catch (e: Exception) {
                if (backup != null && backup.exists()) {
                    try {
                        Files.move(backup.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
                        val restored = openPack(destination)
                        entries!![id] = Entry(item = previous!!.item, pack = restored)
                    } catch (_: Exception) {
                        entries?.remove(id)
                    }
                } else {
                    destination.delete()
                }
                throw e
            } finally {
                backup?.delete()
            }
        } finally {
            temp.delete()
        }
    }

    private fun copyValidatedSqlite(input: InputStream, temp: File) {
        val header = ByteArray(20)
        var headerRead = 0
        while (headerRead < header.size) {
            val n = input.read(header, headerRead, header.size - headerRead)
            if (n < 0) throw HazardPack.Failure.Invalid()
            headerRead += n
        }
        val magic = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
        if (!header.copyOfRange(0, 16).contentEquals(magic) ||
            header[18].toInt() != 1 ||
            header[19].toInt() != 1
        ) {
            throw HazardPack.Failure.Invalid()
        }
        val buf = ByteArray(64 * 1024)
        var total = header.size.toLong()
        temp.outputStream().use { out ->
            out.write(header)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (n == 0) continue
                total += n.toLong()
                if (total > MAX_IMPORT_BYTES) throw HazardPack.Failure.Invalid()
                out.write(buf, 0, n)
            }
        }
    }

    fun remove(id: String) {
        synchronized(lock) {
            loadIfNeededLocked()
            val entry = entries!!.remove(id) ?: return
            entry.pack.close()
            val target = File(folder, id)
            if (target.exists() && !target.delete()) {
                throw HazardPack.Failure.Unreadable()
            }
        }
    }

    fun hazardsNear(rider: Coordinate, bounds: HazardBounds): List<HazardRecord> {
        val matching = synchronized(lock) {
            loadIfNeededLocked()
            entries!!.values
                .filter { it.item.metadata.bounds.intersects(bounds) }
                .map { it.pack }
        }
        val seen = mutableSetOf<Long>()
        val result = mutableListOf<HazardRecord>()
        for (pack in matching) {
            for (record in pack.hazards(bounds, near = rider)) {
                if (seen.add(record.id)) {
                    result.add(record)
                }
            }
        }
        return result
    }

    companion object {
        const val MAX_IMPORT_BYTES = 128L * 1024L * 1024L
    }

    private fun loadIfNeededLocked() {
        if (entries != null) return
        if (!folder.exists()) {
            folder.mkdirs()
        }
        val loaded = mutableMapOf<String, Entry>()
        val damaged = mutableListOf<String>()
        val files = folder.listFiles().orEmpty()
        for (file in files) {
            if (file.name.startsWith(".") || !file.name.endsWith(".sqlite")) continue
            val isSymlink = try {
                Files.isSymbolicLink(file.toPath())
            } catch (_: Exception) {
                true
            }
            if (!file.isFile || isSymlink) {
                damaged.add(file.name)
                continue
            }
            val pack = try {
                openPack(file)
            } catch (_: Exception) {
                damaged.add(file.name)
                continue
            }
            val item = InstalledHazardPack(id = file.name, metadata = pack.metadata, bytes = file.length())
            loaded[item.id] = Entry(item = item, pack = pack)
        }
        entries = loaded
        unreadable = damaged
    }
}
