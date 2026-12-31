package com.clusternav.core.weather

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.abs

data class WeatherConditions(
    val temperatureCelsius: Double?,
    val rainProbability: Double?,
    val precipitationMillimetres: Double?,
    val gustsKilometresPerHour: Double?,
    val weatherCode: Int?
)

data class WeatherForecast(
    val sample: WeatherSample,
    val conditions: WeatherConditions
)

enum class WeatherHazard {
    THUNDERSTORM,
    GUSTS,
    RAIN,
    COLDER;

    companion object {
        private val THUNDERSTORM_CODES = setOf(95, 96, 97, 99)

        /** A high probability or at least 1 mm of rain in the hour is worth a warning. */
        fun at(weather: WeatherConditions, startTemperature: Double?): List<WeatherHazard> = buildList {
            if (weather.weatherCode != null && weather.weatherCode in THUNDERSTORM_CODES) add(THUNDERSTORM)
            if (weather.gustsKilometresPerHour != null && weather.gustsKilometresPerHour > 35.0) add(GUSTS)
            if ((weather.rainProbability ?: 0.0) >= 60.0 || (weather.precipitationMillimetres ?: 0.0) >= 1.0) {
                add(RAIN)
            }
            if (startTemperature != null &&
                weather.temperatureCelsius != null &&
                startTemperature - weather.temperatureCelsius > 6.0
            ) {
                add(COLDER)
            }
        }
    }
}

object WeatherForecastDecoder {
    class MalformedException : Exception("Malformed weather forecast response")

    private val json = Json { ignoreUnknownKeys = true }

    fun decode(data: ByteArray, samples: List<WeatherSample>): List<WeatherForecast> =
        decode(data.toString(Charsets.UTF_8), samples)

    /** Values outside the returned time window are omitted, not treated as the last forecast. */
    fun decode(raw: String, samples: List<WeatherSample>): List<WeatherForecast> {
        val root = try {
            json.parseToJsonElement(raw)
        } catch (_: Exception) {
            throw MalformedException()
        }
        val locations: List<JsonObject> = when (root) {
            is JsonArray -> root.map { it as? JsonObject ?: throw MalformedException() }
            is JsonObject -> listOf(root)
            else -> throw MalformedException()
        }
        if (locations.size != samples.size) throw MalformedException()

        val forecasts = mutableListOf<WeatherForecast>()
        for ((location, sample) in locations.zip(samples)) {
            val hourly = location["hourly"] as? JsonObject ?: throw MalformedException()
            val times = parseDoubleArray(hourly["time"])
            val count = times.size
            if (count == 0) throw MalformedException()
            if (times.any { !it.isFinite() }) throw MalformedException()
            for (i in 1 until count) {
                if (times[i - 1] >= times[i]) throw MalformedException()
            }

            val temperatures = parseNullableDoubleArray(hourly["temperature_2m"], count)
            val probabilities = parseNullableDoubleArray(hourly["precipitation_probability"], count)
            val precipitations = parseNullableDoubleArray(hourly["precipitation"], count)
            val gusts = parseNullableDoubleArray(hourly["wind_gusts_10m"], count)
            val codes = parseNullableIntArray(hourly["weather_code"], count)

            if (temperatures.any { it != null && (!it.isFinite() || it < -100.0 || it > 70.0) }) {
                throw MalformedException()
            }
            if (probabilities.any { it != null && (!it.isFinite() || it < 0.0 || it > 100.0) }) {
                throw MalformedException()
            }
            if (precipitations.any { it != null && (!it.isFinite() || it < 0.0) }) {
                throw MalformedException()
            }
            if (gusts.any { it != null && (!it.isFinite() || it < 0.0) }) {
                throw MalformedException()
            }
            if (codes.any { it != null && it !in 0..99 }) {
                throw MalformedException()
            }

            val arrivalSec = sample.arrivalMs.toDouble() / 1_000.0
            if (!arrivalSec.isFinite()) continue
            val first = times.first()
            val last = times.last()
            if (arrivalSec < first - 1_800.0 || arrivalSec > last + 1_800.0) continue

            val index = times.indices.minByOrNull { abs(times[it] - arrivalSec) } ?: continue
            forecasts.add(
                WeatherForecast(
                    sample = sample,
                    conditions = WeatherConditions(
                        temperatureCelsius = temperatures[index],
                        rainProbability = probabilities[index],
                        precipitationMillimetres = precipitations[index],
                        gustsKilometresPerHour = gusts[index],
                        weatherCode = codes[index]
                    )
                )
            )
        }
        return forecasts
    }

    private fun parseDoubleArray(element: JsonElement?): List<Double> {
        val array = element as? JsonArray ?: throw MalformedException()
        return array.map { item ->
            val prim = item as? JsonPrimitive ?: throw MalformedException()
            if (prim.isString) throw MalformedException()
            prim.doubleOrNull ?: throw MalformedException()
        }
    }

    private fun parseNullableDoubleArray(element: JsonElement?, expectedSize: Int): List<Double?> {
        val array = element as? JsonArray ?: throw MalformedException()
        if (array.size != expectedSize) throw MalformedException()
        return array.map { item ->
            if (item is JsonNull) {
                null
            } else {
                val prim = item as? JsonPrimitive ?: throw MalformedException()
                if (prim.isString) throw MalformedException()
                prim.doubleOrNull ?: throw MalformedException()
            }
        }
    }

    private fun parseNullableIntArray(element: JsonElement?, expectedSize: Int): List<Int?> {
        val array = element as? JsonArray ?: throw MalformedException()
        if (array.size != expectedSize) throw MalformedException()
        return array.map { item ->
            if (item is JsonNull) {
                null
            } else {
                val prim = item as? JsonPrimitive ?: throw MalformedException()
                if (prim.isString) throw MalformedException()
                val text = prim.content
                text.toIntOrNull() ?: throw MalformedException()
            }
        }
    }
}
