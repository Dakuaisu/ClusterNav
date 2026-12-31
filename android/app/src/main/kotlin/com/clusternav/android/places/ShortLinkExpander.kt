package com.clusternav.android.places

import com.clusternav.core.destinations.MapLinkParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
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
            val httpUrl = current.toHttpUrlOrNull() ?: return@withContext null
            if (!httpUrl.isHttps || !isAllowedHost(httpUrl.host)) return@withContext null
            try {
                val req = Request.Builder().url(httpUrl).get().build()
                client.newCall(req).execute().use { resp ->
                    val location = resp.header("Location")
                    if (resp.code in 300..399 && !location.isNullOrBlank()) {
                        val resolvedUrl = httpUrl.resolve(location) ?: return@withContext null
                        if (!resolvedUrl.isHttps || !isAllowedHost(resolvedUrl.host)) return@withContext null
                        val resolved = resolvedUrl.toString()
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
