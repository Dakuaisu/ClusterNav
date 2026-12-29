package com.clusternav.android.places

import com.clusternav.core.destinations.MapLinkParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.util.concurrent.TimeUnit

class ShortLinkExpander {
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .cookieJar(CookieJar.NO_COOKIES)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    suspend fun expand(url: String, maxHops: Int = 5): String? = withContext(Dispatchers.IO) {
        var current = url
        repeat(maxHops) {
            val uri = try {
                URI(current)
            } catch (_: Exception) {
                return@withContext null
            }
            val host = uri.host ?: return@withContext null
            val allowed = MapLinkParser.isShortLinkHost(host) ||
                MapLinkParser.isGoogleHost(host) ||
                MapLinkParser.isAppleMapsHost(host)
            if (!allowed || uri.scheme?.lowercase() != "https") return@withContext null
            try {
                val req = Request.Builder().url(current).get().build()
                client.newCall(req).execute().use { resp ->
                    val location = resp.header("Location")
                    if (resp.code in 300..399 && !location.isNullOrBlank()) {
                        val resolved = uri.resolve(location).toString()
                        val resolvedHost = URI(resolved).host ?: return@withContext null
                        if (MapLinkParser.isGoogleHost(resolvedHost) || MapLinkParser.isAppleMapsHost(resolvedHost)) {
                            return@withContext resolved
                        }
                        if (!MapLinkParser.isShortLinkHost(resolvedHost)) return@withContext null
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
