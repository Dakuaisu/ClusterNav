package com.clusternav.core.packs

import com.clusternav.core.destinations.Coordinate
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.serializer
import java.net.URI

object PackFormat {
    const val CATALOGUE_SCHEMA = 1
    const val MAP_TILES = "protomaps-4"
    const val MAP_FILE = "pmtiles"
    const val ROUTING_ARCHIVE = "tiles-tar"
    const val VALHALLA_SERIES = "3.9"
}

object PackHost {
    private val hostRegex = Regex("""(?:[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?\.)+[A-Za-z]{2,}""")
    private val folderRegex = Regex("""[A-Za-z0-9][A-Za-z0-9._-]*""")

    fun validateHost(text: String): String? {
        val host = text.trim()
        return if (hostRegex.matches(host)) host else null
    }

    fun validatePackHost(text: String): String? {
        val trimmed = text.trim()
        val slash = trimmed.indexOf('/')
        if (slash < 0) return validateHost(trimmed)
        val host = validateHost(trimmed.substring(0, slash)) ?: return null
        val folder = trimmed.substring(slash + 1)
        if (folder == "." || folder == ".." || !folderRegex.matches(folder)) return null
        return "$host/$folder"
    }

    fun catalogueUrl(packHostText: String): String? =
        validatePackHost(packHostText)?.let { "https://$it/v1/catalog.json" }
}

sealed class PackCatalogueProblem(message: String) : Exception(message) {
    class TooLarge : PackCatalogueProblem("Pack catalogue is too large")
    class Corrupt : PackCatalogueProblem("Pack catalogue is unreadable")
    class UnknownSchema(val schema: Int) : PackCatalogueProblem("Unsupported pack catalogue schema $schema")
}

@Serializable
data class RoutingBuild(
    val build: String,
    val valhalla: String,
    val data: String
)

@Serializable
data class MapPart(
    val build: String,
    val minZoom: Int,
    val maxZoom: Int,
    val file: String,
    val bytes: Long,
    val sha256: String
)

@Serializable
data class RoutingPart(
    val file: String,
    val bytes: Long,
    val sha256: String,
    val tiles: Int,
    val probe: Probe
) {
    @Serializable
    data class Place(val lat: Double, val lon: Double) {
        val coordinate: Coordinate? get() = Coordinate.of(lat, lon)
    }

    @Serializable
    data class Probe(val from: Place, val to: Place) {
        val isOnEarth: Boolean get() = from.coordinate != null && to.coordinate != null
    }
}

@Serializable(with = PackCellsSerializer::class)
data class PackCells(val runs: List<List<Int>>) {
    fun contains(place: Coordinate): Boolean {
        val row = minOf(((place.latitude + 90.0) * 4.0).toInt(), ROWS - 1)
        val column = minOf(((place.longitude + 180.0) * 4.0).toInt(), COLUMNS - 1)
        var lo = 0
        var hi = runs.lastIndex
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val run = runs[mid]
            val r = run[0]
            when {
                r < row || (r == row && run[2] < column) -> lo = mid + 1
                r > row || (r == row && run[1] > column) -> hi = mid - 1
                else -> return true
            }
        }
        return false
    }

    val count: Int get() = runs.sumOf { it[2] - it[1] + 1 }

    val tileIds: List<Int>
        get() = runs.flatMap { run -> (run[1]..run[2]).map { col -> run[0] * COLUMNS + col } }

    companion object {
        const val ROWS = 720
        const val COLUMNS = 1_440
        const val MOST_RUNS = 2_000

        fun of(runs: List<List<Int>>): PackCells? {
            if (runs.isEmpty() || runs.size > MOST_RUNS) return null
            var lastRow = -1
            var lastCol = -1
            for (run in runs) {
                if (run.size != 3) return null
                val row = run[0]
                val start = run[1]
                val end = run[2]
                if (row !in 0 until ROWS || start < 0 || start > end || end >= COLUMNS) return null
                if (!(row > lastRow || (row == lastRow && start > lastCol))) return null
                lastRow = row
                lastCol = end
            }
            return PackCells(runs)
        }
    }
}

object PackCellsSerializer : KSerializer<PackCells> {
    private val delegate = serializer<List<List<Int>>>()
    override val descriptor: SerialDescriptor = delegate.descriptor

    override fun deserialize(decoder: Decoder): PackCells {
        val runs = delegate.deserialize(decoder)
        return PackCells.of(runs) ?: throw IllegalArgumentException("cells out of range or out of order")
    }

    override fun serialize(encoder: Encoder, value: PackCells) {
        delegate.serialize(encoder, value.runs)
    }
}

@Serializable
data class PackRegion(
    val id: String,
    val name: String,
    val group: String,
    val cells: PackCells,
    val map: MapPart? = null,
    val routing: RoutingPart? = null,
    val needsNewerApp: Boolean = false
) {
    val files: Set<String>
        get() = buildSet {
            map?.file?.let(::add)
            routing?.file?.let(::add)
        }
}

internal object PackRules {
    private val idRegex = Regex("[a-z0-9][a-z0-9-]{1,23}")
    private val fileRegex = Regex("[a-z0-9][a-z0-9-]{0,59}\\.(pmtiles|tar)")
    private val sumRegex = Regex("[0-9a-f]{64}")
    private val buildRegex = Regex("[0-9]{8}[a-z]?")

    fun isId(text: String): Boolean = idRegex.matches(text)
    fun isFile(text: String, kind: String): Boolean = fileRegex.matchEntire(text)?.groupValues?.get(1) == kind
    fun isSum(text: String): Boolean = sumRegex.matches(text)
    fun isBuild(text: String): Boolean = buildRegex.matches(text)
    fun isName(text: String): Boolean = text.length in 1..60 && text.none { it == '\n' || it == '\r' }
    fun isSize(bytes: Long): Boolean = bytes in 1L..4_000_000_000L
}

@Serializable
data class PackCatalogue(
    val schema: Int,
    val generated: String,
    val licence: String,
    val base: String? = null,
    val routing: RoutingBuild? = null,
    val regions: List<PackRegion>
) {
    fun addressOf(file: String, catalogueUrl: String): String {
        val prefix = base ?: run {
            val slash = catalogueUrl.lastIndexOf('/')
            if (slash >= 0) catalogueUrl.substring(0, slash + 1) else catalogueUrl
        }
        return if (prefix.endsWith('/')) prefix + file else "$prefix/$file"
    }

    companion object {
        private const val MOST_BYTES = 2_000_000
        private const val MOST_REGIONS = 500
        private val json = Json { ignoreUnknownKeys = true }

        @Serializable
        private data class RawMap(
            val format: String,
            val build: String,
            val tiles: String,
            val file: String,
            val sha256: String,
            val minZoom: Int,
            val maxZoom: Int,
            val bytes: Long
        )

        @Serializable
        private data class RawRouting(
            val format: String,
            val file: String,
            val sha256: String,
            val bytes: Long,
            val tiles: Int,
            val probe: RoutingPart.Probe
        )

        @Serializable
        private data class RawRegion(
            val id: String,
            val name: String,
            val group: String,
            val cells: List<List<Int>>,
            val map: RawMap? = null,
            val routing: RawRouting? = null
        ) {
            fun checked(build: RoutingBuild?): PackRegion? {
                if (!PackRules.isId(id) || !PackRules.isName(name) || !PackRules.isName(group)) return null
                val checkedCells = PackCells.of(cells) ?: return null
                var mapPart: MapPart? = null
                var routingPart: RoutingPart? = null
                var needsNewerApp = false

                if (map != null) {
                    if (map.format == PackFormat.MAP_FILE && map.tiles == PackFormat.MAP_TILES) {
                        if (!PackRules.isFile(map.file, "pmtiles") ||
                            !PackRules.isSum(map.sha256) ||
                            !PackRules.isSize(map.bytes) ||
                            !PackRules.isBuild(map.build) ||
                            map.minZoom < 0 ||
                            map.minZoom > map.maxZoom ||
                            map.maxZoom > 15
                        ) {
                            return null
                        }
                        mapPart = MapPart(
                            build = map.build,
                            minZoom = map.minZoom,
                            maxZoom = map.maxZoom,
                            file = map.file,
                            bytes = map.bytes,
                            sha256 = map.sha256
                        )
                    } else {
                        needsNewerApp = true
                    }
                }

                if (routing != null) {
                    if (routing.format == PackFormat.ROUTING_ARCHIVE &&
                        build != null &&
                        build.valhalla.startsWith(PackFormat.VALHALLA_SERIES + ".")
                    ) {
                        if (!PackRules.isFile(routing.file, "tar") ||
                            !PackRules.isSum(routing.sha256) ||
                            !PackRules.isSize(routing.bytes) ||
                            routing.tiles <= 0 ||
                            !routing.probe.isOnEarth
                        ) {
                            return null
                        }
                        routingPart = RoutingPart(
                            file = routing.file,
                            bytes = routing.bytes,
                            sha256 = routing.sha256,
                            tiles = routing.tiles,
                            probe = routing.probe
                        )
                    } else {
                        needsNewerApp = true
                    }
                }

                return PackRegion(
                    id = id,
                    name = name,
                    group = group,
                    cells = checkedCells,
                    map = mapPart,
                    routing = routingPart,
                    needsNewerApp = needsNewerApp
                )
            }
        }

        fun read(data: ByteArray): PackCatalogue {
            if (data.size > MOST_BYTES) throw PackCatalogueProblem.TooLarge()
            val root: JsonObject = try {
                json.parseToJsonElement(data.decodeToString()).jsonObject
            } catch (_: Exception) {
                throw PackCatalogueProblem.Corrupt()
            }
            val schemaPrimitive = root["schema"] as? JsonPrimitive ?: throw PackCatalogueProblem.Corrupt()
            val schema = if (!schemaPrimitive.isString) schemaPrimitive.intOrNull else null
            if (schema == null) throw PackCatalogueProblem.Corrupt()
            if (schema != PackFormat.CATALOGUE_SCHEMA) throw PackCatalogueProblem.UnknownSchema(schema)

            val generated = (root["generated"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?: throw PackCatalogueProblem.Corrupt()
            val licence = (root["licence"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?: throw PackCatalogueProblem.Corrupt()

            val baseElement = root["base"]
            val base: String? = when (baseElement) {
                null, is kotlinx.serialization.json.JsonNull -> null
                is JsonPrimitive -> {
                    val text = baseElement.takeIf { it.isString }?.content ?: throw PackCatalogueProblem.Corrupt()
                    if (!text.startsWith("https://") || !text.endsWith("/")) throw PackCatalogueProblem.Corrupt()
                    val uri = runCatching { URI(text) }.getOrNull()
                    if (uri == null ||
                        !uri.scheme.equals("https", ignoreCase = true) ||
                        uri.host.isNullOrBlank() ||
                        uri.userInfo != null ||
                        uri.rawQuery != null ||
                        uri.rawFragment != null ||
                        uri.rawPath?.contains("..") == true
                    ) {
                        throw PackCatalogueProblem.Corrupt()
                    }
                    text
                }
                else -> throw PackCatalogueProblem.Corrupt()
            }

            val routingBuild: RoutingBuild? = root["routing"]?.takeUnless { it is kotlinx.serialization.json.JsonNull }?.let { element ->
                val decoded = runCatching { json.decodeFromJsonElement(RoutingBuild.serializer(), element) }.getOrNull()
                    ?: throw PackCatalogueProblem.Corrupt()
                decoded.takeIf { PackRules.isBuild(it.build) }
            }

            val regionsArray = root["regions"] as? JsonArray ?: throw PackCatalogueProblem.Corrupt()
            if (regionsArray.size > MOST_REGIONS) throw PackCatalogueProblem.Corrupt()

            val ids = mutableSetOf<String>()
            val files = mutableSetOf<String>()
            val regions = mutableListOf<PackRegion>()
            for (element: JsonElement in regionsArray) {
                val raw = runCatching { json.decodeFromJsonElement(RawRegion.serializer(), element) }.getOrNull()
                    ?: continue
                val checked = raw.checked(routingBuild) ?: continue
                if (checked.id in ids || checked.files.any { it in files }) continue
                ids.add(checked.id)
                files.addAll(checked.files)
                regions.add(checked)
            }

            return PackCatalogue(
                schema = schema,
                generated = generated,
                licence = licence,
                base = base,
                routing = routingBuild,
                regions = regions
            )
        }
    }
}
