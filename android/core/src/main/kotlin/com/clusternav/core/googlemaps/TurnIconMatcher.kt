package com.clusternav.core.googlemaps

import com.clusternav.core.guidance.DrivingSide
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.protocol.RoundaboutDirection
import kotlinx.serialization.Serializable
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

@Serializable
data class TurnIconLabel(
    val maneuver: Maneuver,
    val roundaboutExit: Int? = null,
    val roundaboutDirection: RoundaboutDirection? = null
)

@Serializable
data class TurnIconTemplate(
    val hash: String,
    val bitsHex: String,
    val label: TurnIconLabel,
    val createdAtMs: Long = 0L
)

data class IconMatchResult(
    val label: TurnIconLabel,
    val score: Double,
    val source: Source,
    val matchedHash: String? = null
) {
    enum class Source {
        USER_EXACT,
        USER_SHAPE,
        BUILTIN_SHAPE
    }
}

/**
 * Clean-room turn-arrow shape matcher using procedural geometric archetypes and
 * owner-labelled templates captured on the phone. Contains zero external or AGPL icon tables.
 */
class TurnIconMatcher(
    private val userTemplates: List<Pair<TurnIconGlyph, TurnIconTemplate>> = emptyList(),
    private val builtInTemplates: List<Pair<TurnIconGlyph, TurnIconLabel>> = defaultBuiltIns
) {
    private val userByHash = userTemplates.associateBy { it.second.hash }

    private sealed class ShapeOutcome {
        data class Hit(val label: TurnIconLabel, val hash: String?, val score: Double) : ShapeOutcome()
        data object Ambiguous : ShapeOutcome()
        data object Miss : ShapeOutcome()
    }

    fun match(glyph: TurnIconGlyph, drivingSide: DrivingSide? = null): IconMatchResult? {
        val eligibleUser = userTemplates.filter { matchesDrivingSide(it.second.label, drivingSide) }
        val eligibleBuiltIn = builtInTemplates.filter { matchesDrivingSide(it.second, drivingSide) }

        userByHash[glyph.hash]?.takeIf { matchesDrivingSide(it.second.label, drivingSide) }?.let { (tmplGlyph, tmpl) ->
            val opp = opposite(tmpl.label)
            if (opp != null && !skipOppositeMirrorCheck(tmpl.label, drivingSide)) {
                val mirroredScore = glyph.mirroredHorizontally().iou(tmplGlyph, maxShift = 1)
                if (1.0 - mirroredScore < OPPOSITE_SIDE_MARGIN) {
                    return null
                }
                val oppUserScore = eligibleUser
                    .filter { it.second.label == opp }
                    .maxOfOrNull { glyph.iou(it.first, maxShift = 1) } ?: 0.0
                val oppBuiltInScore = eligibleBuiltIn
                    .filter { it.second == opp }
                    .maxOfOrNull { glyph.iou(it.first, maxShift = 1) } ?: 0.0
                if (oppBuiltInScore >= BUILTIN_SHAPE_THRESHOLD ||
                    oppUserScore >= USER_SHAPE_THRESHOLD ||
                    1.0 - maxOf(oppUserScore, oppBuiltInScore) < OPPOSITE_SIDE_MARGIN
                ) {
                    return null
                }
            }
            return IconMatchResult(
                label = tmpl.label,
                score = 1.0,
                source = IconMatchResult.Source.USER_EXACT,
                matchedHash = tmpl.hash
            )
        }

        if (eligibleUser.isNotEmpty()) {
            when (
                val outcome = bestWithMargin(
                    candidates = eligibleUser.map { it.first to (it.second.label to it.second.hash) },
                    glyph = glyph,
                    threshold = USER_SHAPE_THRESHOLD,
                    minMargin = USER_SHAPE_MARGIN,
                    extraOppositeCandidates = eligibleBuiltIn,
                    drivingSide = drivingSide
                )
            ) {
                is ShapeOutcome.Hit -> return IconMatchResult(
                    label = outcome.label,
                    score = outcome.score,
                    source = IconMatchResult.Source.USER_SHAPE,
                    matchedHash = outcome.hash
                )
                ShapeOutcome.Ambiguous -> return null
                ShapeOutcome.Miss -> Unit
            }
        }

        return when (
            val outcome = bestWithMargin(
                candidates = eligibleBuiltIn.map { it.first to (it.second to null) },
                glyph = glyph,
                threshold = BUILTIN_SHAPE_THRESHOLD,
                minMargin = BUILTIN_SHAPE_MARGIN,
                drivingSide = drivingSide
            )
        ) {
            is ShapeOutcome.Hit -> IconMatchResult(
                label = outcome.label,
                score = outcome.score,
                source = IconMatchResult.Source.BUILTIN_SHAPE,
                matchedHash = null
            )
            ShapeOutcome.Ambiguous, ShapeOutcome.Miss -> null
        }
    }

    private fun matchesDrivingSide(label: TurnIconLabel, drivingSide: DrivingSide?): Boolean = when {
        drivingSide == null -> true
        label.maneuver == Maneuver.ROUNDABOUT_CLOCKWISE -> drivingSide == DrivingSide.LEFT
        label.maneuver == Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE -> drivingSide == DrivingSide.RIGHT
        else -> true
    }

    private fun skipOppositeMirrorCheck(label: TurnIconLabel, drivingSide: DrivingSide?): Boolean =
        drivingSide != null &&
            (label.maneuver == Maneuver.ROUNDABOUT_CLOCKWISE || label.maneuver == Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE) &&
            (label.roundaboutDirection == null || label.roundaboutDirection == RoundaboutDirection.STRAIGHT)

    private fun bestWithMargin(
        candidates: List<Pair<TurnIconGlyph, Pair<TurnIconLabel, String?>>>,
        glyph: TurnIconGlyph,
        threshold: Double,
        minMargin: Double,
        extraOppositeCandidates: List<Pair<TurnIconGlyph, TurnIconLabel>> = emptyList(),
        drivingSide: DrivingSide? = null
    ): ShapeOutcome {
        var bestScore = -1.0
        var bestLabel: TurnIconLabel? = null
        var bestHash: String? = null
        var bestTemplateGlyph: TurnIconGlyph? = null
        val bestByLabel = HashMap<TurnIconLabel, Double>()

        for ((templateGlyph, meta) in candidates) {
            val (label, hash) = meta
            val score = glyph.iou(templateGlyph, maxShift = 1)
            val prev = bestByLabel[label] ?: -1.0
            if (score > prev) bestByLabel[label] = score
            if (score > bestScore) {
                bestScore = score
                bestLabel = label
                bestHash = hash
                bestTemplateGlyph = templateGlyph
            }
        }
        val chosen = bestLabel ?: return ShapeOutcome.Miss
        if (bestScore < threshold) return ShapeOutcome.Miss
        val second = bestByLabel.entries
            .filter { it.key != chosen }
            .maxOfOrNull { it.value } ?: 0.0
        if (bestScore - second < minMargin) return ShapeOutcome.Ambiguous

        val opp = opposite(chosen)
        if (opp != null && !skipOppositeMirrorCheck(chosen, drivingSide)) {
            val oppUserScore = bestByLabel[opp] ?: 0.0
            val oppExtraScore = extraOppositeCandidates
                .filter { it.second == opp }
                .maxOfOrNull { glyph.iou(it.first, maxShift = 1) } ?: 0.0
            val oppScore = maxOf(oppUserScore, oppExtraScore)
            if (bestScore - oppScore < OPPOSITE_SIDE_MARGIN) return ShapeOutcome.Ambiguous
            if (bestTemplateGlyph != null) {
                val mirroredScore = glyph.mirroredHorizontally().iou(bestTemplateGlyph, maxShift = 1)
                if (bestScore - mirroredScore < OPPOSITE_SIDE_MARGIN) return ShapeOutcome.Ambiguous
            }
        }
        return ShapeOutcome.Hit(chosen, bestHash, bestScore)
    }

    companion object {
        const val USER_SHAPE_THRESHOLD = 0.80
        const val USER_SHAPE_MARGIN = 0.08
        const val BUILTIN_SHAPE_THRESHOLD = 0.72
        const val BUILTIN_SHAPE_MARGIN = 0.10
        const val OPPOSITE_SIDE_MARGIN = 0.18

        fun opposite(label: TurnIconLabel): TurnIconLabel? {
            val oppManeuver = when (label.maneuver) {
                Maneuver.TURN_LEFT -> Maneuver.TURN_RIGHT
                Maneuver.TURN_RIGHT -> Maneuver.TURN_LEFT
                Maneuver.SLIGHT_LEFT -> Maneuver.SLIGHT_RIGHT
                Maneuver.SLIGHT_RIGHT -> Maneuver.SLIGHT_LEFT
                Maneuver.SHARP_LEFT -> Maneuver.SHARP_RIGHT
                Maneuver.SHARP_RIGHT -> Maneuver.SHARP_LEFT
                Maneuver.U_TURN_LEFT -> Maneuver.U_TURN_RIGHT
                Maneuver.U_TURN_RIGHT -> Maneuver.U_TURN_LEFT
                Maneuver.KEEP_LEFT -> Maneuver.KEEP_RIGHT
                Maneuver.KEEP_RIGHT -> Maneuver.KEEP_LEFT
                Maneuver.FORK_LEFT -> Maneuver.FORK_RIGHT
                Maneuver.FORK_RIGHT -> Maneuver.FORK_LEFT
                Maneuver.RAMP_LEFT -> Maneuver.RAMP_RIGHT
                Maneuver.RAMP_RIGHT -> Maneuver.RAMP_LEFT
                Maneuver.ROUNDABOUT_CLOCKWISE -> Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE
                Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE -> Maneuver.ROUNDABOUT_CLOCKWISE
                else -> return null
            }
            val oppDir = when (label.roundaboutDirection) {
                RoundaboutDirection.LEFT -> RoundaboutDirection.RIGHT
                RoundaboutDirection.RIGHT -> RoundaboutDirection.LEFT
                RoundaboutDirection.SLIGHT_LEFT -> RoundaboutDirection.SLIGHT_RIGHT
                RoundaboutDirection.SLIGHT_RIGHT -> RoundaboutDirection.SLIGHT_LEFT
                RoundaboutDirection.SHARP_LEFT -> RoundaboutDirection.SHARP_RIGHT
                RoundaboutDirection.SHARP_RIGHT -> RoundaboutDirection.SHARP_LEFT
                else -> label.roundaboutDirection
            }
            return TurnIconLabel(oppManeuver, label.roundaboutExit, oppDir)
        }

        private val defaultBuiltIns: List<Pair<TurnIconGlyph, TurnIconLabel>> by lazy {
            buildGeometricArchetypes()
        }

        fun default(): TurnIconMatcher = TurnIconMatcher()

        fun withUserTemplates(templates: List<TurnIconTemplate>): TurnIconMatcher {
            val loaded = templates.mapNotNull { tmpl ->
                TurnIconGlyph.fromHexBits(tmpl.bitsHex, tmpl.hash)?.let { it to tmpl }
            }
            return TurnIconMatcher(userTemplates = loaded)
        }

        private class Canvas(private val size: Int = 64) {
            val pixels = IntArray(size * size)

            fun segment(x0: Double, y0: Double, x1: Double, y1: Double, radius: Double) {
                val dx = x1 - x0
                val dy = y1 - y0
                val lenSq = dx * dx + dy * dy
                val px0 = x0 * size
                val py0 = y0 * size
                val pdx = dx * size
                val pdy = dy * size
                val pLenSq = lenSq * size * size
                val pr = radius * size
                for (y in 0 until size) {
                    for (x in 0 until size) {
                        val t = if (pLenSq == 0.0) 0.0 else (((x - px0) * pdx + (y - py0) * pdy) / pLenSq).coerceIn(0.0, 1.0)
                        val cx = px0 + t * pdx
                        val cy = py0 + t * pdy
                        if (hypot(x - cx, y - cy) <= pr) {
                            pixels[y * size + x] = 0xFFFFFFFF.toInt()
                        }
                    }
                }
            }

            fun circle(cx: Double, cy: Double, radius: Double, hollowRadius: Double = 0.0) {
                val pcx = cx * size
                val pcy = cy * size
                val pr = radius * size
                val hr = hollowRadius * size
                for (y in 0 until size) {
                    for (x in 0 until size) {
                        val d = hypot(x - pcx, y - pcy)
                        if (d <= pr && d >= hr) {
                            pixels[y * size + x] = 0xFFFFFFFF.toInt()
                        }
                    }
                }
            }

            fun arc(cx: Double, cy: Double, r: Double, startRad: Double, endRad: Double, stroke: Double, steps: Int = 32) {
                var px = cx + r * cos(startRad)
                var py = cy + r * sin(startRad)
                for (i in 1..steps) {
                    val t = startRad + (endRad - startRad) * (i.toDouble() / steps)
                    val nx = cx + r * cos(t)
                    val ny = cy + r * sin(t)
                    segment(px, py, nx, ny, stroke)
                    px = nx
                    py = ny
                }
            }

            fun filledTriangle(x0: Double, y0: Double, x1: Double, y1: Double, x2: Double, y2: Double) {
                fun edge(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double =
                    (px - bx) * (ay - by) - (ax - bx) * (py - by)
                val sx0 = x0 * size; val sy0 = y0 * size
                val sx1 = x1 * size; val sy1 = y1 * size
                val sx2 = x2 * size; val sy2 = y2 * size
                for (y in 0 until size) {
                    for (x in 0 until size) {
                        val px = x + 0.5
                        val py = y + 0.5
                        val d1 = edge(px, py, sx0, sy0, sx1, sy1)
                        val d2 = edge(px, py, sx1, sy1, sx2, sy2)
                        val d3 = edge(px, py, sx2, sy2, sx0, sy0)
                        val hasNeg = (d1 < 0.0) || (d2 < 0.0) || (d3 < 0.0)
                        val hasPos = (d1 > 0.0) || (d2 > 0.0) || (d3 > 0.0)
                        if (!(hasNeg && hasPos)) {
                            pixels[y * size + x] = 0xFFFFFFFF.toInt()
                        }
                    }
                }
            }

            fun filledTeardrop(cx: Double, cy: Double, radius: Double, tipX: Double, tipY: Double) {
                circle(cx, cy, radius)
                filledTriangle(cx - radius * 0.93, cy + radius * 0.40, cx + radius * 0.93, cy + radius * 0.40, tipX, tipY)
            }

            fun toGlyph(): TurnIconGlyph? = TurnIconGlyph.fromArgb(size, size, pixels)
        }

        private fun archetype(
            maneuver: Maneuver,
            roundaboutDirection: RoundaboutDirection? = null,
            draw: Canvas.() -> Unit
        ): Pair<TurnIconGlyph, TurnIconLabel>? {
            val canvas = Canvas(64)
            canvas.draw()
            return canvas.toGlyph()?.let { it to TurnIconLabel(maneuver, roundaboutDirection = roundaboutDirection) }
        }

        private fun buildGeometricArchetypes(): List<Pair<TurnIconGlyph, TurnIconLabel>> = listOfNotNull(
            // Straight: solid stem + filled triangle head.
            archetype(Maneuver.STRAIGHT) {
                segment(0.50, 0.86, 0.50, 0.35, 0.065)
                filledTriangle(0.50, 0.15, 0.26, 0.41, 0.74, 0.41)
            },
            // Straight: dashed-stem departure indicator matching observed tablet capture cb0bd0367e5a0e8d.
            archetype(Maneuver.STRAIGHT) {
                segment(0.50, 0.16, 0.28, 0.40, 0.06)
                segment(0.50, 0.16, 0.72, 0.40, 0.06)
                segment(0.50, 0.20, 0.50, 0.62, 0.055)
                segment(0.50, 0.73, 0.50, 0.78, 0.055)
                segment(0.50, 0.87, 0.50, 0.92, 0.055)
            },
            // Turn left: short right stem, rounded elbow, long top bar, large filled head (from tablet live capture).
            archetype(Maneuver.TURN_LEFT) {
                segment(0.74, 0.82, 0.74, 0.44, 0.065)
                arc(0.58, 0.44, 0.16, 0.0, -PI / 2.0, 0.065)
                segment(0.58, 0.28, 0.36, 0.28, 0.065)
                filledTriangle(0.15, 0.28, 0.41, 0.09, 0.41, 0.47)
            },
            archetype(Maneuver.TURN_LEFT) {
                // Tight L-corner variant.
                segment(0.66, 0.85, 0.66, 0.36, 0.07)
                segment(0.66, 0.36, 0.28, 0.36, 0.07)
                filledTriangle(0.16, 0.36, 0.40, 0.17, 0.40, 0.55)
            },
            // Turn right: exact horizontal mirror of turn left.
            archetype(Maneuver.TURN_RIGHT) {
                segment(0.26, 0.82, 0.26, 0.44, 0.065)
                arc(0.42, 0.44, 0.16, PI, PI * 1.5, 0.065)
                segment(0.42, 0.28, 0.64, 0.28, 0.065)
                filledTriangle(0.85, 0.28, 0.59, 0.09, 0.59, 0.47)
            },
            archetype(Maneuver.TURN_RIGHT) {
                segment(0.34, 0.85, 0.34, 0.36, 0.07)
                segment(0.34, 0.36, 0.72, 0.36, 0.07)
                filledTriangle(0.84, 0.36, 0.60, 0.17, 0.60, 0.55)
            },
            archetype(Maneuver.SLIGHT_LEFT) {
                segment(0.62, 0.86, 0.62, 0.54, 0.065)
                segment(0.62, 0.54, 0.32, 0.26, 0.065)
                filledTriangle(0.20, 0.15, 0.47, 0.20, 0.24, 0.42)
            },
            archetype(Maneuver.SLIGHT_RIGHT) {
                segment(0.38, 0.86, 0.38, 0.54, 0.065)
                segment(0.38, 0.54, 0.68, 0.26, 0.065)
                filledTriangle(0.80, 0.15, 0.53, 0.20, 0.76, 0.42)
            },
            archetype(Maneuver.SHARP_LEFT) {
                segment(0.68, 0.85, 0.68, 0.28, 0.065)
                segment(0.68, 0.28, 0.30, 0.60, 0.065)
                filledTriangle(0.18, 0.72, 0.25, 0.43, 0.46, 0.66)
            },
            archetype(Maneuver.SHARP_RIGHT) {
                segment(0.32, 0.85, 0.32, 0.28, 0.065)
                segment(0.32, 0.28, 0.70, 0.60, 0.065)
                filledTriangle(0.82, 0.72, 0.75, 0.43, 0.54, 0.66)
            },
            archetype(Maneuver.U_TURN_LEFT) {
                segment(0.69, 0.85, 0.69, 0.36, 0.062)
                arc(0.50, 0.36, 0.19, 0.0, -PI, 0.062)
                segment(0.31, 0.36, 0.31, 0.61, 0.062)
                filledTriangle(0.31, 0.84, 0.12, 0.57, 0.50, 0.57)
            },
            archetype(Maneuver.U_TURN_RIGHT) {
                segment(0.31, 0.85, 0.31, 0.36, 0.062)
                arc(0.50, 0.36, 0.19, PI, 0.0, 0.062)
                segment(0.69, 0.36, 0.69, 0.61, 0.062)
                filledTriangle(0.69, 0.84, 0.50, 0.57, 0.88, 0.57)
            },
            archetype(Maneuver.KEEP_LEFT) {
                segment(0.52, 0.86, 0.52, 0.52, 0.062)
                segment(0.52, 0.52, 0.72, 0.32, 0.042)
                segment(0.52, 0.52, 0.31, 0.30, 0.062)
                filledTriangle(0.19, 0.17, 0.45, 0.21, 0.23, 0.44)
            },
            archetype(Maneuver.KEEP_RIGHT) {
                segment(0.48, 0.86, 0.48, 0.52, 0.062)
                segment(0.48, 0.52, 0.28, 0.32, 0.042)
                segment(0.48, 0.52, 0.69, 0.30, 0.062)
                filledTriangle(0.81, 0.17, 0.55, 0.21, 0.77, 0.44)
            },
            archetype(Maneuver.MERGE) {
                segment(0.28, 0.85, 0.50, 0.54, 0.062)
                segment(0.72, 0.85, 0.50, 0.54, 0.062)
                segment(0.50, 0.54, 0.50, 0.30, 0.065)
                filledTriangle(0.50, 0.14, 0.28, 0.38, 0.72, 0.38)
            },
            // Arrival: filled teardrop pin (plus hollow-centre variant).
            archetype(Maneuver.ARRIVAL) {
                filledTeardrop(0.50, 0.35, 0.23, 0.50, 0.86)
            },
            archetype(Maneuver.ARRIVAL) {
                circle(0.50, 0.36, 0.22, hollowRadius = 0.09)
                segment(0.32, 0.48, 0.50, 0.84, 0.07)
                segment(0.68, 0.48, 0.50, 0.84, 0.07)
            },
            // Roundabout CW (left-hand traffic): thin ring, thicker active path & outward arrowhead.
            archetype(Maneuver.ROUNDABOUT_CLOCKWISE, RoundaboutDirection.LEFT) {
                arc(0.50, 0.52, 0.21, 0.0, 2.0 * PI, 0.040)
                segment(0.50, 0.90, 0.50, 0.73, 0.062)
                arc(0.50, 0.52, 0.21, PI / 2.0, PI, 0.065)
                segment(0.29, 0.52, 0.22, 0.52, 0.062)
                filledTriangle(0.07, 0.52, 0.26, 0.36, 0.26, 0.68)
            },
            archetype(Maneuver.ROUNDABOUT_CLOCKWISE, RoundaboutDirection.STRAIGHT) {
                arc(0.50, 0.54, 0.20, 0.0, 2.0 * PI, 0.040)
                segment(0.50, 0.90, 0.50, 0.74, 0.062)
                arc(0.50, 0.54, 0.20, PI / 2.0, 1.5 * PI, 0.065)
                segment(0.50, 0.34, 0.50, 0.26, 0.062)
                filledTriangle(0.50, 0.10, 0.34, 0.29, 0.66, 0.29)
            },
            // Roundabout CCW (right-hand traffic): exact horizontal mirror of CW.
            archetype(Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE, RoundaboutDirection.RIGHT) {
                arc(0.50, 0.52, 0.21, 0.0, 2.0 * PI, 0.040)
                segment(0.50, 0.90, 0.50, 0.73, 0.062)
                arc(0.50, 0.52, 0.21, PI / 2.0, 0.0, 0.065)
                segment(0.71, 0.52, 0.78, 0.52, 0.062)
                filledTriangle(0.93, 0.52, 0.74, 0.36, 0.74, 0.68)
            },
            archetype(Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE, RoundaboutDirection.STRAIGHT) {
                arc(0.50, 0.54, 0.20, 0.0, 2.0 * PI, 0.040)
                segment(0.50, 0.90, 0.50, 0.74, 0.062)
                arc(0.50, 0.54, 0.20, PI / 2.0, -0.5 * PI, 0.065)
                segment(0.50, 0.34, 0.50, 0.26, 0.062)
                filledTriangle(0.50, 0.10, 0.34, 0.29, 0.66, 0.29)
            }
        )
    }
}
