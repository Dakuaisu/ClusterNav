package com.clusternav.android.places

import com.clusternav.core.destinations.MapLinkParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.util.concurrent.TimeUnit

class ShortLinkExpander(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .cookieJar(CookieJar.NO_COOKIES)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build(),
    private val allowedHostOverride: ((String) -> Boolean)? = null
) {
    private fun isAllowedHost(host: String): Boolean =
        allowedHostOverride?.invoke(host)
            ?: (MapLinkParser.isShortLinkHost(host) ||
                MapLinkParser.isGoogleHost(host) ||
                MapLinkParser.isAppleMapsHost(host))

    suspend fun expand(url: String, maxHops: Int = 5): String? = withContext(Dispatchers.IO) {
        var current = url
        repeat(maxHops) {
            val uri = try {
                URI(current)
            } catch (_: Exception) {
                return@withContext null
            }
            val host = uri.host ?: return@withContext null
            if (!isAllowedHost(host) || uri.scheme?.lowercase() != "https") return@withContext null
            try {
                val req = Request.Builder().url(current).get().build()
                client.newCall(req).execute().use { resp ->
                    val location = resp.header("Location")
                    if (resp.code in 300..399 && !location.isNullOrBlank()) {
                        val resolvedUri = uri.resolve(location)
                        if (resolvedUri.scheme?.lowercase() != "https") return@withContext null
                        val resolvedHost = resolvedUri.host ?: return@withContext null
                        if (!isAllowedHost(resolvedHost)) return@withContext null
                        val resolved = resolvedUri.toString()
                        if (MapLinkParser.parse(resolved) is com.clusternav.core.destinations.MapLinkResult.Place) {
                            return@withContext resolved
                        }
                        current = resolved
                    } else {
                        return@withContext current
                    }
                }
            } catch (_: Exception) {
                return@withContext null
            }
        }
        null
    }
}
