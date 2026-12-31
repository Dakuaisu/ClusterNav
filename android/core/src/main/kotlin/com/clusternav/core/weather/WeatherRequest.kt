package com.clusternav.core.weather

import com.clusternav.core.destinations.Coordinate
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale

object WeatherRequest {
    private val HOST_REGEX = Regex("""(?:[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?\.)+[A-Za-z]{2,}""")

    /** Two decimals, about a kilometre: enough for a forecast or a place name. */
    fun rounded(coordinate: Coordinate): Coordinate {
        val lat = BigDecimal.valueOf(coordinate.latitude).setScale(2, RoundingMode.HALF_UP).toDouble()
        val lon = BigDecimal.valueOf(coordinate.longitude).setScale(2, RoundingMode.HALF_UP).toDouble()
        return Coordinate.of(lat, lon) ?: coordinate
    }

    /** A single request for all places; only rounded coordinates leave the phone. */
    fun url(host: String, samples: List<WeatherSample>): String? {
        if (samples.isEmpty() || !HOST_REGEX.matches(host)) return null
        fun fmt(value: Double): String = String.format(Locale.ROOT, "%.2f", roundHalfUp(value))
        val latitudes = samples.joinToString(",") { fmt(it.coordinate.latitude) }
        val longitudes = samples.joinToString(",") { fmt(it.coordinate.longitude) }
        return "https://$host/v1/forecast" +
            "?latitude=$latitudes" +
            "&longitude=$longitudes" +
            "&hourly=temperature_2m,precipitation_probability,precipitation,weather_code,wind_gusts_10m" +
            "&timeformat=unixtime" +
            "&forecast_days=2"
    }

    private fun roundHalfUp(value: Double): Double =
        BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).toDouble()
}
