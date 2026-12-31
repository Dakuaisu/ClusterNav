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
import java.util.concurrent.ConcurrentHashMap

object OfflineMapStyle {
    private val jsonCodec = Json { ignoreUnknownKeys = true }
    private val parsedTemplates = ConcurrentHashMap<String, JsonObject>()
    private val renderedJsonCache = object : LinkedHashMap<String, String>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 4
    }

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
        val cacheKey = "${template.hashCode()}:${template.length}|" + validFiles.joinToString(";") { it.absolutePath }
        synchronized(renderedJsonCache) {
            renderedJsonCache[cacheKey]?.let { return it }
        }
        fun pmtilesUri(file: File): String {
            val path = file.absolutePath.replace('\\', '/').trimStart('/')
            return "pmtiles://file:///$path"
        }
        return try {
            val root = parsedTemplates[template] ?: jsonCodec.parseToJsonElement(template).jsonObject.also {
                if (parsedTemplates.size < 4) parsedTemplates[template] = it
            }
            val sources = root["sources"]?.jsonObject ?: return null
            val protomaps = sources["protomaps"]?.jsonObject ?: return null
            val rawUrl = protomaps["url"]?.jsonPrimitive?.content ?: return null
            val firstUri = pmtilesUri(validFiles.first())
            val resolvedFirst = rawUrl.replace("{{PACK}}", firstUri.removePrefix("pmtiles://"))
            if (!resolvedFirst.startsWith("pmtiles://file:///")) return null

            val newSources = LinkedHashMap<String, kotlinx.serialization.json.JsonElement>(sources)
            val updatedProtomaps = LinkedHashMap(protomaps)
            updatedProtomaps["url"] = JsonPrimitive(resolvedFirst)
            newSources["protomaps"] = JsonObject(updatedProtomaps)

            val extraSourceIds = mutableListOf<String>()
            for (idx in 1 until validFiles.size) {
                val srcId = "protomaps-$idx"
                extraSourceIds.add(srcId)
                val clonedSrc = LinkedHashMap(updatedProtomaps)
                clonedSrc["url"] = JsonPrimitive(pmtilesUri(validFiles[idx]))
                newSources[srcId] = JsonObject(clonedSrc)
            }
            val updatedRoot = LinkedHashMap(root)
            updatedRoot["sources"] = JsonObject(newSources)
            val origLayers = root["layers"]?.jsonArray
            if (extraSourceIds.isNotEmpty() && origLayers != null) {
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
                updatedRoot["layers"] = JsonArray(newLayers)
            }
            jsonCodec.encodeToString(JsonObject.serializer(), JsonObject(updatedRoot)).also { encoded ->
                synchronized(renderedJsonCache) {
                    renderedJsonCache[cacheKey] = encoded
                }
            }
        } catch (_: Exception) {
            null
        }
    }
}
