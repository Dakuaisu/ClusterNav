package com.clusternav.android.map

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class OfflineMapStyleTests {

    @Test
    fun multiPackStyleRegistersAllSourcesAndDuplicatesVectorLayers() {
        val dir = Files.createTempDirectory("style-test-").toFile()
        try {
            val pack1 = File(dir, "in-ncr.pmtiles").apply { writeBytes(byteArrayOf(1)) }
            val pack2 = File(dir, "in-uk.pmtiles").apply { writeBytes(byteArrayOf(2)) }
            val template = """
                {
                  "version": 8,
                  "sources": {
                    "protomaps": { "type": "vector", "url": "pmtiles://{{PACK}}" }
                  },
                  "layers": [
                    { "id": "background", "type": "background" },
                    { "id": "roads", "type": "line", "source": "protomaps", "source-layer": "transportation" }
                  ]
                }
            """.trimIndent()

            val rendered = OfflineMapStyle.json(template, listOf(pack1, pack2))
            assertNotNull(rendered)
            val root = Json.parseToJsonElement(rendered!!).jsonObject
            val sources = root["sources"]!!.jsonObject
            assertTrue(sources.containsKey("protomaps"))
            assertTrue(sources.containsKey("protomaps-1"))
            assertTrue(sources["protomaps"]!!.jsonObject["url"]!!.jsonPrimitive.content.endsWith("in-ncr.pmtiles"))
            assertTrue(sources["protomaps-1"]!!.jsonObject["url"]!!.jsonPrimitive.content.endsWith("in-uk.pmtiles"))

            val layerIds = root["layers"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content }
            assertEquals(listOf("background", "roads", "roads__1"), layerIds)
        } finally {
            dir.deleteRecursively()
        }
    }
}
