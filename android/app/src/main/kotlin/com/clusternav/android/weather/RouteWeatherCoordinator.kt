package com.clusternav.android.weather

import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.android.voice.VoiceImportance
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.RideClock
import com.clusternav.core.routing.ElevationProfile
import com.clusternav.core.routing.RouteLine
import com.clusternav.core.session.Itinerary
import com.clusternav.core.weather.WeatherForecast
import com.clusternav.core.weather.WeatherHazard
import com.clusternav.core.weather.WeatherRequest
import com.clusternav.core.weather.WeatherSample
import com.clusternav.core.weather.WeatherSampler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.round
import kotlin.time.Duration.Companion.milliseconds

data class RouteWeatherState(
    val forecasts: List<WeatherForecast> = emptyList(),
    val isLoading: Boolean = false,
    val isUnavailable: Boolean = false
)

class RouteWeatherCoordinator(
    private val host: String?,
    private val client: WeatherClient?,
    private val clock: RideClock,
    private val scope: CoroutineScope,
    private val announce: (
        english: String,
        spanish: String,
        aboutRoute: Boolean,
        importance: VoiceImportance,
        whileRelevant: () -> Boolean,
        didStart: () -> Unit
    ) -> Boolean
) {
    constructor(
        host: String?,
        client: WeatherClient?,
        clock: RideClock,
        scope: CoroutineScope,
        voice: AndroidVoiceGuide
    ) : this(
        host = host,
        client = client,
        clock = clock,
        scope = scope,
        announce = { en, es, aboutRoute, importance, whileRelevant, didStart ->
            voice.announce(
                english = en,
                spanish = es,
                aboutRoute = aboutRoute,
                importance = importance,
                whileRelevant = whileRelevant,
                didStart = didStart
            )
        }
    )

    private data class Cache(
        val samples: List<WeatherSample>,
        val forecasts: List<WeatherForecast>,
        val fetchedAt: MonotonicInstant
    )

    private val _state = MutableStateFlow(RouteWeatherState())
    val state: StateFlow<RouteWeatherState> = _state.asStateFlow()

    var onRefresh: (() -> Unit)? = null
    /** What lies ahead on a route says nothing to a rider who has left it. */
    var isOnRoute: () -> Boolean = { true }
    var skipsSpokenHazards: () -> Boolean = { false }
    var namePlace: suspend (Coordinate) -> String? = { null }

    val isAvailable: Boolean
        get() = !host.isNullOrBlank() && client != null

    private var cache: Cache? = null
    private var requestJob: Job? = null
    private var announcementJob: Job? = null
    private var requestedSamples: List<WeatherSample>? = null
    private var requestId: UUID = UUID.randomUUID()
    private var refreshJob: Job? = null
    @Volatile
    private var cooldownUntil: MonotonicInstant? = null
    @Volatile
    private var riding: Boolean = false
    private val spoken: MutableSet<WeatherHazard> = java.util.Collections.synchronizedSet(mutableSetOf())

    fun update(
        points: List<Coordinate>,
        seconds: Double,
        itinerary: Itinerary,
        elevation: ElevationProfile?,
        elevationLine: RouteLine?,
        riding: Boolean
    ) {
        val activeHost = host?.takeIf { it.isNotBlank() }
        val activeClient = client
        if (activeHost == null || activeClient == null || points.size < 2 || !seconds.isFinite() || seconds < 0.0) {
            pause()
            return
        }
        val path = points.toMutableList()
        var extraSeconds = 0.0
        if (itinerary.stops.isNotEmpty()) {
            val tail = itinerary.stops.drop(1).map { it.coordinate } + itinerary.final.coordinate
            for (place in tail) {
                val last = path.lastOrNull() ?: continue
                val gap = last.distanceTo(place)
                if (gap <= 1.0) continue
                extraSeconds += gap * 1.3 / (40.0 / 3.6)
                path.add(place)
            }
        }
        val line = RouteLine.of(path, seconds = seconds + extraSeconds)
        if (line == null) {
            pause()
            return
        }
        val samples = WeatherSampler.samples(
            along = line,
            departingMs = clock.wallNowMs,
            stops = itinerary.stops.map { it.coordinate },
            elevation = elevation,
            elevationLine = elevationLine
        )
        if (samples.isEmpty()) {
            pause()
            return
        }
        this.riding = riding
        scheduleRefresh()

        val cached = cache
        if (cached != null) {
            val age = clock.now - cached.fetchedAt
            if (age >= kotlin.time.Duration.ZERO && age < INTERVAL && samePlaces(cached.samples, samples)) {
                cancelRequest()
                val mapped = cached.forecasts.mapNotNull { fc ->
                    val idx = cached.samples.indexOf(fc.sample)
                    if (idx >= 0) WeatherForecast(samples[idx], fc.conditions) else null
                }
                _state.value = RouteWeatherState(forecasts = mapped, isLoading = false, isUnavailable = false)
                announceHazards()
                return
            }
        }
        val until = cooldownUntil
        if (until != null && clock.now < until) {
            _state.value = RouteWeatherState(forecasts = emptyList(), isLoading = false, isUnavailable = true)
            return
        }
        val pending = requestedSamples
        if (pending != null && samePlaces(pending, samples)) return

        cancelRequest()
        _state.value = RouteWeatherState(forecasts = emptyList(), isLoading = true, isUnavailable = false)
        requestedSamples = samples
        val id = requestId
        requestJob = scope.launch {
            val result = try {
                activeClient.forecast(activeHost, samples)
            } catch (e: CancellationException) {
                throw e
            } catch (e: OpenMeteoWeatherClient.Problem.BadResponse) {
                if (e.code == 429) {
                    cooldownUntil = clock.now + RATE_LIMIT_COOLDOWN
                }
                null
            } catch (_: Exception) {
                null
            }
            if (requestId != id) return@launch
            requestJob = null
            requestedSamples = null
            if (result.isNullOrEmpty()) {
                _state.value = RouteWeatherState(forecasts = emptyList(), isLoading = false, isUnavailable = true)
                return@launch
            }
            cache = Cache(samples = samples, forecasts = result, fetchedAt = clock.now)
            _state.value = RouteWeatherState(forecasts = result, isLoading = false, isUnavailable = false)
            announceHazards()
        }
    }

    fun pause() {
        refreshJob?.cancel()
        refreshJob = null
        riding = false
        cancelRequest()
        _state.value = RouteWeatherState(forecasts = emptyList(), isLoading = false, isUnavailable = false)
    }

    fun end() {
        pause()
        cache = null
        spoken.clear()
    }

    private fun scheduleRefresh() {
        if (!riding) {
            refreshJob?.cancel()
            refreshJob = null
            return
        }
        if (refreshJob?.isActive == true) return
        refreshJob = scope.launch {
            delay(INTERVAL_MS)
            refreshJob = null
            onRefresh?.invoke()
        }
    }

    private fun cancelRequest() {
        requestId = UUID.randomUUID()
        requestJob?.cancel()
        requestJob = null
        announcementJob?.cancel()
        announcementJob = null
        requestedSamples = null
    }

    private fun announceHazards() {
        val current = _state.value.forecasts
        if (!riding || announcementJob != null || current.isEmpty() || skipsSpokenHazards()) return
        val firstTemp = current.first().conditions.temperatureCelsius
        val seen = synchronized(spoken) { spoken.toMutableSet() }
        val news = mutableListOf<Pair<WeatherHazard, Coordinate>>()
        for (fc in current) {
            for (hazard in WeatherHazard.at(fc.conditions, startTemperature = firstTemp)) {
                if (seen.add(hazard)) {
                    news.add(hazard to fc.sample.coordinate)
                }
            }
        }
        if (news.isEmpty()) return
        val id = requestId
        lateinit var myJob: Job
        myJob = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                val names = mutableMapOf<Coordinate, String>()
                for ((_, coord) in news) {
                    if (coord !in names) {
                        val found = try {
                            namePlace(WeatherRequest.rounded(coord))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                        names[coord] = found.orEmpty()
                        if (requestId != id || !riding) return@launch
                    }
                }
                val lines = news.map { (hazard, coord) -> lineFor(hazard, names[coord].orEmpty()) }
                if (requestId != id || !riding) return@launch
                if (announcementJob === myJob) announcementJob = null
                val hazards = news.map { it.first }
                val _ignored = announce(
                    lines.joinToString(" ") { it.first },
                    lines.joinToString(" ") { it.second },
                    true,
                    VoiceImportance.ROUTINE,
                    { riding && isOnRoute() },
                    { spoken.addAll(hazards) }
                )
            } finally {
                if (announcementJob === myJob) announcementJob = null
            }
        }
        announcementJob = myJob
        myJob.start()
    }

    companion object {
        const val INTERVAL_MS = 1_200_000L
        val INTERVAL = INTERVAL_MS.milliseconds
        val RATE_LIMIT_COOLDOWN = 600_000L.milliseconds

        internal fun samePlaces(a: List<WeatherSample>, b: List<WeatherSample>): Boolean =
            a.size == b.size && a.zip(b).all { (first, second) ->
                first.coordinate.distanceTo(second.coordinate) < 2_000.0 &&
                    round(first.arrivalMs.toDouble() / 3_600_000.0) ==
                    round(second.arrivalMs.toDouble() / 3_600_000.0)
            }

        internal fun lineFor(hazard: WeatherHazard, place: String): Pair<String, String> {
            val (english, spanish) = when (hazard) {
                WeatherHazard.THUNDERSTORM -> "Thunderstorms" to "Tormentas"
                WeatherHazard.GUSTS -> "Strong wind gusts" to "Ráfagas fuertes de viento"
                WeatherHazard.RAIN -> "Rain" to "Lluvia"
                WeatherHazard.COLDER -> "Much colder weather" to "Mucho más frío"
            }
            return if (place.isBlank()) {
                "$english on the route ahead." to "$spanish en la ruta más adelante."
            } else {
                "$english near $place." to "$spanish cerca de $place."
            }
        }
    }
}
