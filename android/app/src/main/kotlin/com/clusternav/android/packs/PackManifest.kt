package com.clusternav.android.packs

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

    fun download(file: String): File = File(downloads, file)
    fun partial(file: String): File = File(downloads, "$file.part")
    fun map(file: String): File = File(maps, file)
    fun build(buildId: String): File = File(routing, buildId)
    fun tiles(buildId: String): File = File(build(buildId), "tiles")
    fun staging(region: String, buildId: String): File = File(build(buildId), "staging/$region")
    fun list(region: String, buildId: String): File = File(build(buildId), "$region.list")

    fun make(dir: File) {
        if (!root.exists()) root.mkdirs()
        if (!dir.exists() && !dir.mkdirs()) {
            throw java.io.IOException("Failed to create ${dir.path}")
        }
    }

    fun move(from: File, to: File) {
        to.parentFile?.let(::make)
        if (to.exists()) to.delete()
        if (!from.renameTo(to)) {
            from.copyTo(to, overwrite = true)
            from.delete()
        }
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
        for (tile in tiles) {
            val dest = File(all, tile.path)
            val src = File(staged, tile.path)
            if (dest.exists() && dest.length() == tile.bytes) continue
            dest.parentFile?.let(::make)
            if (dest.exists()) dest.delete()
            if (!src.renameTo(dest)) {
                src.copyTo(dest, overwrite = true)
                src.delete()
            }
        }
        val listFile = list(region, buildId)
        listFile.parentFile?.let(::make)
        val tmp = File(listFile.parentFile, "${listFile.name}.tmp")
        tmp.writeText(tiles.joinToString("\n", postfix = "\n") { "${it.path}\t${it.bytes}" })
        if (listFile.exists()) listFile.delete()
        if (!tmp.renameTo(listFile)) {
            tmp.copyTo(listFile, overwrite = true)
            tmp.delete()
        }
        staged.deleteRecursively()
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
        for (path in mine.tiles.keys) {
            if (path !in needed) {
                File(tilesDir, path).delete()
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
