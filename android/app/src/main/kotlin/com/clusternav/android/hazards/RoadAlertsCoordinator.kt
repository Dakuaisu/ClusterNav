package com.clusternav.android.hazards

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.content.edit
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.android.voice.VoiceImportance
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.RideClock
import com.clusternav.core.guidance.FixRequirement
import com.clusternav.core.guidance.LocationAdmission
import com.clusternav.core.guidance.LocationSample
import com.clusternav.core.guidance.SpeechLanguage
import com.clusternav.core.guidance.VoicePromptPlanner
import com.clusternav.core.hazards.RoadAlertPlanner
import com.clusternav.core.routing.RouteLine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

data class RoadWarning(
    val id: Long,
    val kind: RoadHazardKind,
    val text: String,
    val token: UUID
)

class RoadAlertsCoordinator(
    private val prefs: SharedPreferences,
    private val clock: RideClock,
    private val scope: CoroutineScope,
    private val query: suspend (Coordinate, HazardBounds) -> List<HazardRecord>,
    private val announce: (
        english: String,
        spanish: String,
        validUntil: MonotonicInstant,
        whileRelevant: () -> Boolean,
        didStart: () -> Unit
    ) -> Boolean,
    private val onHaptic: () -> Unit = {},
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    constructor(
        context: Context,
        store: HazardPackStore,
        prefs: SharedPreferences,
        clock: RideClock,
        scope: CoroutineScope,
        voice: AndroidVoiceGuide
    ) : this(
        prefs = prefs,
        clock = clock,
        scope = scope,
        query = { point, bounds -> store.hazardsNear(point, bounds) },
        announce = { en, es, validUntil, whileRelevant, didStart ->
            voice.announce(
                english = en,
                spanish = es,
                aboutRoute = false,
                importance = VoiceImportance.ESSENTIAL,
                validUntil = validUntil,
                whileRelevant = whileRelevant,
                didStart = didStart
            )
        },
        onHaptic = { vibrateWarning(context) }
    )

    private val _speedBreakers = MutableStateFlow(prefs.getBoolean(KEY_BREAKERS, true))
    val speedBreakers: StateFlow<Boolean> = _speedBreakers.asStateFlow()

    private val _speedCameras = MutableStateFlow(prefs.getBoolean(KEY_CAMERAS, false))
    val speedCameras: StateFlow<Boolean> = _speedCameras.asStateFlow()

    private val _current = MutableStateFlow<RoadWarning?>(null)
    val current: StateFlow<RoadWarning?> = _current.asStateFlow()

    var hapticCount: Int = 0
        private set

    private var planner = RoadAlertPlanner<Long>(leastLead = 150.0)
    private var candidates = emptyList<HazardRecord>()
    private val pending = mutableListOf<HazardRecord>()
    @Volatile
    private var currentRecords = emptyList<HazardRecord>()
    private var centre: Coordinate? = null
    @Volatile
    private var latest: Pair<LocationSample, Pair<RouteLine, Double>?>? = null
    private var loadJob: Job? = null
    private var expiryJob: Job? = null
    private var generation = 0
    @Volatile
    private var lastSpoken: MonotonicInstant? = null

    fun setSpeedBreakers(enabled: Boolean) {
        _speedBreakers.value = enabled
        prefs.edit { putBoolean(KEY_BREAKERS, enabled) }
        clearDisabledWarning()
    }

    fun setSpeedCameras(enabled: Boolean) {
        _speedCameras.value = enabled
        prefs.edit { putBoolean(KEY_CAMERAS, enabled) }
        clearDisabledWarning()
    }

    fun moved(sample: LocationSample, route: Pair<RouteLine, Double>?) {
        if (!isCurrent(sample)) {
            latest = null
            dismiss()
            return
        }
        latest = sample to route
        val active = _current.value
        val canJudge = (sample.cleanSpeed ?: 0.0) >= 3.0 && sample.travelCourse != null
        if (active != null && canJudge && currentRecords.none { rec ->
                candidates.any { it.id == rec.id } && isAhead(rec, sample, route)
            }
        ) {
            dismiss()
        }
        evaluate(sample, route)
        val prevCentre = centre
        if (loadJob == null && (prevCentre == null || prevCentre.distanceTo(sample.coordinate) >= REFRESH_DISTANCE_METRES)) {
            load(sample.coordinate)
        }
    }

    fun invalidate() {
        generation += 1
        loadJob?.cancel()
        loadJob = null
        centre = null
        candidates = emptyList()
        pending.clear()
        planner = RoadAlertPlanner(leastLead = 150.0)
        dismiss()
        latest?.let { (sample, route) -> moved(sample, route) }
    }

    fun stop() {
        generation += 1
        loadJob?.cancel()
        loadJob = null
        centre = null
        candidates = emptyList()
        pending.clear()
        latest = null
        planner = RoadAlertPlanner(leastLead = 150.0)
        dismiss()
    }

    private fun load(point: Coordinate) {
        val bounds = boxAround(point) ?: return
        generation += 1
        val requestGen = generation
        loadJob = scope.launch {
            val result = try {
                withContext(ioDispatcher) { query(point, bounds) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
            if (generation != requestGen) return@launch
            loadJob = null
            centre = point
            candidates = result
            latest?.let { (sample, route) -> moved(sample, route) }
        }
    }

    private fun evaluate(sample: LocationSample, route: Pair<RouteLine, Double>?) {
        val travel = sample.copy(course = sample.travelCourse)
        val enabled = candidates.filter { allows(it.kind) }
        val options = enabled.map {
            RoadAlertPlanner.Candidate(id = it.id, at = it.at, bearing = it.bearing, oneway = it.oneway)
        }
        for (alert in planner.check(options, travel, route)) {
            val record = enabled.firstOrNull { it.id == alert.id } ?: continue
            if (pending.none { it.id == record.id }) {
                pending.add(record)
            }
        }
        val canJudgeDirection = (travel.speed ?: 0.0) >= 3.0 && travel.travelCourse != null
        pending.removeAll { rec ->
            travel.coordinate.distanceTo(rec.at) > 1_000.0 ||
                (canJudgeDirection && !isAhead(rec, travel, route))
        }
        if (_current.value != null) return

        val check = RoadAlertPlanner<Long>(leastLead = 150.0)
        val waiting = pending.filter { allows(it.kind) }.map {
            RoadAlertPlanner.Candidate(id = it.id, at = it.at, bearing = it.bearing, oneway = it.oneway)
        }
        val found = check.check(waiting, travel, route).sortedBy { it.metres }
        val first = found.firstOrNull() ?: return
        val record = pending.firstOrNull { it.id == first.id } ?: return

        val breakerIds = found.mapNotNull { alert ->
            pending.firstOrNull { it.id == alert.id && (it.kind == RoadHazardKind.BUMP || it.kind == RoadHazardKind.HUMP) }?.id
        }.toSet()
        val grouped = record.kind == RoadHazardKind.BUMP || record.kind == RoadHazardKind.HUMP
        val selected = if (grouped) pending.filter { it.id in breakerIds } else listOf(record)
        val selectedIds = selected.map { it.id }.toSet()
        val distance = found.filter { it.id in selectedIds }.maxOfOrNull { it.metres } ?: first.metres
        if (grouped) {
            pending.removeAll { it.id in breakerIds }
        } else {
            pending.removeAll { it.id == record.id }
        }

        val (en, es) = lineFor(record.kind, first.metres, plural = breakerIds.size > 1)
        val token = UUID.randomUUID()
        val lifetimeMs = min(10_000.0, max(2_000.0, distance.toDouble() / max(travel.speed ?: 3.0, 3.0) * 1_000.0)).toLong()
        currentRecords = selected
        _current.value = RoadWarning(id = record.id, kind = record.kind, text = en, token = token)
        hapticCount += 1
        onHaptic()
        expiryJob?.cancel()
        expiryJob = scope.launch {
            delay(lifetimeMs)
            if (_current.value?.token != token) return@launch
            dismiss()
            latest?.let { (latestSample, latestRoute) ->
                if (isCurrent(latestSample)) evaluate(latestSample, latestRoute)
            }
        }
        if (!maySpeak()) return
        val validUntil = MonotonicInstant(clock.now.offset + lifetimeMs.milliseconds)
        val _ignored = announce(
            en,
            es,
            validUntil,
            {
                val latestPair = latest ?: return@announce false
                val latestSample = latestPair.first
                val canJudge = (latestSample.cleanSpeed ?: 0.0) >= 3.0 && latestSample.travelCourse != null
                _current.value?.token == token &&
                    allows(record.kind) &&
                    isCurrent(latestSample) &&
                    (!canJudge || currentRecords.any { isAhead(it, latestSample, latestPair.second) }) &&
                    maySpeak()
            },
            { lastSpoken = clock.now }
        )
    }

    private fun maySpeak(): Boolean {
        val prev = lastSpoken ?: return true
        return (clock.now - prev) >= SPEECH_GAP
    }

    private fun isCurrent(sample: LocationSample): Boolean =
        FixRequirement.CURRENT.accepts(sample, clock.wallNowMs)

    private fun allows(kind: RoadHazardKind): Boolean =
        if (kind == RoadHazardKind.SPEED_CAMERA) _speedCameras.value else _speedBreakers.value

    private fun clearDisabledWarning() {
        val active = _current.value ?: return
        if (!allows(active.kind)) dismiss()
    }

    private fun dismiss() {
        expiryJob?.cancel()
        expiryJob = null
        _current.value = null
        currentRecords = emptyList()
    }

    companion object {
        const val KEY_BREAKERS = "roadAlertBreakers"
        const val KEY_CAMERAS = "roadAlertCameras"
        const val QUERY_DISTANCE_METRES = 2_000.0
        const val REFRESH_DISTANCE_METRES = 1_000.0
        val SPEECH_GAP = 8.seconds

        /** Great-circle direction stays meaningful when the road crosses the date line. */
        internal fun isAhead(
            record: HazardRecord,
            sample: LocationSample,
            route: Pair<RouteLine, Double>?
        ): Boolean {
            if (route != null) {
                val along = route.first.along(record.at, near = route.second, within = 40.0)
                if (along != null) return along > route.second
            }
            val speed = sample.cleanSpeed ?: return false
            if (speed < 3.0) return false
            val course = sample.travelCourse ?: return false
            val distance = sample.coordinate.distanceTo(record.at)
            val lat1 = sample.coordinate.latitude * PI / 180.0
            val lat2 = record.at.latitude * PI / 180.0
            val dLon = (record.at.longitude - sample.coordinate.longitude) * PI / 180.0
            val east = sin(dLon) * cos(lat2)
            val north = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
            val heading = course * PI / 180.0
            return distance > 1.0 && east * sin(heading) + north * cos(heading) > 0.0
        }

        internal fun boxAround(point: Coordinate): HazardBounds? {
            val latDelta = QUERY_DISTANCE_METRES / 111_200.0
            val lonDelta = min(180.0, latDelta / max(abs(cos(point.latitude * PI / 180.0)), 0.000_001))
            val south = max(-90.0, point.latitude - latDelta)
            val north = min(90.0, point.latitude + latDelta)
            if (lonDelta >= 180.0) return HazardBounds.create(south, -180.0, north, 180.0)
            val westRaw = point.longitude - lonDelta
            val eastRaw = point.longitude + lonDelta
            val west = if (westRaw < -180.0) westRaw + 360.0 else westRaw
            val east = if (eastRaw > 180.0) eastRaw - 360.0 else eastRaw
            return HazardBounds.create(south, west, north, east)
        }

        internal fun lineFor(kind: RoadHazardKind, metres: Int, plural: Boolean): Pair<String, String> = when (kind) {
            RoadHazardKind.SPEED_CAMERA ->
                "Speed camera in ${VoicePromptPlanner.spoken(metres)}." to
                    "Radar de velocidad en ${VoicePromptPlanner.spoken(metres, SpeechLanguage.SPANISH)}."
            RoadHazardKind.BUMP, RoadHazardKind.HUMP ->
                if (plural) {
                    "Speed bumps ahead." to "Reductores de velocidad adelante."
                } else {
                    "Speed bump ahead." to "Reductor de velocidad adelante."
                }
            RoadHazardKind.RUMBLE_STRIP ->
                "Rumble strips ahead." to "Bandas sonoras adelante."
        }

        @Suppress("DEPRECATION")
        private fun vibrateWarning(context: Context) {
            try {
                val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
                } else {
                    context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                }
                vibrator?.vibrate(VibrationEffect.createOneShot(180L, VibrationEffect.DEFAULT_AMPLITUDE))
            } catch (_: Exception) {
            }
        }
    }
}
