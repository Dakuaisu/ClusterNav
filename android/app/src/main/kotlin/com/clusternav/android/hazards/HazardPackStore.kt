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
            temp.outputStream().use { out -> input.copyTo(out) }
            val probe = openPack(temp)
            val region = probe.metadata.region
            probe.close()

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
                        entries = null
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
                .filter { it.item.metadata.bounds.contains(rider) }
                .map { it.pack }
        }
        val seen = mutableSetOf<Long>()
        val result = mutableListOf<HazardRecord>()
        for (pack in matching) {
            for (record in pack.hazards(bounds)) {
                if (seen.add(record.id)) {
                    result.add(record)
                }
            }
        }
        return result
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
