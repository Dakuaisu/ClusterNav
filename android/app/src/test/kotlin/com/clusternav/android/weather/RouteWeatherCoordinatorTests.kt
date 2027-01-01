package com.clusternav.android.weather

import com.clusternav.android.voice.VoiceImportance
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.RideClock
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.Itinerary
import com.clusternav.core.session.RideDestination
import com.clusternav.core.weather.WeatherConditions
import com.clusternav.core.weather.WeatherForecast
import com.clusternav.core.weather.WeatherRequest
import com.clusternav.core.weather.WeatherSample
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class RouteWeatherCoordinatorTests {
    private class FakeClock(
        var mono: Duration = Duration.ZERO,
        var wallMs: Long = 1_704_067_200_000L
    ) : RideClock {
        override val now: MonotonicInstant get() = MonotonicInstant(mono)
        override val wallNowMs: Long get() = wallMs
    }

    private class FakeWeatherClient(
        var response: suspend (String, List<WeatherSample>) -> List<WeatherForecast>
    ) : WeatherClient {
        var calls = 0
        val received = mutableListOf<List<WeatherSample>>()

        override suspend fun forecast(host: String, samples: List<WeatherSample>): List<WeatherForecast> {
            calls += 1
            received.add(samples)
            return response(host, samples)
        }
    }

    private fun rainForecasts(samples: List<WeatherSample>): List<WeatherForecast> =
        samples.mapIndexed { idx, s ->
            WeatherForecast(
                sample = s,
                conditions = WeatherConditions(
                    temperatureCelsius = if (idx == 0) 20.0 else 12.0,
                    rainProbability = if (idx == 1) 80.0 else 10.0,
                    precipitationMillimetres = if (idx == 1) 2.5 else 0.0,
                    gustsKilometresPerHour = if (idx == 1) 42.0 else 15.0,
                    weatherCode = if (idx == 1) 95 else 0
                )
            )
        }

    private val start = Coordinate.of(28.6000, 77.2000)!!
    private val end = Coordinate.of(28.7000, 77.2000)!!
    private val itinerary = Itinerary(final = RideDestination(coordinate = end, label = "Hills", provenance = DestinationProvenance.MANUAL))

    @Test
    fun cacheReusesWithinTwentyMinutesAndSpeaksEachHazardOncePerRide() = runTest {
        val clock = FakeClock()
        val client = FakeWeatherClient { _, samples -> rainForecasts(samples) }
        val spoken = mutableListOf<Triple<String, String, VoiceImportance>>()
        val geocodeInputs = mutableListOf<Coordinate>()
        var onRoute = true
        val coordinator = RouteWeatherCoordinator(
            host = "api.open-meteo.com",
            client = client,
            clock = clock,
            scope = this,
            announce = { en, es, aboutRoute, importance, whileRelevant, didStart ->
                assertTrue(aboutRoute)
                assertEquals(onRoute, whileRelevant())
                spoken.add(Triple(en, es, importance))
                didStart()
                true
            }
        )
        coordinator.isOnRoute = { onRoute }
        coordinator.namePlace = { coord ->
            geocodeInputs.add(coord)
            "Ridge"
        }

        coordinator.update(listOf(start, end), 3_600.0, itinerary, null, null, riding = true)
        runCurrent()
        assertEquals(1, client.calls)
        assertEquals(3, coordinator.state.value.forecasts.size)
        assertEquals(1, spoken.size)
        assertEquals(VoiceImportance.ROUTINE, spoken[0].third)
        assertTrue(spoken[0].first.contains("Thunderstorms near Ridge."))
        assertTrue(spoken[0].first.contains("Strong wind gusts near Ridge."))
        assertTrue(spoken[0].first.contains("Rain near Ridge."))
        assertTrue(spoken[0].first.contains("Much colder weather near Ridge."))
        assertTrue(spoken[0].second.contains("Tormentas cerca de Ridge."))
        // Only rounded coordinates ever sent to reverse geocoding.
        assertTrue(geocodeInputs.all { it == WeatherRequest.rounded(it) })

        // Within 20 min and same rounded places: hits cache, does not re-fetch or re-speak.
        clock.mono += 5.minutes
        coordinator.pause()
        assertTrue(coordinator.state.value.forecasts.isEmpty())
        coordinator.update(listOf(start, end), 3_600.0, itinerary, null, null, riding = true)
        runCurrent()
        assertEquals(1, client.calls)
        assertEquals(1, spoken.size)

        // End clears cache & spoken set, so a new ride fetches and speaks again.
        coordinator.end()
        coordinator.update(listOf(start, end), 3_600.0, itinerary, null, null, riding = true)
        runCurrent()
        assertEquals(2, client.calls)
        assertEquals(2, spoken.size)
        coordinator.end()
    }

    @Test
    fun refreshTimerFiresAfterTwentyMinutesAndFailureMarksUnavailable() = runTest {
        val clock = FakeClock()
        val client = FakeWeatherClient { _, _ -> throw RuntimeException("offline") }
        var refreshed = 0
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val coordinator = RouteWeatherCoordinator(
            host = "api.open-meteo.com",
            client = client,
            clock = clock,
            scope = scope,
            announce = { _, _, _, _, _, _ -> false }
        )
        coordinator.onRefresh = { refreshed += 1 }
        coordinator.update(listOf(start, end), 3_600.0, itinerary, null, null, riding = true)
        scope.runCurrent()
        assertTrue(coordinator.state.value.isUnavailable)
        assertFalse(coordinator.state.value.isLoading)

        scope.advanceTimeBy(RouteWeatherCoordinator.INTERVAL_MS - 1)
        scope.runCurrent()
        assertEquals(0, refreshed)
        scope.advanceTimeBy(1)
        scope.runCurrent()
        assertEquals(1, refreshed)
        coordinator.end()
    }

    @Test
    fun openMeteoClientUsesNoCookiesRoundedUrlAndUserAgent() = runTest {
        MockWebServer().use { server ->
            val body = """{"hourly":{"time":[1704067200],"temperature_2m":[21],"precipitation_probability":[10],"precipitation":[0],"weather_code":[0],"wind_gusts_10m":[12]}}"""
            server.enqueue(MockResponse().setResponseCode(200).setBody(body))
            server.start()

            val sample = WeatherSample(Coordinate.of(28.6139, 77.2090)!!, 1_704_067_200_000L)
            val httpClient = OkHttpClient.Builder()
                .addInterceptor { chain ->
                    val req = chain.request()
                    assertEquals("WeatherClient/1.0", req.header("User-Agent"))
                    assertEquals("/v1/forecast", req.url.encodedPath)
                    assertEquals("28.61", req.url.queryParameter("latitude"))
                    assertEquals("77.21", req.url.queryParameter("longitude"))
                    val redirected = req.newBuilder()
                        .url(server.url(req.url.encodedPath + "?" + req.url.encodedQuery))
                        .build()
                    chain.proceed(redirected)
                }
                .build()
            val client = OpenMeteoWeatherClient(isConstrainedNetwork = { false }, client = httpClient)
            val result = client.forecast("api.open-meteo.com", listOf(sample))
            assertEquals(1, result.size)
            assertEquals(21.0, result[0].conditions.temperatureCelsius)

            // Constrained (Data Saver) rejects immediately without calling server.
            val constrained = OpenMeteoWeatherClient(isConstrainedNetwork = { true }, client = httpClient)
            val failed = runCatching { constrained.forecast("api.open-meteo.com", listOf(sample)) }.isFailure
            assertTrue(failed)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun essentialVoiceSkipsPlaceLookupAndSpokenHazardWhileKeepingForecasts() = runTest {
        val clock = FakeClock()
        val client = FakeWeatherClient { _, samples -> rainForecasts(samples) }
        var announceCalls = 0
        var geocodeCalls = 0
        val coordinator = RouteWeatherCoordinator(
            host = "api.open-meteo.com",
            client = client,
            clock = clock,
            scope = this,
            announce = { _, _, _, _, _, _ ->
                announceCalls += 1
                true
            }
        )
        coordinator.skipsSpokenHazards = { true }
        coordinator.namePlace = {
            geocodeCalls += 1
            "Ridge"
        }
        coordinator.update(listOf(start, end), 3_600.0, itinerary, null, null, riding = true)
        runCurrent()
        assertEquals(3, coordinator.state.value.forecasts.size)
        assertEquals("Essential voice must skip reverse geocode lookup for spoken weather", 0, geocodeCalls)
        assertEquals("Essential voice must skip spoken weather alerts", 0, announceCalls)
    }
}
