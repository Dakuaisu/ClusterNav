package com.clusternav.core.guidance

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.GuidanceStep
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.protocol.RoundaboutDirection
import kotlinx.serialization.Serializable
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@Serializable
data class PlannedStep(
    val points: List<Coordinate>,
    val instructions: String,
    val maneuver: Maneuver? = null,
    val road: String? = null,
    val roundaboutExit: Int? = null
) {
    fun withoutManeuver(): PlannedStep = copy(
        instructions = "",
        maneuver = null,
        road = null,
        roundaboutExit = null
    )
}

@Serializable
data class PlannedRoute(
    val steps: List<PlannedStep>,
    val expectedTravelSeconds: Double
)

data class LocationFix(
    val coordinate: Coordinate,
    val horizontalAccuracy: Double,
    val observedAt: MonotonicInstant,
    val course: Double? = null,
    val speed: Double? = null
)

data class GuidanceEngineConfiguration(
    val drivingSide: DrivingSide = DrivingSide.LEFT,
    val maxAccuracyMetres: Double = 50.0,
    val offRouteMetres: Double = 40.0,
    val offRouteFixes: Int = 3,
    val rerouteInterval: Duration = 15.seconds,
    val arrivalMetres: Double = 25.0,
    val searchBehindMetres: Double = 50.0,
    val searchAheadMetres: Double = 400.0,
    val maxSpeedMetresPerSecond: Double = 40.0
)

data class GuidanceUpdate(
    val snapshot: NavigationSnapshot,
    val requestReroute: Boolean
)

class GuidanceEngine private constructor(
    val session: SessionId,
    val generation: RouteGeneration,
    val polyline: RoutePolyline,
    private val steps: List<PlannedStep>,
    private val ends: List<Double>,
    initialExpectedSeconds: Double,
    private var configuration: GuidanceEngineConfiguration
) {
    data class PlannedManeuver(
        val along: Double,
        val maneuver: Maneuver,
        val roundaboutDirection: RoundaboutDirection? = null,
        val road: String? = null,
        val countdownAlong: Double = along,
        val exitNumber: Int? = null,
        val roundaboutAngleDegrees: Double? = null
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is PlannedManeuver) return false
            return along == other.along &&
                maneuver == other.maneuver &&
                roundaboutDirection == other.roundaboutDirection &&
                road == other.road &&
                countdownAlong == other.countdownAlong &&
                exitNumber == other.exitNumber
        }

        override fun hashCode(): Int {
            var r = along.hashCode()
            r = 31 * r + maneuver.hashCode()
            r = 31 * r + (roundaboutDirection?.hashCode() ?: 0)
            r = 31 * r + (road?.hashCode() ?: 0)
            r = 31 * r + countdownAlong.hashCode()
            r = 31 * r + (exitNumber ?: 0)
            return r
        }
    }

    val totalMetres: Double = polyline.length
    private val closesAtStart: Boolean = polyline.closesAtStart
    var maneuvers: List<PlannedManeuver> = classified()
        private set

    private var expectedTravelSeconds: Double = initialExpectedSeconds
    private var bendsCache: List<RoadBend>? = null
    internal val bends: List<RoadBend>
        get() = bendsCache ?: RoadBend.all(
            polyline,
            maneuvers.map { minOf(it.countdownAlong, it.along)..it.along }
        ).also { bendsCache = it }

    var progressMetres: Double = 0.0
        private set
    private var offRouteCount: Int = 0
    private var rerouting: Boolean = false
    private var arrived: Boolean = false
    private var lastRerouteRequest: MonotonicInstant? = null
    private var lastOnRoute: MonotonicInstant? = null
    private var lastSnapshot: NavigationSnapshot? = null
    private var missingMetres: Double = 0.0
    private var lastFixAt: MonotonicInstant? = null

    val onRouteSince: MonotonicInstant?
        get() = if (arrived || rerouting || offRouteCount > 0) null else lastOnRoute

    fun setDrivingSide(side: DrivingSide) {
        if (side == configuration.drivingSide) return
        configuration = configuration.copy(drivingSide = side)
        maneuvers = classified()
        bendsCache = null
    }

    fun setSecondsLeft(seconds: Double, from: Double) {
        if (!(seconds.isFinite() && seconds >= 0.0 && from.isFinite() && from >= 0.0 && totalMetres - from > 1.0)) return
        val scaled = seconds * totalMetres / (totalMetres - from)
        if (scaled.isFinite()) expectedTravelSeconds = scaled
    }

    fun takeOver(from: GuidanceEngine, at: Coordinate, askedAt: MonotonicInstant? = null) {
        val near = polyline.project(at, 0.0, configuration.searchAheadMetres)
        if (near != null && near.offset <= configuration.offRouteMetres) return
        rerouting = from.rerouting
        offRouteCount = from.offRouteCount
        lastRerouteRequest = askedAt ?: from.lastRerouteRequest
    }

    fun update(fix: LocationFix): GuidanceUpdate {
        var result = evaluate(fix)
        val initialOffRouteHold = lastOnRoute == null &&
            offRouteCount in 1 until configuration.offRouteFixes &&
            result.snapshot.state == NavigationState.Active &&
            result.snapshot.step == null
        if (result.snapshot.measurementAt == null && !initialOffRouteHold) {
            result = result.copy(snapshot = result.snapshot.copy(measurementAt = fix.observedAt))
        }
        lastSnapshot = result.snapshot
        return result
    }

    fun refresh(instant: MonotonicInstant): NavigationSnapshot? {
        val snap = lastSnapshot ?: return null
        val updated = snap.copy(observedAt = instant)
        lastSnapshot = updated
        return updated
    }

    private fun evaluate(fix: LocationFix): GuidanceUpdate {
        if (arrived) return GuidanceUpdate(snapshot(NavigationState.Arrived, fix.observedAt), false)
        if (!(fix.horizontalAccuracy >= 0.0 && fix.horizontalAccuracy <= configuration.maxAccuracyMetres)) {
            return GuidanceUpdate(snapshot(NavigationState.NoLocation, fix.observedAt), false)
        }

        val tolerance = configuration.offRouteMetres + minOf(fix.horizontalAccuracy, 25.0)
        val gapSeconds = lastOnRoute?.let { (fix.observedAt - it).secondsDouble } ?: 0.0
        val ridden = fix.speed?.takeIf { it.isFinite() && it >= 0.0 }?.let { s ->
            val dt = lastFixAt?.let { (fix.observedAt - it).secondsDouble } ?: 0.0
            s * dt.coerceIn(0.0, 5.0)
        } ?: 0.0
        lastFixAt = fix.observedAt
        val projected = snap(
            fix = fix,
            tolerance = tolerance,
            reach = maxOf(gapSeconds, 0.0) * configuration.maxSpeedMetresPerSecond,
            missing = missingMetres + ridden
        )
        if (projected == null || !(projected.offset <= tolerance)) {
            offRouteCount += 1
            if (offRouteCount < configuration.offRouteFixes) {
                var held = guidance(fix.observedAt).copy(measurementAt = lastOnRoute)
                if (lastOnRoute == null) held = held.copy(step = null, followingStep = null)
                return GuidanceUpdate(held, false)
            }
            rerouting = true
            val due = lastRerouteRequest?.let { (fix.observedAt - it) >= configuration.rerouteInterval } ?: true
            if (due) lastRerouteRequest = fix.observedAt
            return GuidanceUpdate(snapshot(NavigationState.Rerouting, fix.observedAt), due)
        }

        if (lastOnRoute == null) lastRerouteRequest = null
        offRouteCount = 0
        rerouting = false
        lastOnRoute = fix.observedAt
        val advanced = maxOf(projected.along - progressMetres, 0.0)
        progressMetres += advanced
        missingMetres = maxOf(missingMetres * exp(-ridden / FORGET_METRES) + ridden - advanced, 0.0)
        val arrivalWindow = if (closesAtStart) {
            minOf(configuration.arrivalMetres, totalMetres * 0.1)
        } else {
            configuration.arrivalMetres
        }
        if (totalMetres - progressMetres <= arrivalWindow) {
            arrived = true
            return GuidanceUpdate(snapshot(NavigationState.Arrived, fix.observedAt), false)
        }
        return GuidanceUpdate(guidance(fix.observedAt), false)
    }

    private fun snap(fix: LocationFix, tolerance: Double, reach: Double, missing: Double): Projection? {
        val cleanCourse = fix.course?.takeIf { it.isFinite() }
        fun nearest(lower: Double, upper: Double): Projection? {
            cleanCourse?.let { course ->
                val onward = polyline.project(fix.coordinate, lower, upper, course)
                if (onward != null && onward.offset <= tolerance) return onward
            }
            return polyline.project(fix.coordinate, lower, upper)
        }

        val ahead = progressMetres + configuration.searchAheadMetres + reach
        var fit = polyline.projectForward(fix.coordinate, progressMetres, ahead)
        if (fit != null) {
            val course = cleanCourse
            if (course != null && polyline.runsAgainst(course, fit.along)) {
                val round = polyline.project(fix.coordinate, progressMetres, progressMetres + HAIRPIN_METRES, course)
                if (round != null && round.offset <= fix.horizontalAccuracy + 10.0) return round
            }
            if (course == null && missing >= MISSING_METRES_TO_ACT) {
                val onward = polyline.project(
                    fix.coordinate,
                    progressMetres + missing * 0.6,
                    progressMetres + missing * 1.4 + 10.0
                )
                if (onward != null && onward.offset <= fix.horizontalAccuracy + 5.0 && onward.offset < fit.offset) {
                    return onward
                }
            }
            if (fit.along - progressMetres < 0.01) {
                val reached = nearest(progressMetres, progressMetres + reach)
                if (reached != null && reached.offset + fix.horizontalAccuracy < fit.offset) {
                    fit = reached
                }
            }
            if (fit.offset <= tolerance) return fit
        }
        return nearest(progressMetres - configuration.searchBehindMetres, ahead)
    }

    private fun guidance(instant: MonotonicInstant): NavigationSnapshot {
        if (rerouting) return snapshot(NavigationState.Rerouting, instant)
        val index = maneuvers.indexOfFirst {
            if (it.countdownAlong < it.along) {
                it.along >= progressMetres - 0.5
            } else {
                it.along > progressMetres + 1.0
            }
        }.takeIf { it >= 0 } ?: (maneuvers.size - 1)
        val next = maneuvers[index]
        val remaining = maxOf(totalMetres - progressMetres, 0.0)
        val entryGap = next.countdownAlong - progressMetres
        val hasDistinctEntry = next.countdownAlong < next.along
        val distance: Double
        val phase: String?
        if (hasDistinctEntry && entryGap < -5.0) {
            distance = next.along - progressMetres
            phase = "exit"
        } else {
            distance = if (hasDistinctEntry && entryGap <= 5.0) 0.0 else entryGap
            phase = if (hasDistinctEntry) "entry" else null
        }
        val step = GuidanceStep(
            maneuver = next.maneuver,
            roundaboutExit = next.exitNumber,
            roundaboutDirection = next.roundaboutDirection,
            distanceMetres = safeMetres(distance),
            roadText = next.road,
            sequence = index,
            roundaboutAngleDegrees = next.roundaboutAngleDegrees,
            roundaboutPhase = phase
        )
        val rawRemainingSeconds = if (totalMetres > 0.0) expectedTravelSeconds * remaining / totalMetres else 0.0
        return snapshot(NavigationState.Active, instant).copy(
            step = step,
            followingStep = following(index),
            remainingMetres = safeMetres(remaining),
            remainingSeconds = safeMetres(rawRemainingSeconds)
        )
    }

    private fun safeMetres(value: Double): Int =
        if (value.isFinite()) value.coerceIn(0.0, Int.MAX_VALUE.toDouble()).roundToInt() else 0

    private fun following(index: Int): GuidanceStep? {
        val current = maneuvers[index]
        if (current.maneuver == Maneuver.ARRIVAL) return null
        val after = ((index + 1) until maneuvers.size).firstOrNull { maneuvers[it].maneuver != Maneuver.STRAIGHT }
            ?: return null
        val next = maneuvers[after]
        val gap = next.countdownAlong - current.along
        if (next.maneuver == Maneuver.UNSUPPORTED || gap > CHAINED_METRES) return null
        return GuidanceStep(
            maneuver = next.maneuver,
            roundaboutExit = next.exitNumber,
            roundaboutDirection = next.roundaboutDirection,
            distanceMetres = safeMetres(gap),
            roadText = next.road,
            sequence = after
        )
    }

    private fun snapshot(state: NavigationState, instant: MonotonicInstant): NavigationSnapshot =
        NavigationSnapshot(session = session, generation = generation, observedAt = instant, state = state)

    private fun classified(): List<PlannedManeuver> {
        val result = mutableListOf<PlannedManeuver>()
        for (index in steps.indices) {
            val step = steps[index]
            val instructions = step.instructions
            val along = ends[index]
            if (along <= 0.0 && instructions.isEmpty()) continue
            val next = if (index + 1 < ends.size) ends[index + 1] else polyline.length
            val known = step.maneuver
            if (known != null) {
                result.add(planned(known, step, along, next - along, result.lastOrNull()?.along ?: 0.0))
                continue
            }
            val cues = ManeuverClassifier.cues(instructions)
            val unreadable = cues.kind == null && cues.side == null
            val ring = if (cues.kind == ManeuverClassifier.Kind.ROUNDABOUT || unreadable) {
                roundabout(polyline, along, result.lastOrNull()?.along ?: 0.0, next - along, configuration.drivingSide)
            } else {
                null
            }
            val ringInLine = unreadable &&
                (ring != null && ring.entry <= along - 10.0) &&
                leavesAgainstCirculation(polyline, along, next - along, configuration.drivingSide)
            if (cues.kind == ManeuverClassifier.Kind.ROUNDABOUT || ringInLine) {
                val (maneuver, direction) = ManeuverClassifier.roundabout(cues, ring?.angle, configuration.drivingSide)
                result.add(
                    PlannedManeuver(
                        along = along,
                        maneuver = maneuver,
                        roundaboutDirection = direction,
                        road = road(instructions),
                        countdownAlong = ring?.entry ?: along,
                        exitNumber = cues.exit,
                        roundaboutAngleDegrees = ring?.angle
                    )
                )
                continue
            }
            val geom = geometry(polyline, along, next - along, roundabout = false)
            val (maneuver, direction) = ManeuverClassifier.classify(cues, geom, configuration.drivingSide)
            if (maneuver == Maneuver.UNSUPPORTED && along >= polyline.length) continue
            result.add(
                PlannedManeuver(
                    along = along,
                    maneuver = maneuver,
                    roundaboutDirection = direction,
                    road = road(instructions)
                )
            )
        }
        if (result.lastOrNull()?.maneuver != Maneuver.ARRIVAL) {
            result.add(PlannedManeuver(along = polyline.length, maneuver = Maneuver.ARRIVAL))
        }
        return result
    }

    private fun planned(
        known: Maneuver,
        step: PlannedStep,
        along: Double,
        stepAfter: Double,
        floor: Double
    ): PlannedManeuver {
        if (known != Maneuver.ROUNDABOUT_CLOCKWISE && known != Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE) {
            return PlannedManeuver(along = along, maneuver = known, road = step.road)
        }
        val side = configuration.drivingSide
        val ring = roundabout(polyline, along, floor, stepAfter, side)
        val (maneuver, direction) = ManeuverClassifier.roundabout(ManeuverClassifier.Cues(), ring?.angle, side)
        return PlannedManeuver(
            along = along,
            maneuver = maneuver,
            roundaboutDirection = direction,
            road = step.road,
            countdownAlong = ring?.entry ?: along,
            exitNumber = step.roundaboutExit,
            roundaboutAngleDegrees = ring?.angle
        )
    }

    data class Ring(val entry: Double, val angle: Double)

    companion object {
        const val CHAINED_METRES = 150.0
        const val NEAR_METRES = 30.0
        const val FAR_METRES = 80.0
        const val ROUNDABOUT_FAR_METRES = 150.0
        private const val HAIRPIN_METRES = 100.0
        private const val MISSING_METRES_TO_ACT = 25.0
        private const val FORGET_METRES = 150.0

        fun create(
            route: PlannedRoute,
            session: SessionId,
            generation: RouteGeneration,
            configuration: GuidanceEngineConfiguration = GuidanceEngineConfiguration()
        ): GuidanceEngine? {
            if (!route.expectedTravelSeconds.isFinite() || route.expectedTravelSeconds < 0.0) return null
            val nonEmpty = route.steps.filter { it.points.isNotEmpty() }
            val points = mutableListOf<Coordinate>()
            val stepStarts = mutableListOf<Int>()
            for (step in nonEmpty) {
                val skipJoint = points.isNotEmpty() && step.points.first() == points.last()
                stepStarts.add(if (skipJoint) points.size - 1 else points.size)
                if (skipJoint) {
                    for (i in 1 until step.points.size) points.add(step.points[i])
                } else {
                    points.addAll(step.points)
                }
            }
            val polyline = RoutePolyline.of(points) ?: return null
            val ends = stepStarts.drop(1).map { polyline.alongs[it] } + polyline.length
            return GuidanceEngine(
                session = session,
                generation = generation,
                polyline = polyline,
                steps = nonEmpty,
                ends = ends,
                initialExpectedSeconds = route.expectedTravelSeconds,
                configuration = configuration
            )
        }

        fun geometry(
            line: RoutePolyline,
            at: Double,
            stepLength: Double,
            roundabout: Boolean
        ): ManeuverClassifier.Geometry {
            val incoming = line.bearing(at - NEAR_METRES, at)
                ?: return ManeuverClassifier.Geometry(null, null)
            val near = line.bearing(at, at + minOf(NEAR_METRES, stepLength))
                ?.let { RoutePolyline.turn(incoming, it) }
            val reach = minOf(if (roundabout) ROUNDABOUT_FAR_METRES else FAR_METRES, stepLength)
            val far = if (reach > NEAR_METRES) {
                line.bearing(at, at + reach)?.let { RoutePolyline.turn(incoming, it) }
            } else {
                null
            }
            return ManeuverClassifier.Geometry(near, far)
        }

        fun roundabout(
            line: RoutePolyline,
            exit: Double,
            floor: Double,
            stepAfter: Double,
            drivingSide: DrivingSide
        ): Ring? {
            val piece = 5.0
            val circulation = if (drivingSide == DrivingSide.LEFT) 1.0 else -1.0
            val outEnd = exit + minOf(35.0, maxOf(stepAfter, 0.0))
            val out = line.bearing(maxOf(exit, minOf(exit + 5.0, outEnd - 5.0)), outEnd) ?: return null
            val ring = mutableListOf<Double>()
            var curved = 0.0
            var straight = 0.0
            var firstRingPiece = 0
            while (ring.size < 100 && exit - (ring.size + 1) * piece >= floor) {
                val k = ring.size.toDouble()
                val bearing = line.bearing(exit - (k + 1) * piece, exit - k * piece) ?: break
                val later = ring.lastOrNull()
                if (later != null) {
                    val forward = circulation * RoutePolyline.turn(bearing, later)
                    if (forward < -8.0 && curved >= 10.0) break
                    if (forward > 2.0) {
                        curved += forward
                        straight = 0.0
                        firstRingPiece = ring.size
                    } else {
                        straight += piece
                    }
                    if (curved >= 20.0 && straight >= 25.0) break
                }
                ring.add(bearing)
            }
            if (curved < 20.0) {
                val before = line.bearing(maxOf(exit - 40.0, 0.0), maxOf(exit - 5.0, 1.0))
                    ?: line.bearing(0.0, exit)
                    ?: return null
                return Ring(exit, RoutePolyline.turn(before, out))
            }
            val entry = exit - (firstRingPiece + 1) * piece
            val approachEnd = if (entry >= 20.0) entry - 15.0 else entry
            val approach = line.bearing(maxOf(approachEnd - 30.0, 0.0), approachEnd) ?: ring[firstRingPiece]
            val path = buildList {
                add(approach)
                for (i in firstRingPiece downTo 0) add(ring[i])
                add(out)
            }
            var angle = 0.0
            for (i in 0 until path.size - 1) angle += RoutePolyline.turn(path[i], path[i + 1])
            return Ring(entry, angle)
        }

        fun leavesAgainstCirculation(
            line: RoutePolyline,
            exit: Double,
            stepAfter: Double,
            drivingSide: DrivingSide
        ): Boolean {
            val circulation = if (drivingSide == DrivingSide.LEFT) 1.0 else -1.0
            val outEnd = exit + minOf(35.0, maxOf(stepAfter, 0.0))
            val last = line.bearing(exit - 5.0, exit) ?: return false
            val out = line.bearing(maxOf(exit, minOf(exit + 5.0, outEnd - 5.0)), outEnd) ?: return false
            return circulation * RoutePolyline.turn(last, out) <= -20.0
        }

        fun road(instructions: String): String? {
            for (marker in listOf(" onto ", " on to ", " to stay on ")) {
                val idx = instructions.indexOf(marker, ignoreCase = true)
                if (idx >= 0) {
                    val name = instructions.substring(idx + marker.length).trim()
                    return name.ifEmpty { null }
                }
            }
            return SpanishInstruction.road(instructions)
        }
    }
}
