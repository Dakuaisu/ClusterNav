package com.clusternav.android.map

import android.content.Context
import kotlinx.serialization.json.Json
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

    fun json(template: String, packFile: File): String? {
        val path = packFile.absolutePath.replace('\\', '/').trimStart('/')
        val uri = "file:///$path"
        val rendered = template.replace("{{PACK}}", uri)
        return try {
            val root = jsonCodec.parseToJsonElement(rendered).jsonObject
            val sources = root["sources"]?.jsonObject ?: return null
            val protomaps = sources["protomaps"]?.jsonObject ?: return null
            val url = protomaps["url"]?.jsonPrimitive?.content ?: return null
            if (url.startsWith("pmtiles://file:///")) rendered else null
        } catch (_: Exception) {
            null
        }
    }
}
