package com.clusternav.android.navigation

import android.content.Context
import com.clusternav.android.persistence.SafeFileIO
import com.clusternav.core.routing.OnDeviceEngineFailure
import com.valhalla.valhalla.Valhalla
import com.valhalla.valhalla.ValhallaException
import org.json.JSONObject
import java.io.File

interface RawRouteEngine {
    fun open(tileDirectory: File, cacheBytes: Long)
    fun route(requestJson: String): String
    fun close()
}

class ValhallaEngine(context: Context) : RawRouteEngine {
    private val appContext: Context = context.applicationContext
    private val lock = Any()
    private var engine: Valhalla? = null

    override fun open(tileDirectory: File, cacheBytes: Long) = synchronized(lock) {
        closeLocked()
        val configFile = File(appContext.noBackupFilesDir, "valhalla-config.json")
        val json = buildConfigJson(tileDirectory, cacheBytes)
        SafeFileIO.writeWithTempReplace(configFile) { tmp -> tmp.writeText(json) }
        engine = translated { Valhalla(configFile.absolutePath) }
    }

    override fun route(requestJson: String): String = synchronized(lock) {
        val current = engine ?: throw OnDeviceEngineFailure.NotReady()
        translated { current.routeRaw(requestJson) }
    }

    override fun close() = synchronized(lock) {
        closeLocked()
    }

    private fun closeLocked() {
        try {
            engine?.close()
        } catch (_: Exception) {
        }
        engine = null
    }

    private fun buildConfigJson(tileDirectory: File, cacheBytes: Long): String {
        val baseText = try {
            Valhalla::class.java.getResourceAsStream("/com/valhalla/valhalla/default.json")
                ?.bufferedReader()?.use { it.readText() }
        } catch (_: Exception) {
            null
        }
        val root = if (baseText != null) JSONObject(baseText) else minimalFallbackConfig()

        val mjolnir = root.optJSONObject("mjolnir") ?: JSONObject().also { root.put("mjolnir", it) }
        mjolnir.put("tile_dir", tileDirectory.absolutePath)
        // Never set tile_extract or tile_url so Valhalla stays strictly on loose offline tiles.
        mjolnir.remove("tile_extract")
        mjolnir.remove("traffic_extract")
        mjolnir.remove("tile_url")
        mjolnir.put("max_cache_size", cacheBytes)
        mjolnir.put("use_lru_mem_cache", true)
        mjolnir.put("lru_mem_cache_hard_control", true)

        val limits = root.optJSONObject("service_limits") ?: JSONObject().also { root.put("service_limits", it) }
        val motorcycle = limits.optJSONObject("motorcycle") ?: JSONObject().also { limits.put("motorcycle", it) }
        motorcycle.put("max_distance", 5_000_000.0)

        val thor = root.optJSONObject("thor") ?: JSONObject().also { root.put("thor", it) }
        thor.put("max_reserved_labels_count_bidir_astar", 250_000)
        thor.put("clear_reserved_memory", true)

        return root.toString()
    }

    private fun minimalFallbackConfig(): JSONObject = JSONObject().apply {
        put("mjolnir", JSONObject())
        put("loki", JSONObject().put("use_connectivity", true))
        put("thor", JSONObject())
        put("odin", JSONObject())
        put("service_limits", JSONObject().put("motorcycle", JSONObject()))
    }

    private fun <T> translated(block: () -> T): T = try {
        block()
    } catch (e: ValhallaException.Internal) {
        val code = ERROR_CODE_REGEX.find(e.message.orEmpty())?.groupValues?.get(1)?.toIntOrNull() ?: -1
        throw OnDeviceEngineFailure.Engine(code, e.message.orEmpty())
    } catch (e: Exception) {
        throw OnDeviceEngineFailure.Engine(-1, e.message.orEmpty())
    }

    companion object {
        private val ERROR_CODE_REGEX = Regex("code=(-?\\d+)")
    }
}
