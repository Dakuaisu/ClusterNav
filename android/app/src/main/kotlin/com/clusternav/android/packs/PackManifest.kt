package com.clusternav.android.packs

import com.clusternav.android.persistence.SafeFileIO
import com.clusternav.core.packs.PackCells
import com.clusternav.core.packs.PackRegion
import com.clusternav.core.packs.RoutingBuild
import com.clusternav.core.packs.RoutingPart
import com.clusternav.core.packs.TileArchive
import kotlinx.serialization.Serializable
import java.io.File

@Serializable
data class PackManifest(
    val routing: RoutingBuild? = null,
    val regions: List<Region> = emptyList(),
    val pending: List<Pending> = emptyList()
) {
    @Serializable
    data class MapInfo(
        val file: String,
        val build: String,
        val bytes: Long,
        val minZoom: Int,
        val maxZoom: Int
    )

    @Serializable
    data class RoutingInfo(
        val bytes: Long,
        val tiles: Int,
        val largestTile: Long,
        val probe: RoutingPart.Probe
    )

    @Serializable
    data class Region(
        val id: String,
        val name: String,
        val group: String,
        val cells: PackCells,
        val map: MapInfo? = null,
        val routing: RoutingInfo? = null
    ) {
        val bytes: Long get() = (map?.bytes ?: 0L) + (routing?.bytes ?: 0L)
    }

    @Serializable
    enum class Part { MAP, ROUTING }

    @Serializable
    data class Pending(
        val source: PackRegion,
        val part: Part,
        val routing: RoutingBuild? = null,
        val address: String,
        val received: Long = 0L,
        val isVerified: Boolean = false,
        val mobileData: Boolean = false
    ) {
        val region: String get() = source.id
        val file: String get() = (if (part == Part.MAP) source.map?.file else source.routing?.file).orEmpty()
        val bytes: Long get() = (if (part == Part.MAP) source.map?.bytes else source.routing?.bytes) ?: 0L
        val sha256: String get() = (if (part == Part.MAP) source.map?.sha256 else source.routing?.sha256).orEmpty()
    }

    fun updating(source: PackRegion, transform: (Region) -> Region): PackManifest {
        val mutable = regions.toMutableList()
        val idx = mutable.indexOfFirst { it.id == source.id }
        val base = if (idx >= 0) {
            mutable[idx].copy(name = source.name, group = source.group, cells = source.cells)
        } else {
            Region(id = source.id, name = source.name, group = source.group, cells = source.cells)
        }
        val updated = transform(base)
        if (idx >= 0) {
            mutable[idx] = updated
        } else {
            mutable.add(updated)
            mutable.sortBy { it.id }
        }
        return copy(regions = mutable)
    }
}

class PackFolder(baseDir: File) {
    // Kept in no_backup/ so Android Auto Backup never uploads multi-hundred-MB map packs.
    val root: File = File(baseDir, "Packs")
    val downloads: File = File(root, "downloads")
    val maps: File = File(root, "map")
    val routing: File = File(root, "routing")

    fun download(file: String): File = contained(downloads, file)
    fun partial(file: String): File = contained(downloads, "$file.part")
    fun map(file: String): File = contained(maps, file)
    fun build(buildId: String): File = contained(routing, buildId)
    fun tiles(buildId: String): File = contained(build(buildId), "tiles")
    fun staging(region: String, buildId: String): File = contained(contained(build(buildId), "staging"), region)
    fun list(region: String, buildId: String): File = contained(build(buildId), "$region.list")

    private fun contained(parent: File, childName: String): File {
        val parentPath = parent.toPath().toAbsolutePath().normalize()
        val candidatePath = parentPath.resolve(childName).normalize()
        if (!candidatePath.startsWith(parentPath) || candidatePath == parentPath) {
            throw java.io.IOException("Invalid pack path: $childName")
        }
        return candidatePath.toFile()
    }

    fun make(dir: File) {
        if (!root.exists()) root.mkdirs()
        if (!dir.exists() && !dir.mkdirs()) {
            throw java.io.IOException("Failed to create ${dir.path}")
        }
    }

    fun move(from: File, to: File) {
        to.parentFile?.let(::make)
        SafeFileIO.moveReplaceAtomic(from, to)
    }

    data class Listed(val tiles: Map<String, Long>) {
        val largest: Long get() = tiles.values.maxOrNull() ?: 0L
    }

    fun readList(region: String, buildId: String): Listed? {
        val file = list(region, buildId)
        if (!file.exists()) return null
        val map = mutableMapOf<String, Long>()
        runCatching {
            file.forEachLine { line ->
                val parts = line.split('\t')
                if (parts.size == 2) {
                    val bytes = parts[1].toLongOrNull()
                    if (bytes != null) map[parts[0]] = bytes
                }
            }
        }.getOrElse { return null }
        return Listed(map)
    }

    fun install(tiles: List<TileArchive.Tile>, region: String, buildId: String) {
        val staged = staging(region, buildId)
        val all = tiles(buildId)
        val allPath = all.toPath().toAbsolutePath().normalize()
        val stagedPath = staged.toPath().toAbsolutePath().normalize()
        val newlyMoved = mutableListOf<File>()
        try {
            for (tile in tiles) {
                val destPath = allPath.resolve(tile.path).normalize()
                val srcPath = stagedPath.resolve(tile.path).normalize()
                if (!destPath.startsWith(allPath) || !srcPath.startsWith(stagedPath)) {
                    throw java.io.IOException("Tile path escaped pack directory: ${tile.path}")
                }
                val dest = destPath.toFile()
                val src = srcPath.toFile()
                if (dest.exists() && dest.length() == tile.bytes) continue
                val existedBefore = dest.exists()
                dest.parentFile?.let(::make)
                SafeFileIO.moveReplaceAtomic(src, dest)
                if (!existedBefore) newlyMoved.add(dest)
            }
            val listFile = list(region, buildId)
            listFile.parentFile?.let(::make)
            SafeFileIO.writeTextAtomic(
                listFile,
                tiles.joinToString("\n", postfix = "\n") { "${it.path}\t${it.bytes}" }
            )
            staged.deleteRecursively()
        } catch (e: Throwable) {
            newlyMoved.forEach { runCatching { it.delete() } }
            throw e
        }
    }

    fun remove(region: String, buildId: String) {
        val mine = readList(region, buildId) ?: return
        val listFile = list(region, buildId)
        if (!listFile.delete() && listFile.exists()) return
        val buildDir = build(buildId)
        val others = buildDir.list()?.filter { it.endsWith(".list") }?.mapNotNull {
            readList(it.removeSuffix(".list"), buildId)
        }.orEmpty()
        if (others.isEmpty()) {
            buildDir.deleteRecursively()
            return
        }
        val needed = others.flatMapTo(mutableSetOf()) { it.tiles.keys }
        val tilesDir = tiles(buildId)
        val tilesPath = tilesDir.toPath().toAbsolutePath().normalize()
        for (path in mine.tiles.keys) {
            if (path !in needed) {
                val targetPath = tilesPath.resolve(path).normalize()
                if (targetPath.startsWith(tilesPath) && targetPath != tilesPath) {
                    targetPath.toFile().delete()
                }
            }
        }
    }

    companion object {
        fun delete(file: File) {
            if (file.isDirectory) file.deleteRecursively() else if (file.exists()) file.delete()
        }

        fun names(dir: File): List<String> = dir.list()?.toList().orEmpty()
    }
}
