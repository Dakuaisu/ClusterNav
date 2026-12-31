package com.clusternav.android.navigation

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.guidance.PlannedRoute
import com.clusternav.core.guidance.PlannedStep
import com.clusternav.core.routing.DirectionsQuery
import com.clusternav.core.routing.LoopDirection
import com.clusternav.core.routing.LoopPlanner
import com.clusternav.core.routing.PlannedCandidate
import com.clusternav.core.routing.RoutePreferences
import com.clusternav.core.routing.RouteResult
import com.clusternav.core.routing.RouteSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.abs

data class LoopCandidate(
    val id: Int,
    val points: List<Coordinate>,
    val route: PlannedRoute,
    val rating: LoopPlanner.Rating
)

data class LoopUiState(
    val candidates: List<LoopCandidate> = emptyList(),
    val isSearching: Boolean = false,
    val completedLegs: Int = 0,
    val message: String? = null
)

class LoopCoordinator(
    private val scope: CoroutineScope,
    private val legDelayMs: Long = LEG_DELAY_MS
) {
    private val _ui = MutableStateFlow(LoopUiState())
    val ui: StateFlow<LoopUiState> = _ui.asStateFlow()

    private var runId: UUID? = null
    private var stepJob: Job? = null
    private var origin: Coordinate? = null
    private var targetMetres: Double = 0.0
    private var direction: LoopDirection = LoopDirection.NORTH
    private var preferences: RoutePreferences = RoutePreferences()
    private var routeLeg: ((DirectionsQuery, (RouteResult<List<PlannedCandidate>>) -> Unit) -> Unit)? = null
    private var eligible: () -> Boolean = { false }
    private var rings: List<List<Coordinate>> = emptyList()

    fun start(
        from: Coordinate,
        distanceMetres: Double,
        direction: LoopDirection,
        preferences: RoutePreferences,
        routeLeg: (DirectionsQuery, (RouteResult<List<PlannedCandidate>>) -> Unit) -> Unit,
        eligible: () -> Boolean
    ) {
        cancel()
        val generated = LoopPlanner.rings(from, distanceMetres, direction)
        if (generated.size != 3 || !eligible()) {
            _ui.value = LoopUiState(message = "A round trip needs a current position.")
            return
        }
        val id = UUID.randomUUID()
        runId = id
        origin = from
        targetMetres = distanceMetres
        this.direction = direction
        this.preferences = preferences
        this.routeLeg = routeLeg
        this.eligible = eligible
        rings = generated
        _ui.value = LoopUiState(isSearching = true)
        scheduleLeg(id, ring = 0, ringPoints = generated[0], leg = 0, legs = emptyList(), original = null)
    }

    fun clear() {
        cancel()
        _ui.value = LoopUiState()
    }

    fun unavailable(message: String) {
        cancel()
        _ui.value = _ui.value.copy(isSearching = false, message = message)
    }

    fun cancel() {
        runId = null
        stepJob?.cancel()
        stepJob = null
        routeLeg = null
        if (_ui.value.isSearching) {
            _ui.value = _ui.value.copy(isSearching = false)
        }
    }

    private fun scheduleLeg(
        id: UUID,
        ring: Int,
        ringPoints: List<Coordinate>,
        leg: Int,
        legs: List<PlannedCandidate>,
        original: LoopCandidate?
    ) {
        stepJob?.cancel()
        val launched = scope.launch(start = CoroutineStart.LAZY) {
            if (legDelayMs > 0L) delay(legDelayMs)
            if (runId != id) return@launch
            if (!eligible()) {
                finish(id, "The round trip was interrupted. Try again.")
                return@launch
            }
            val routerFn = routeLeg ?: return@launch
            val query = DirectionsQuery(
                origin = ringPoints[leg],
                destination = ringPoints[leg + 1],
                avoidTolls = preferences.avoidTolls,
                avoidHighways = preferences.avoidHighways,
                alternatives = false,
                curviness = preferences.curviness,
                prefersPaved = preferences.prefersPaved
            )
            routerFn(query) { res ->
                if (runId != id) return@routerFn
                if (!eligible()) {
                    finish(id, "The round trip was interrupted. Try again.")
                    return@routerFn
                }
                val candidate = (res as? RouteResult.Success)?.value?.firstOrNull()
                    ?.takeIf { it.option.source == RouteSource.ON_DEVICE }
                if (candidate == null) {
                    completeRing(id, ring, original)
                    return@routerFn
                }
                _ui.value = _ui.value.copy(completedLegs = _ui.value.completedLegs + 1)
                val updatedLegs = legs + candidate
                if (updatedLegs.size < 4) {
                    scheduleLeg(id, ring, ringPoints, leg + 1, updatedLegs, original)
                    return@routerFn
                }
                val stitched = stitch(ring, updatedLegs)
                if (stitched == null) {
                    completeRing(id, ring, original)
                    return@routerFn
                }
                if (original == null) {
                    val error = abs(stitched.rating.distanceMetres - targetMetres) / targetMetres
                    if (error > REFINE_THRESHOLD && stitched.rating.distanceMetres > 0.0) {
                        val scale = (targetMetres / stitched.rating.distanceMetres).coerceIn(0.5, 2.0)
                        val revised = origin?.let { LoopPlanner.rings(it, targetMetres * scale, direction) }.orEmpty()
                        if (revised.size == 3) {
                            scheduleLeg(id, ring, revised[ring], 0, emptyList(), stitched)
                            return@routerFn
                        }
                    }
                }
                val winner = if (original == null) {
                    stitched
                } else {
                    val errOrig = abs(original.rating.distanceMetres - targetMetres)
                    val errNew = abs(stitched.rating.distanceMetres - targetMetres)
                    if (errNew < errOrig) stitched else original
                }
                completeRing(id, ring, winner)
            }
        }
        stepJob = launched
        launched.start()
    }

    private fun completeRing(id: UUID, ring: Int, candidate: LoopCandidate?) {
        if (runId != id) return
        if (candidate != null) {
            val next = (_ui.value.candidates.filterNot { it.id == ring } + candidate)
                .sortedByDescending { it.rating.value }
            _ui.value = _ui.value.copy(candidates = next)
        }
        val nextRing = ring + 1
        if (nextRing < rings.size) {
            scheduleLeg(id, nextRing, rings[nextRing], 0, emptyList(), null)
        } else {
            val msg = if (_ui.value.candidates.isEmpty()) {
                "No round trip was found on the maps on this phone. Try another direction or a shorter distance."
            } else {
                null
            }
            finish(id, msg)
        }
    }

    private fun finish(id: UUID, message: String?) {
        if (runId != id) return
        runId = null
        stepJob?.cancel()
        stepJob = null
        routeLeg = null
        _ui.value = _ui.value.copy(isSearching = false, message = message)
    }

    internal fun stitch(id: Int, legs: List<PlannedCandidate>): LoopCandidate? {
        if (legs.size != 4) return null
        val combinedSteps = mutableListOf<PlannedStep>()
        val combinedPoints = mutableListOf<Coordinate>()
        var totalSeconds = 0.0
        for (leg in legs) {
            val nonEmpty = leg.route.steps.filter { it.points.isNotEmpty() }.toMutableList()
            if (nonEmpty.isEmpty() || leg.line.isEmpty()) return null
            val first = nonEmpty.first().points.first()
            val last = nonEmpty.last().points.last()
            if (first == last) return null
            if (first.distanceTo(leg.line.first()) > MAX_GAP_METRES) return null
            if (last.distanceTo(leg.line.last()) > MAX_GAP_METRES) return null
            val prev = combinedPoints.lastOrNull()
            if (prev != null) {
                if (prev.distanceTo(first) > MAX_GAP_METRES) return null
                val firstStepPts = nonEmpty[0].points.toMutableList()
                firstStepPts[0] = prev
                nonEmpty[0] = nonEmpty[0].copy(points = firstStepPts)
            }
            for (step in nonEmpty) {
                combinedSteps.add(step)
                for (pt in step.points) {
                    if (combinedPoints.lastOrNull() != pt) combinedPoints.add(pt)
                }
            }
            totalSeconds += leg.route.expectedTravelSeconds
        }
        if (combinedPoints.size < 2) return null
        val start = combinedPoints.first()
        if (start.distanceTo(combinedPoints.last()) > MAX_GAP_METRES) return null
        combinedPoints[combinedPoints.lastIndex] = start
        val lastStep = combinedSteps.last()
        val lastPts = lastStep.points.toMutableList()
        lastPts[lastPts.lastIndex] = start
        combinedSteps[combinedSteps.lastIndex] = lastStep.copy(points = lastPts)
        val route = PlannedRoute(combinedSteps, totalSeconds)
        val rating = LoopPlanner.rating(route, targetMetres) ?: return null
        if (rating.distanceMetres < 100.0) return null
        return LoopCandidate(id, combinedPoints, route, rating)
    }

    companion object {
        const val LEG_DELAY_MS = 50L
        const val MAX_GAP_METRES = 30.0
        const val REFINE_THRESHOLD = 0.2
    }
}
