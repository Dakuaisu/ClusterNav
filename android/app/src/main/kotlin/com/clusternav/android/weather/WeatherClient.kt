package com.clusternav.android.weather

import android.content.Context
import android.net.ConnectivityManager
import com.clusternav.core.weather.WeatherForecast
import com.clusternav.core.weather.WeatherForecastDecoder
import com.clusternav.core.weather.WeatherRequest
import com.clusternav.core.weather.WeatherSample
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

interface WeatherClient {
    suspend fun forecast(host: String, samples: List<WeatherSample>): List<WeatherForecast>
}

class OpenMeteoWeatherClient(
    private val isConstrainedNetwork: () -> Boolean,
    private val client: OkHttpClient = defaultClient()
) : WeatherClient {
    sealed class Problem(message: String) : IOException(message) {
        class InvalidRequest : Problem("Invalid weather request")
        class ConstrainedNetwork : Problem("Background data restricted")
        class BadResponse(val code: Int) : Problem("Weather HTTP $code")
    }

    override suspend fun forecast(host: String, samples: List<WeatherSample>): List<WeatherForecast> {
        if (isConstrainedNetwork()) throw Problem.ConstrainedNetwork()
        val url = WeatherRequest.url(host, samples) ?: throw Problem.InvalidRequest()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "WeatherClient/1.0")
            .get()
            .build()
        val body = execute(request)
        return withContext(Dispatchers.Default) {
            WeatherForecastDecoder.decode(body, samples)
        }
    }

    private suspend fun execute(request: Request): ByteArray = suspendCancellableCoroutine { cont ->
        val call = client.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { res ->
                    if (!res.isSuccessful) {
                        if (cont.isActive) cont.resumeWithException(Problem.BadResponse(res.code))
                        return
                    }
                    val bytes = res.body.bytes()
                    if (cont.isActive) cont.resume(bytes)
                }
            }
        })
    }

    companion object {
        fun forContext(context: Context): OpenMeteoWeatherClient = OpenMeteoWeatherClient(
            isConstrainedNetwork = { isDataSaverEnabled(context) }
        )

        fun isDataSaverEnabled(context: Context): Boolean {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            return cm.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .cache(null)
            .cookieJar(CookieJar.NO_COOKIES)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()
    }
}
