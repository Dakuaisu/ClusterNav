package com.clusternav.core.googlemaps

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

    fun match(glyph: TurnIconGlyph): IconMatchResult? {
        userByHash[glyph.hash]?.let { (_, tmpl) ->
            return IconMatchResult(
                label = tmpl.label,
                score = 1.0,
                source = IconMatchResult.Source.USER_EXACT,
                matchedHash = tmpl.hash
            )
        }

        if (userTemplates.isNotEmpty()) {
            bestWithMargin(
                candidates = userTemplates.map { it.first to (it.second.label to it.second.hash) },
                glyph = glyph,
                threshold = USER_SHAPE_THRESHOLD,
                minMargin = USER_SHAPE_MARGIN
            )?.let { (label, hash, score) ->
                return IconMatchResult(
                    label = label,
                    score = score,
                    source = IconMatchResult.Source.USER_SHAPE,
                    matchedHash = hash
                )
            }
        }

        bestWithMargin(
            candidates = builtInTemplates.map { it.first to (it.second to null) },
            glyph = glyph,
            threshold = BUILTIN_SHAPE_THRESHOLD,
            minMargin = BUILTIN_SHAPE_MARGIN
        )?.let { (label, _, score) ->
            return IconMatchResult(
                label = label,
                score = score,
                source = IconMatchResult.Source.BUILTIN_SHAPE,
                matchedHash = null
            )
        }

        return null
    }

    private fun bestWithMargin(
        candidates: List<Pair<TurnIconGlyph, Pair<TurnIconLabel, String?>>>,
        glyph: TurnIconGlyph,
        threshold: Double,
        minMargin: Double
    ): Triple<TurnIconLabel, String?, Double>? {
        var bestScore = -1.0
        var bestLabel: TurnIconLabel? = null
        var bestHash: String? = null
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
            }
        }
        val chosen = bestLabel ?: return null
        if (bestScore < threshold) return null
        val second = bestByLabel.entries
            .filter { it.key != chosen }
            .maxOfOrNull { it.value } ?: 0.0
        if (bestScore - second < minMargin) return null
        return Triple(chosen, bestHash, bestScore)
    }

    companion object {
        const val USER_SHAPE_THRESHOLD = 0.80
        const val USER_SHAPE_MARGIN = 0.08
        const val BUILTIN_SHAPE_THRESHOLD = 0.72
        const val BUILTIN_SHAPE_MARGIN = 0.10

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

            fun arc(cx: Double, cy: Double, r: Double, startRad: Double, endRad: Double, stroke: Double, steps: Int = 24) {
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

            fun toGlyph(): TurnIconGlyph? = TurnIconGlyph.fromArgb(size, size, pixels)
        }

        private fun archetype(maneuver: Maneuver, draw: Canvas.() -> Unit): Pair<TurnIconGlyph, TurnIconLabel>? {
            val canvas = Canvas(64)
            canvas.draw()
            return canvas.toGlyph()?.let { it to TurnIconLabel(maneuver) }
        }

        private fun buildGeometricArchetypes(): List<Pair<TurnIconGlyph, TurnIconLabel>> = listOfNotNull(
            archetype(Maneuver.STRAIGHT) {
                segment(0.50, 0.85, 0.50, 0.22, 0.075)
                segment(0.50, 0.16, 0.31, 0.35, 0.07)
                segment(0.50, 0.16, 0.69, 0.35, 0.07)
            },
            archetype(Maneuver.STRAIGHT) {
                // Clean-room dashed-stem straight arrow (e.g. departure indicator with separated lower dots/dashes).
                segment(0.50, 0.16, 0.28, 0.40, 0.06)
                segment(0.50, 0.16, 0.72, 0.40, 0.06)
                segment(0.50, 0.20, 0.50, 0.62, 0.055)
                segment(0.50, 0.73, 0.50, 0.78, 0.055)
                segment(0.50, 0.87, 0.50, 0.92, 0.055)
            },
            archetype(Maneuver.TURN_LEFT) {
                segment(0.62, 0.85, 0.62, 0.40, 0.075)
                segment(0.62, 0.40, 0.24, 0.40, 0.075)
                segment(0.20, 0.40, 0.36, 0.24, 0.07)
                segment(0.20, 0.40, 0.36, 0.56, 0.07)
            },
            archetype(Maneuver.TURN_RIGHT) {
                segment(0.38, 0.85, 0.38, 0.40, 0.075)
                segment(0.38, 0.40, 0.76, 0.40, 0.075)
                segment(0.80, 0.40, 0.64, 0.24, 0.07)
                segment(0.80, 0.40, 0.64, 0.56, 0.07)
            },
            archetype(Maneuver.SLIGHT_LEFT) {
                segment(0.60, 0.86, 0.60, 0.54, 0.07)
                segment(0.60, 0.54, 0.30, 0.24, 0.07)
                segment(0.26, 0.20, 0.49, 0.22, 0.065)
                segment(0.26, 0.20, 0.28, 0.43, 0.065)
            },
            archetype(Maneuver.SLIGHT_RIGHT) {
                segment(0.40, 0.86, 0.40, 0.54, 0.07)
                segment(0.40, 0.54, 0.70, 0.24, 0.07)
                segment(0.74, 0.20, 0.51, 0.22, 0.065)
                segment(0.74, 0.20, 0.72, 0.43, 0.065)
            },
            archetype(Maneuver.SHARP_LEFT) {
                segment(0.66, 0.84, 0.66, 0.28, 0.07)
                segment(0.66, 0.28, 0.24, 0.64, 0.07)
                segment(0.20, 0.68, 0.25, 0.44, 0.065)
                segment(0.20, 0.68, 0.44, 0.66, 0.065)
            },
            archetype(Maneuver.SHARP_RIGHT) {
                segment(0.34, 0.84, 0.34, 0.28, 0.07)
                segment(0.34, 0.28, 0.76, 0.64, 0.07)
                segment(0.80, 0.68, 0.75, 0.44, 0.065)
                segment(0.80, 0.68, 0.56, 0.66, 0.065)
            },
            archetype(Maneuver.U_TURN_LEFT) {
                segment(0.68, 0.86, 0.68, 0.40, 0.07)
                arc(0.50, 0.40, 0.18, 0.0, -PI, 0.07)
                segment(0.32, 0.40, 0.32, 0.72, 0.07)
                segment(0.32, 0.78, 0.17, 0.61, 0.065)
                segment(0.32, 0.78, 0.47, 0.61, 0.065)
            },
            archetype(Maneuver.U_TURN_RIGHT) {
                segment(0.32, 0.86, 0.32, 0.40, 0.07)
                arc(0.50, 0.40, 0.18, PI, 0.0, 0.07)
                segment(0.68, 0.40, 0.68, 0.72, 0.07)
                segment(0.68, 0.78, 0.53, 0.61, 0.065)
                segment(0.68, 0.78, 0.83, 0.61, 0.065)
            },
            archetype(Maneuver.KEEP_LEFT) {
                segment(0.52, 0.86, 0.52, 0.50, 0.07)
                segment(0.52, 0.50, 0.28, 0.24, 0.07)
                segment(0.24, 0.20, 0.46, 0.21, 0.065)
                segment(0.24, 0.20, 0.25, 0.42, 0.065)
                segment(0.52, 0.50, 0.74, 0.28, 0.04)
            },
            archetype(Maneuver.KEEP_RIGHT) {
                segment(0.48, 0.86, 0.48, 0.50, 0.07)
                segment(0.48, 0.50, 0.72, 0.24, 0.07)
                segment(0.76, 0.20, 0.54, 0.21, 0.065)
                segment(0.76, 0.20, 0.75, 0.42, 0.065)
                segment(0.48, 0.50, 0.26, 0.28, 0.04)
            },
            archetype(Maneuver.MERGE) {
                segment(0.28, 0.84, 0.50, 0.52, 0.065)
                segment(0.72, 0.84, 0.50, 0.52, 0.065)
                segment(0.50, 0.52, 0.50, 0.22, 0.07)
                segment(0.50, 0.16, 0.33, 0.33, 0.065)
                segment(0.50, 0.16, 0.67, 0.33, 0.065)
            },
            archetype(Maneuver.ARRIVAL) {
                circle(0.50, 0.36, 0.22, hollowRadius = 0.09)
                segment(0.32, 0.48, 0.50, 0.84, 0.07)
                segment(0.68, 0.48, 0.50, 0.84, 0.07)
            }
        )
    }
}
