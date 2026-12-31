package com.clusternav.core.guidance

import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.protocol.RoundaboutDirection
import java.util.Locale
import kotlin.math.abs

object ManeuverClassifier {
    enum class Side { LEFT, RIGHT }

    enum class Kind { ARRIVE, U_TURN, ROUNDABOUT, KEEP, MERGE, RAMP, SHARP, SLIGHT, TURN, STRAIGHT }

    data class Cues(
        val kind: Kind? = null,
        val side: Side? = null,
        val continues: Boolean = false,
        val exit: Int? = null
    )

    data class Geometry(val near: Double?, val far: Double?)

    private val ordinals = mapOf(
        "first" to 1, "second" to 2, "third" to 3, "fourth" to 4,
        "fifth" to 5, "sixth" to 6, "seventh" to 7, "eighth" to 8
    )
    private val nameMarkerRegex = Regex("\\s(?:onto|towards?|on to|to stay on|via|(?:on|at)(?!\\ (?:the|your)\\b|\\ (?:left|right)\\s*$))\\s")
    private val exitWordRegex = Regex("(\\w+) exit")
    private val ordinalNumRegex = Regex("^(\\d)(st|nd|rd|th)$")

    private const val STRAIGHT_LIMIT = 12.0
    private const val SLIGHT_LIMIT = 40.0
    private const val TURN_LIMIT = 115.0
    private const val SHARP_LIMIT = 165.0
    private const val BEND_DISAGREEMENT = 60.0
    private const val BEND_DISAGREEMENT_WITHOUT_TEXT = 25.0

    fun cues(instructions: String): Cues {
        SpanishInstruction.cues(instructions)?.let { return it }
        var text = " ${instructions.lowercase(Locale.ROOT)} "
        val marker = nameMarkerRegex.find(text)
        if (marker != null) {
            text = text.substring(0, marker.range.first) + " "
        }
        val hasLeft = text.contains(" left")
        val hasRight = text.contains(" right")
        val side = when {
            hasLeft && !hasRight -> Side.LEFT
            hasRight && !hasLeft -> Side.RIGHT
            else -> null
        }
        val kind = when {
            text.contains("u-turn") || text.contains("u turn") || text.contains("make a u") -> Kind.U_TURN
            text.contains("roundabout") || text.contains("rotary") || text.contains("traffic circle") -> Kind.ROUNDABOUT
            text.contains("arrive") || text.contains("destination") -> Kind.ARRIVE
            text.contains("keep ") -> Kind.KEEP
            text.contains("merge") -> Kind.MERGE
            text.contains(" exit") || text.contains("ramp") -> Kind.RAMP
            text.contains("sharp") -> Kind.SHARP
            text.contains("slight") || text.contains("bear ") -> Kind.SLIGHT
            text.contains("turn") -> Kind.TURN
            text.contains("continue") || text.contains("head ") || text.contains("straight") -> Kind.STRAIGHT
            else -> null
        }
        val continues = text.contains("continue") || text.contains("straight")
        val exitWord = exitWordRegex.find(text)?.groupValues?.get(1)
        val exit = exitWord?.let { w ->
            ordinals[w] ?: ordinalNumRegex.matchEntire(w)?.groupValues?.get(1)?.toIntOrNull()
        }
        return Cues(kind = kind, side = side, continues = continues, exit = exit)
    }

    fun roundabout(cues: Cues, angle: Double?, drivingSide: DrivingSide): Pair<Maneuver, RoundaboutDirection?> {
        val maneuver = if (drivingSide == DrivingSide.LEFT) {
            Maneuver.ROUNDABOUT_CLOCKWISE
        } else {
            Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE
        }
        var direction = angle?.let { roundaboutDirection(it) }
        val leftSide = setOf(RoundaboutDirection.SHARP_LEFT, RoundaboutDirection.LEFT, RoundaboutDirection.SLIGHT_LEFT)
        val rightSide = setOf(RoundaboutDirection.SHARP_RIGHT, RoundaboutDirection.RIGHT, RoundaboutDirection.SLIGHT_RIGHT)
        when {
            cues.continues -> direction = RoundaboutDirection.STRAIGHT
            cues.side == Side.LEFT && direction !in leftSide -> direction = RoundaboutDirection.LEFT
            cues.side == Side.RIGHT && direction !in rightSide -> direction = RoundaboutDirection.RIGHT
        }
        return maneuver to direction
    }

    fun classify(cues: Cues, geometry: Geometry, drivingSide: DrivingSide): Pair<Maneuver, RoundaboutDirection?> {
        if (cues.kind == Kind.ARRIVE) return Maneuver.ARRIVAL to null
        if (cues.kind == Kind.ROUNDABOUT) {
            val far = geometry.far ?: return Maneuver.UNSUPPORTED to null
            val maneuver = if (drivingSide == DrivingSide.LEFT) {
                Maneuver.ROUNDABOUT_CLOCKWISE
            } else {
                Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE
            }
            return maneuver to roundaboutDirection(far)
        }
        if (cues.kind == Kind.U_TURN) {
            val side = cues.side ?: if (drivingSide == DrivingSide.LEFT) Side.RIGHT else Side.LEFT
            return (if (side == Side.LEFT) Maneuver.U_TURN_LEFT else Maneuver.U_TURN_RIGHT) to null
        }
        if (cues.side != null && (cues.kind == Kind.KEEP || cues.kind == Kind.RAMP)) {
            return when (cues.kind) {
                Kind.KEEP -> (if (cues.side == Side.LEFT) Maneuver.KEEP_LEFT else Maneuver.KEEP_RIGHT) to null
                else -> (if (cues.side == Side.LEFT) Maneuver.RAMP_LEFT else Maneuver.RAMP_RIGHT) to null
            }
        }
        val near = geometry.near ?: return Maneuver.UNSUPPORTED to null
        val far = geometry.far
        if (far != null) {
            val further = RoutePolyline.turn(near, far)
            val s1 = side(near)
            val s2 = side(near + further)
            if (s1 != null && s2 != null && s1 != s2) return Maneuver.UNSUPPORTED to null
            val limit = if (cues.kind == null) BEND_DISAGREEMENT_WITHOUT_TEXT else BEND_DISAGREEMENT
            if (abs(further) > limit) return Maneuver.UNSUPPORTED to null
        }
        val geometrySide = side(near)
        if (cues.side != null && geometrySide != null && cues.side != geometrySide && abs(near) < SHARP_LIMIT) {
            return Maneuver.UNSUPPORTED to null
        }
        val resolvedSide = cues.side ?: geometrySide
        val magnitude = abs(near)
        return when (cues.kind) {
            Kind.KEEP -> (resolvedSide?.let { if (it == Side.LEFT) Maneuver.KEEP_LEFT else Maneuver.KEEP_RIGHT } ?: Maneuver.UNSUPPORTED) to null
            Kind.MERGE -> Maneuver.MERGE to null
            Kind.RAMP -> (resolvedSide?.let { if (it == Side.LEFT) Maneuver.RAMP_LEFT else Maneuver.RAMP_RIGHT } ?: Maneuver.UNSUPPORTED) to null
            Kind.SHARP -> (resolvedSide?.let { if (it == Side.LEFT) Maneuver.SHARP_LEFT else Maneuver.SHARP_RIGHT } ?: Maneuver.UNSUPPORTED) to null
            Kind.SLIGHT -> (resolvedSide?.let { if (it == Side.LEFT) Maneuver.SLIGHT_LEFT else Maneuver.SLIGHT_RIGHT } ?: Maneuver.UNSUPPORTED) to null
            Kind.TURN -> {
                if (resolvedSide == null) return Maneuver.UNSUPPORTED to null
                val m = if (magnitude >= TURN_LIMIT) {
                    if (resolvedSide == Side.LEFT) Maneuver.SHARP_LEFT else Maneuver.SHARP_RIGHT
                } else {
                    if (resolvedSide == Side.LEFT) Maneuver.TURN_LEFT else Maneuver.TURN_RIGHT
                }
                m to null
            }
            Kind.STRAIGHT -> (if (magnitude < SLIGHT_LIMIT) Maneuver.STRAIGHT else Maneuver.UNSUPPORTED) to null
            Kind.ARRIVE, Kind.ROUNDABOUT, Kind.U_TURN, null -> byGeometry(near, drivingSide) to null
        }
    }

    fun byGeometry(angle: Double, drivingSide: DrivingSide): Maneuver {
        val magnitude = abs(angle)
        val right = angle > 0.0
        return when {
            magnitude < STRAIGHT_LIMIT -> Maneuver.STRAIGHT
            magnitude < SLIGHT_LIMIT -> if (right) Maneuver.SLIGHT_RIGHT else Maneuver.SLIGHT_LEFT
            magnitude < TURN_LIMIT -> if (right) Maneuver.TURN_RIGHT else Maneuver.TURN_LEFT
            magnitude < SHARP_LIMIT -> if (right) Maneuver.SHARP_RIGHT else Maneuver.SHARP_LEFT
            else -> if (drivingSide == DrivingSide.LEFT) Maneuver.U_TURN_RIGHT else Maneuver.U_TURN_LEFT
        }
    }

    fun side(angle: Double): Side? = when {
        angle > STRAIGHT_LIMIT -> Side.RIGHT
        angle < -STRAIGHT_LIMIT -> Side.LEFT
        else -> null
    }

    fun roundaboutDirection(angle: Double): RoundaboutDirection {
        if (!angle.isFinite()) return RoundaboutDirection.U_TURN
        val t = RoutePolyline.turn(0.0, angle)
        return when {
            t >= -22.5 && t < 22.5 -> RoundaboutDirection.STRAIGHT
            t >= 22.5 && t < 67.5 -> RoundaboutDirection.SLIGHT_RIGHT
            t >= 67.5 && t < 112.5 -> RoundaboutDirection.RIGHT
            t >= 112.5 && t < 157.5 -> RoundaboutDirection.SHARP_RIGHT
            t >= -67.5 && t < -22.5 -> RoundaboutDirection.SLIGHT_LEFT
            t >= -112.5 && t < -67.5 -> RoundaboutDirection.LEFT
            t >= -157.5 && t < -112.5 -> RoundaboutDirection.SHARP_LEFT
            else -> RoundaboutDirection.U_TURN
        }
    }
}
