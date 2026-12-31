package com.clusternav.android.map

import android.content.Context
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

object OfflineMapStyle {
    private val jsonCodec = Json { ignoreUnknownKeys = true }

    fun template(context: Context, dark: Boolean): String? = try {
        val name = if (dark) "ride-dark.json" else "ride-light.json"
        context.assets.open("MapAssets/styles/$name").bufferedReader().use { it.readText() }
    } catch (_: Exception) {
        null
    }

    fun json(template: String, packFile: File): String? = json(template, listOf(packFile))

    fun json(template: String, packFiles: List<File>): String? {
        val validFiles = packFiles.distinctBy { it.absolutePath }
        if (validFiles.isEmpty()) return null
        fun pmtilesUri(file: File): String {
            val path = file.absolutePath.replace('\\', '/').trimStart('/')
            return "pmtiles://file:///$path"
        }
        val rendered = template.replace("{{PACK}}", pmtilesUri(validFiles.first()).removePrefix("pmtiles://"))
        return try {
            val root = jsonCodec.parseToJsonElement(rendered).jsonObject
            val sources = root["sources"]?.jsonObject ?: return null
            val protomaps = sources["protomaps"]?.jsonObject ?: return null
            val url = protomaps["url"]?.jsonPrimitive?.content ?: return null
            if (!url.startsWith("pmtiles://file:///")) return null
            if (validFiles.size == 1) return rendered

            val newSources = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>(sources)
            val extraSourceIds = mutableListOf<String>()
            for (idx in 1 until validFiles.size) {
                val srcId = "protomaps-$idx"
                extraSourceIds.add(srcId)
                val clonedSrc = LinkedHashMap(protomaps)
                clonedSrc["url"] = JsonPrimitive(pmtilesUri(validFiles[idx]))
                newSources[srcId] = JsonObject(clonedSrc)
            }
            val origLayers = root["layers"]?.jsonArray ?: return rendered
            val newLayers = mutableListOf<kotlinx.serialization.json.JsonElement>()
            for (layerEl in origLayers) {
                val layer = layerEl.jsonObject
                newLayers.add(layer)
                if (layer["source"]?.jsonPrimitive?.content == "protomaps") {
                    val baseId = layer["id"]?.jsonPrimitive?.content ?: continue
                    for ((offset, srcId) in extraSourceIds.withIndex()) {
                        val clonedLayer = LinkedHashMap(layer)
                        clonedLayer["id"] = JsonPrimitive("${baseId}__${offset + 1}")
                        clonedLayer["source"] = JsonPrimitive(srcId)
                        newLayers.add(JsonObject(clonedLayer))
                    }
                }
            }
            val updatedRoot = LinkedHashMap(root)
            updatedRoot["sources"] = JsonObject(newSources)
            updatedRoot["layers"] = JsonArray(newLayers)
            jsonCodec.encodeToString(JsonObject.serializer(), JsonObject(updatedRoot))
        } catch (_: Exception) {
            null
        }
    }
}
