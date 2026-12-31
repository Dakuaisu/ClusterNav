package com.clusternav.core.weather

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.routing.ElevationProfile
import com.clusternav.core.routing.RouteLine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.File
import java.net.URI
import kotlin.math.abs

class WeatherTests {
    private val departureMs = 1_704_067_200_000L

    private fun at(lat: Double, metresEast: Double): Coordinate {
        // Approximate 1 deg longitude at equator ~ 111319.4908 m
        val cosLat = kotlin.math.cos(Math.toRadians(lat))
        val dLon = metresEast / (111_319.49079327358 * cosLat)
        return Coordinate.of(lat, dLon)!!
    }

    @Test
    fun samplesIncludeEndsMidpointStopsAndArrivalTimes() {
        val start = at(0.0, 0.0)
        val end = at(0.0, 10_000.0)
        val line = RouteLine.of(listOf(start, end), seconds = 3_600.0)!!
        val samples = WeatherSampler.samples(
            along = line,
            departingMs = departureMs,
            stops = listOf(at(0.0, 8_000.0), at(0.0, 2_000.0))
        )
        assertEquals(5, samples.size)
        assertEquals(start, samples.first().coordinate)
        assertEquals(end, samples.last().coordinate)
        val seconds = samples.map { Math.round((it.arrivalMs - departureMs) / 1000.0).toInt() }
        assertEquals(listOf(0, 720, 1_800, 2_880, 3_600), seconds)
        assertEquals(3, WeatherSampler.samples(line, departureMs).size)
        val many = (1..5).map { at(0.0, it * 1_000.0) }
        assertEquals(5, WeatherSampler.samples(line, departureMs, stops = many).size)
    }

    @Test
    fun savedRouteSamplesItsHighestInteriorPoint() {
        val line = RouteLine.of(listOf(at(0.0, 0.0), at(0.0, 9_000.0)), seconds = 900.0)!!
        val elevation = ElevationProfile(ascent = 200.0, descent = 100.0, samples = listOf(0.0, 100.0, 200.0, 50.0))
        val samples = WeatherSampler.samples(line, departureMs, elevation = elevation)
        assertEquals(3, samples.size)
        assertTrue(abs((samples[1].arrivalMs - departureMs) / 1000.0 - 600.0) < 0.05)
    }

    @Test
    fun coincidentStopsDoNotRepeatForecastLocations() {
        val line = RouteLine.of(listOf(at(0.0, 0.0), at(0.0, 10_000.0)), seconds = 3_600.0)!!
        val stops = listOf(at(0.0, 2_000.0), at(0.0, 2_000.0), at(0.0, 5_000.0), at(0.0, 10_000.0))
        val samples = WeatherSampler.samples(line, departureMs, stops = stops)
        assertEquals(4, samples.size)
        for (i in samples.indices) {
            for (j in i + 1 until samples.size) {
                assertTrue(samples[i].coordinate.distanceTo(samples[j].coordinate) > 50.0)
            }
        }
    }

    @Test
    fun savedRoutePeakStaysAtSamePlaceWithApproachOrPartialRide() {
        val saved = RouteLine.of(listOf(at(0.0, 0.0), at(0.0, 9_000.0)), seconds = 900.0)!!
        val elevation = ElevationProfile(ascent = 200.0, descent = 100.0, samples = listOf(0.0, 100.0, 200.0, 50.0))
        val approach = RouteLine.of(listOf(at(0.0, -6_000.0), at(0.0, 0.0), at(0.0, 9_000.0)), seconds = 1_500.0)!!
        val samples = WeatherSampler.samples(approach, departureMs, elevation = elevation, elevationLine = saved)
        assertTrue(samples[1].coordinate.distanceTo(at(0.0, 6_000.0)) < 2.0)
        assertTrue(abs((samples[1].arrivalMs - departureMs) / 1000.0 - 1_200.0) < 1.0)
        val afterPeak = RouteLine.of(listOf(at(0.0, 7_000.0), at(0.0, 9_000.0)), seconds = 200.0)!!
        val remaining = WeatherSampler.samples(afterPeak, departureMs, elevation = elevation, elevationLine = saved)
        assertTrue(remaining[1].coordinate.distanceTo(at(0.0, 8_000.0)) < 2.0)
    }

    @Test
    fun requestRoundsCoordinatesAndAsksForOneTwoDayForecast() {
        val samples = listOf(
            WeatherSample(Coordinate.of(12.3456, -77.5946)!!, departureMs),
            WeatherSample(Coordinate.of(-1.234, 3.456)!!, departureMs)
        )
        val url = WeatherRequest.url("api.open-meteo.com", samples)
        assertNotNull(url)
        val uri = URI(url!!)
        val query = uri.rawQuery.split("&").associate {
            val parts = it.split("=", limit = 2)
            parts[0] to (parts.getOrNull(1) ?: "")
        }
        assertEquals("https", uri.scheme)
        assertEquals("api.open-meteo.com", uri.host)
        assertEquals("/v1/forecast", uri.path)
        assertEquals("12.35,-1.23", query["latitude"])
        assertEquals("-77.59,3.46", query["longitude"])
        assertEquals("temperature_2m,precipitation_probability,precipitation,weather_code,wind_gusts_10m", query["hourly"])
        assertEquals("unixtime", query["timeformat"])
        assertEquals("2", query["forecast_days"])
        assertNull(query["models"])
        assertNull(WeatherRequest.url("https://api.open-meteo.com", samples))
        assertNull(WeatherRequest.url("", samples))
        assertNull(WeatherRequest.url("api.open-meteo.com", emptyList()))
    }

    @Test
    fun fixtureUsesClosestHourAndKeepsMissingValuesUnknown() {
        val dir = System.getProperty("rideCoreResourcesDir")
        val file = File(dir, "weather-forecast.json")
        val data = file.readBytes()
        val samples = (0 until 3).map {
            WeatherSample(at(0.0, it * 1_000.0), departureMs + it * 3_600_000L)
        }
        val forecasts = WeatherForecastDecoder.decode(data, samples)
        assertEquals(3, forecasts.size)
        assertEquals(20.0, forecasts[0].conditions.temperatureCelsius)
        assertEquals(95, forecasts[1].conditions.weatherCode)
        assertEquals(36.0, forecasts[1].conditions.gustsKilometresPerHour)
        assertNull(forecasts[2].conditions.rainProbability)
        assertEquals(10.0, forecasts[2].conditions.temperatureCelsius)

        val outside = samples.map { WeatherSample(it.coordinate, departureMs + 86_400_000L) }
        assertTrue(WeatherForecastDecoder.decode(data, outside).isEmpty())
        assertThrows<WeatherForecastDecoder.MalformedException> {
            WeatherForecastDecoder.decode(data, listOf(samples[0]))
        }
    }

    @Test
    fun malformedHourlyArraysAreRejected() {
        val bad = """{"hourly":{"time":[1,2],"temperature_2m":[20],"precipitation_probability":[0,0],"precipitation":[0,0],"weather_code":[0,0],"wind_gusts_10m":[0,0]}}"""
        val sample = WeatherSample(at(0.0, 0.0), departureMs)
        assertThrows<WeatherForecastDecoder.MalformedException> {
            WeatherForecastDecoder.decode(bad, listOf(sample))
        }
    }

    @Test
    fun hazardBoundariesAndThunderstormCodes() {
        fun w(t: Double?, p: Double?, r: Double?, g: Double?, c: Int?) =
            WeatherConditions(t, p, r, g, c)

        assertTrue(WeatherHazard.at(w(14.0, 59.0, 0.9, 35.0, 98), startTemperature = 20.0).isEmpty())
        assertEquals(
            listOf(WeatherHazard.THUNDERSTORM, WeatherHazard.GUSTS, WeatherHazard.RAIN, WeatherHazard.COLDER),
            WeatherHazard.at(w(13.9, 60.0, 0.0, 35.1, 95), startTemperature = 20.0)
        )
        assertEquals(listOf(WeatherHazard.RAIN), WeatherHazard.at(w(null, null, 1.0, null, null), startTemperature = null))
        for (code in listOf(95, 96, 97, 99)) {
            assertEquals(
                listOf(WeatherHazard.THUNDERSTORM),
                WeatherHazard.at(w(null, null, null, null, code), startTemperature = null)
            )
        }
    }
}
