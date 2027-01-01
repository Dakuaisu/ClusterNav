package com.clusternav.core.googlemaps

import com.clusternav.core.domain.NavigationState
import com.clusternav.core.guidance.DrivingSide
import com.clusternav.core.protocol.Maneuver
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TurnIconMatcherTests {

    private fun renderBitmap(
        width: Int,
        height: Int,
        fgColor: Int = 0xFFFFFFFF.toInt(),
        bgColor: Int = 0x00000000,
        draw: (set: (Int, Int) -> Unit) -> Unit
    ): IntArray {
        val pixels = IntArray(width * height) { bgColor }
        draw { x, y ->
            if (x in 0 until width && y in 0 until height) {
                pixels[y * width + x] = fgColor
            }
        }
        return pixels
    }

    private fun drawLine(w: Int, h: Int, x0: Double, y0: Double, x1: Double, y1: Double, r: Double, set: (Int, Int) -> Unit) {
        val dx = x1 - x0
        val dy = y1 - y0
        val lenSq = dx * dx + dy * dy
        for (y in 0 until h) {
            for (x in 0 until w) {
                val t = if (lenSq == 0.0) 0.0 else (((x - x0) * dx + (y - y0) * dy) / lenSq).coerceIn(0.0, 1.0)
                val px = x0 + t * dx
                val py = y0 + t * dy
                val d = kotlin.math.hypot(x - px, y - py)
                if (d <= r) set(x, y)
            }
        }
    }

    private fun makeLeftArrow(size: Int = 64, fg: Int = 0xFFFFFFFF.toInt(), bg: Int = 0x00000000): IntArray =
        renderBitmap(size, size, fg, bg) { set ->
            val s = size.toDouble()
            drawLine(size, size, s * 0.62, s * 0.85, s * 0.62, s * 0.40, s * 0.075, set)
            drawLine(size, size, s * 0.62, s * 0.40, s * 0.24, s * 0.40, s * 0.075, set)
            drawLine(size, size, s * 0.20, s * 0.40, s * 0.36, s * 0.24, s * 0.07, set)
            drawLine(size, size, s * 0.20, s * 0.40, s * 0.36, s * 0.56, s * 0.07, set)
        }

    private fun makeRightArrow(size: Int = 64, fg: Int = 0xFFFFFFFF.toInt(), bg: Int = 0x00000000): IntArray =
        renderBitmap(size, size, fg, bg) { set ->
            val s = size.toDouble()
            drawLine(size, size, s * 0.38, s * 0.85, s * 0.38, s * 0.40, s * 0.075, set)
            drawLine(size, size, s * 0.38, s * 0.40, s * 0.76, s * 0.40, s * 0.075, set)
            drawLine(size, size, s * 0.80, s * 0.40, s * 0.64, s * 0.24, s * 0.07, set)
            drawLine(size, size, s * 0.80, s * 0.40, s * 0.64, s * 0.56, s * 0.07, set)
        }

    private fun makeUnknownBlob(size: Int = 64): IntArray =
        renderBitmap(size, size) { set ->
            for (y in size / 4 until size * 3 / 4) {
                for (x in size / 4 until size * 3 / 4) {
                    if ((x + y) % 3 != 0) set(x, y)
                }
            }
        }

    @Test
    fun rejectsBlankAndSolidImages() {
        assertNull(TurnIconGlyph.fromArgb(24, 24, IntArray(24 * 24) { 0x00000000 }))
        assertNull(TurnIconGlyph.fromArgb(24, 24, IntArray(24 * 24) { 0xFF00AA00.toInt() }))
    }

    @Test
    fun matchesLeftAndRightWithoutMirroringAndHandlesOpaqueBackgrounds() {
        val leftTransparent = TurnIconGlyph.fromArgb(64, 64, makeLeftArrow(64))!!
        val leftOpaque = TurnIconGlyph.fromArgb(64, 64, makeLeftArrow(64, fg = 0xFFFFFFFF.toInt(), bg = 0xFF0F6B4E.toInt()))!!
        val rightTransparent = TurnIconGlyph.fromArgb(64, 64, makeRightArrow(64))!!

        assertEquals(leftTransparent.hash, leftOpaque.hash)
        assertNotEquals(leftTransparent.hash, rightTransparent.hash)

        val matcher = TurnIconMatcher.default()
        val matchLeft = matcher.match(leftTransparent)
        val matchRight = matcher.match(rightTransparent)
        assertNotNull(matchLeft)
        assertNotNull(matchRight)
        assertEquals(Maneuver.TURN_LEFT, matchLeft!!.label.maneuver)
        assertEquals(Maneuver.TURN_RIGHT, matchRight!!.label.maneuver)
        assertTrue(leftTransparent.iou(rightTransparent, maxShift = 1) < 0.72)
    }

    @Test
    fun unknownShapeReturnsNullAndParserClearsInsteadOfGuessing() {
        val blob = TurnIconGlyph.fromArgb(64, 64, makeUnknownBlob(64))!!
        val matcher = TurnIconMatcher.default()
        assertNull(matcher.match(blob))

        val parsed = GoogleMapsNotificationParser.parse(
            RawNavigationNotification(
                packageName = GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE,
                postedAtWallMs = 1_767_000_000_000L,
                isOngoing = true,
                title = "100 m",
                text = "High St towards Blah",
                subText = "13 min · 4.6 km · 11:55 ETA",
                iconGlyph = blob
            ),
            drivingSide = DrivingSide.LEFT,
            iconMatcher = matcher
        )
        assertEquals(GoogleMapsParseResult.Clear(GoogleMapsClearCause.UNRECOGNIZED_MANEUVER), parsed)
    }

    @Test
    fun userTemplateOverridesBuiltInAndMatchesExactHashAndShiftedShape() {
        val asymmetricUnknown = TurnIconGlyph.fromArgb(
            64,
            64,
            renderBitmap(64, 64) { set ->
                // Clearly asymmetric unknown glyph (not a symmetric square, not matching any built-in arrow)
                drawLine(64, 64, 14.0, 52.0, 14.0, 14.0, 4.5, set)
                drawLine(64, 64, 14.0, 14.0, 46.0, 24.0, 4.5, set)
                drawLine(64, 64, 46.0, 24.0, 34.0, 50.0, 4.5, set)
                drawLine(64, 64, 14.0, 46.0, 24.0, 52.0, 3.5, set)
            }
        )!!
        val template = TurnIconTemplate(
            hash = asymmetricUnknown.hash,
            bitsHex = asymmetricUnknown.toHexBits(),
            label = TurnIconLabel(Maneuver.ROUNDABOUT_CLOCKWISE, roundaboutExit = 2),
            createdAtMs = 1000L
        )
        val matcher = TurnIconMatcher.withUserTemplates(listOf(template))
        val exact = matcher.match(asymmetricUnknown)
        assertNotNull(exact)
        assertEquals(IconMatchResult.Source.USER_EXACT, exact!!.source)
        assertEquals(Maneuver.ROUNDABOUT_CLOCKWISE, exact.label.maneuver)
        assertEquals(2, exact.label.roundaboutExit)

        val parsed = GoogleMapsNotificationParser.parse(
            RawNavigationNotification(
                packageName = GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE,
                postedAtWallMs = 1_767_000_000_000L,
                isOngoing = true,
                title = "100 m",
                text = "High St towards Blah",
                subText = "13 min · 4.6 km · 11:55 ETA",
                iconGlyph = asymmetricUnknown
            ),
            drivingSide = DrivingSide.LEFT,
            iconMatcher = matcher
        ) as GoogleMapsParseResult.Turn
        assertEquals(NavigationState.Active, parsed.parsed.state)
        assertEquals(100, parsed.parsed.step?.distanceMetres)
        assertEquals(Maneuver.ROUNDABOUT_CLOCKWISE, parsed.parsed.step?.maneuver)
        assertEquals(2, parsed.parsed.step?.roundaboutExit)
        assertEquals("High St towards Blah", parsed.parsed.step?.roadText)
        assertEquals(4_600, parsed.parsed.remainingMetres)
        assertEquals(780, parsed.parsed.remainingSeconds)
    }

    @Test
    fun matchesDashedStemStraightArrowFromRealGoogleMaps2646() {
        val observed = TurnIconGlyph.fromHexBits(
            hex = "000000001800003c00007e0000ff0080ff01c0ff03e0ff07f0990f601806001800001800001800001800001800001800000000001800001800000000000000001800001800000000",
            hash = "cb0bd0367e5a0e8d"
        )!!
        val proceduralDashed = TurnIconGlyph.fromArgb(
            64,
            64,
            renderBitmap(64, 64) { set ->
                drawLine(64, 64, 32.0, 10.0, 18.0, 26.0, 3.8, set)
                drawLine(64, 64, 32.0, 10.0, 46.0, 26.0, 3.8, set)
                drawLine(64, 64, 32.0, 12.0, 32.0, 40.0, 3.5, set)
                drawLine(64, 64, 32.0, 47.0, 32.0, 50.0, 3.5, set)
                drawLine(64, 64, 32.0, 56.0, 32.0, 59.0, 3.5, set)
            }
        )!!
        val matcher = TurnIconMatcher.default()
        val m1 = matcher.match(observed)
        val m2 = matcher.match(proceduralDashed)
        assertNotNull(m1)
        assertEquals(Maneuver.STRAIGHT, m1!!.label.maneuver)
        assertNotNull(m2)
        assertEquals(Maneuver.STRAIGHT, m2!!.label.maneuver)
    }

    private fun filledPolyTriangle(
        w: Int,
        h: Int,
        ax: Double, ay: Double,
        bx: Double, by: Double,
        cx: Double, cy: Double,
        set: (Int, Int) -> Unit
    ) {
        fun sign(px: Double, py: Double, x1: Double, y1: Double, x2: Double, y2: Double): Double =
            (px - x2) * (y1 - y2) - (x1 - x2) * (py - y2)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val px = x + 0.5
                val py = y + 0.5
                val d1 = sign(px, py, ax, ay, bx, by)
                val d2 = sign(px, py, bx, by, cx, cy)
                val d3 = sign(px, py, cx, cy, ax, ay)
                val hasNeg = (d1 < 0) || (d2 < 0) || (d3 < 0)
                val hasPos = (d1 > 0) || (d2 > 0) || (d3 > 0)
                if (!(hasNeg && hasPos)) set(x, y)
            }
        }
    }

    private fun drawArc(
        w: Int,
        h: Int,
        cx: Double, cy: Double,
        r: Double,
        startRad: Double,
        endRad: Double,
        stroke: Double,
        set: (Int, Int) -> Unit
    ) {
        val steps = 32
        var px = cx + r * kotlin.math.cos(startRad)
        var py = cy + r * kotlin.math.sin(startRad)
        for (i in 1..steps) {
            val t = startRad + (endRad - startRad) * (i.toDouble() / steps)
            val nx = cx + r * kotlin.math.cos(t)
            val ny = cy + r * kotlin.math.sin(t)
            drawLine(w, h, px, py, nx, ny, stroke, set)
            px = nx
            py = ny
        }
    }

    private fun renderBadge(
        size: Int,
        fg: Int,
        bg: Int,
        roundedBadgeBg: Boolean,
        draw: (set: (Int, Int) -> Unit, dimSet: (Int, Int) -> Unit) -> Unit
    ): IntArray {
        val outer = if (roundedBadgeBg) 0x00000000 else bg
        val pixels = IntArray(size * size) { outer }
        if (roundedBadgeBg) {
            val pad = (size * 0.04).toInt()
            val rad = size * 0.20
            for (y in pad until size - pad) {
                for (x in pad until size - pad) {
                    val cx = x.coerceIn(pad + rad.toInt(), (size - pad - rad.toInt()).coerceAtLeast(pad + rad.toInt()))
                    val cy = y.coerceIn(pad + rad.toInt(), (size - pad - rad.toInt()).coerceAtLeast(pad + rad.toInt()))
                    if (kotlin.math.hypot((x - cx).toDouble(), (y - cy).toDouble()) <= rad) {
                        pixels[y * size + x] = bg
                    }
                }
            }
        }
        val dim = if (roundedBadgeBg || ((bg ushr 24) and 0xFF) == 0xFF) {
            blendColor(fg, bg, 0.55)
        } else {
            fg
        }
        draw(
            { x, y -> if (x in 0 until size && y in 0 until size) pixels[y * size + x] = fg },
            { x, y -> if (x in 0 until size && y in 0 until size) pixels[y * size + x] = dim }
        )
        return pixels
    }

    private fun blendColor(fg: Int, bg: Int, alpha: Double): Int {
        val fr = (fg ushr 16) and 0xFF
        val fgC = (fg ushr 8) and 0xFF
        val fb = fg and 0xFF
        val br = (bg ushr 16) and 0xFF
        val bgC = (bg ushr 8) and 0xFF
        val bb = bg and 0xFF
        val r = (fr * alpha + br * (1.0 - alpha)).toInt().coerceIn(0, 255)
        val g = (fgC * alpha + bgC * (1.0 - alpha)).toInt().coerceIn(0, 255)
        val b = (fb * alpha + bb * (1.0 - alpha)).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun independentGoogleShapes(size: Int): List<Pair<Maneuver, (set: (Int, Int) -> Unit, dimSet: (Int, Int) -> Unit) -> Unit>> {
        val s = size.toDouble()
        return listOf(
            // Google-style turn left: short right stem, rounded top-right elbow, long top bar, big filled head.
            Maneuver.TURN_LEFT to { set, _ ->
                drawLine(size, size, s * 0.74, s * 0.82, s * 0.74, s * 0.44, s * 0.065, set)
                drawArc(size, size, s * 0.58, s * 0.44, s * 0.16, 0.0, -kotlin.math.PI / 2.0, s * 0.065, set)
                drawLine(size, size, s * 0.58, s * 0.28, s * 0.36, s * 0.28, s * 0.065, set)
                filledPolyTriangle(size, size, s * 0.15, s * 0.28, s * 0.41, s * 0.09, s * 0.41, s * 0.47, set)
            },
            Maneuver.TURN_RIGHT to { set, _ ->
                drawLine(size, size, s * 0.26, s * 0.82, s * 0.26, s * 0.44, s * 0.065, set)
                drawArc(size, size, s * 0.42, s * 0.44, s * 0.16, kotlin.math.PI, kotlin.math.PI * 1.5, s * 0.065, set)
                drawLine(size, size, s * 0.42, s * 0.28, s * 0.64, s * 0.28, s * 0.065, set)
                filledPolyTriangle(size, size, s * 0.85, s * 0.28, s * 0.59, s * 0.09, s * 0.59, s * 0.47, set)
            },
            Maneuver.STRAIGHT to { set, _ ->
                drawLine(size, size, s * 0.50, s * 0.86, s * 0.50, s * 0.35, s * 0.065, set)
                filledPolyTriangle(size, size, s * 0.50, s * 0.15, s * 0.26, s * 0.41, s * 0.74, s * 0.41, set)
            },
            Maneuver.U_TURN_LEFT to { set, _ ->
                drawLine(size, size, s * 0.69, s * 0.85, s * 0.69, s * 0.36, s * 0.062, set)
                drawArc(size, size, s * 0.50, s * 0.36, s * 0.19, 0.0, -kotlin.math.PI, s * 0.062, set)
                drawLine(size, size, s * 0.31, s * 0.36, s * 0.31, s * 0.61, s * 0.062, set)
                filledPolyTriangle(size, size, s * 0.31, s * 0.84, s * 0.12, s * 0.57, s * 0.50, s * 0.57, set)
            },
            Maneuver.U_TURN_RIGHT to { set, _ ->
                drawLine(size, size, s * 0.31, s * 0.85, s * 0.31, s * 0.36, s * 0.062, set)
                drawArc(size, size, s * 0.50, s * 0.36, s * 0.19, kotlin.math.PI, 0.0, s * 0.062, set)
                drawLine(size, size, s * 0.69, s * 0.36, s * 0.69, s * 0.61, s * 0.062, set)
                filledPolyTriangle(size, size, s * 0.69, s * 0.84, s * 0.50, s * 0.57, s * 0.88, s * 0.57, set)
            },
            Maneuver.KEEP_LEFT to { set, dimSet ->
                drawLine(size, size, s * 0.52, s * 0.86, s * 0.52, s * 0.52, s * 0.062, set)
                drawLine(size, size, s * 0.52, s * 0.52, s * 0.72, s * 0.32, s * 0.042, dimSet)
                drawLine(size, size, s * 0.52, s * 0.52, s * 0.31, s * 0.30, s * 0.062, set)
                filledPolyTriangle(size, size, s * 0.19, s * 0.17, s * 0.45, s * 0.21, s * 0.23, s * 0.44, set)
            },
            Maneuver.KEEP_RIGHT to { set, dimSet ->
                drawLine(size, size, s * 0.48, s * 0.86, s * 0.48, s * 0.52, s * 0.062, set)
                drawLine(size, size, s * 0.48, s * 0.52, s * 0.28, s * 0.32, s * 0.042, dimSet)
                drawLine(size, size, s * 0.48, s * 0.52, s * 0.69, s * 0.30, s * 0.062, set)
                filledPolyTriangle(size, size, s * 0.81, s * 0.17, s * 0.55, s * 0.21, s * 0.77, s * 0.44, set)
            },
            Maneuver.ARRIVAL to { set, _ ->
                // Filled teardrop pin (no hollow centre).
                val cx = s * 0.50
                val cy = s * 0.35
                val r = s * 0.23
                for (y in 0 until size) {
                    for (x in 0 until size) {
                        if (kotlin.math.hypot(x + 0.5 - cx, y + 0.5 - cy) <= r) set(x, y)
                    }
                }
                filledPolyTriangle(size, size, s * 0.285, s * 0.44, s * 0.715, s * 0.44, s * 0.50, s * 0.86, set)
            },
            Maneuver.ROUNDABOUT_CLOCKWISE to { set, dimSet ->
                // CW ring (left-hand traffic), thicker active entry + left arc + outward left arrow.
                drawArc(size, size, s * 0.50, s * 0.52, s * 0.21, 0.0, 2.0 * kotlin.math.PI, s * 0.040, dimSet)
                drawLine(size, size, s * 0.50, s * 0.90, s * 0.50, s * 0.73, s * 0.062, set)
                drawArc(size, size, s * 0.50, s * 0.52, s * 0.21, kotlin.math.PI / 2.0, kotlin.math.PI, s * 0.065, set)
                drawLine(size, size, s * 0.29, s * 0.52, s * 0.22, s * 0.52, s * 0.062, set)
                filledPolyTriangle(size, size, s * 0.07, s * 0.52, s * 0.26, s * 0.36, s * 0.26, s * 0.68, set)
            },
            Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE to { set, dimSet ->
                // CCW ring (right-hand traffic), thicker active entry + right arc + outward right arrow.
                drawArc(size, size, s * 0.50, s * 0.52, s * 0.21, 0.0, 2.0 * kotlin.math.PI, s * 0.040, dimSet)
                drawLine(size, size, s * 0.50, s * 0.90, s * 0.50, s * 0.73, s * 0.062, set)
                drawArc(size, size, s * 0.50, s * 0.52, s * 0.21, kotlin.math.PI / 2.0, 0.0, s * 0.065, set)
                drawLine(size, size, s * 0.71, s * 0.52, s * 0.78, s * 0.52, s * 0.062, set)
                filledPolyTriangle(size, size, s * 0.93, s * 0.52, s * 0.74, s * 0.36, s * 0.74, s * 0.68, set)
            }
        )
    }

    @Test
    fun recognizesGoogleProportionedTurnsAcrossSizesAndLightDarkAndBadgeSchemes() {
        val matcher = TurnIconMatcher.default()
        val sizes = listOf(24, 36, 48, 64, 96, 128, 192)
        val schemes = listOf(
            Triple(0xFFFFFFFF.toInt(), 0x00000000, false),          // white on transparent
            Triple(0xFFFFFFFF.toInt(), 0xFF0F6B4E.toInt(), false),  // white on dark green
            Triple(0xFF1F1F1F.toInt(), 0xFFFFFFFF.toInt(), false),  // dark on white
            Triple(0xFFFFFFFF.toInt(), 0xFF0F6B4E.toInt(), true)    // white inside rounded green badge
        )
        for (size in sizes) {
            for ((fg, bg, badge) in schemes) {
                for ((expected, drawer) in independentGoogleShapes(size)) {
                    val pixels = renderBadge(size, fg, bg, badge, drawer)
                    val glyph = TurnIconGlyph.fromArgb(size, size, pixels)
                    assertNotNull(glyph, "Glyph null for $expected size=$size badge=$badge")
                    val result = matcher.match(glyph!!)
                    assertEquals(
                        expected,
                        result?.label?.maneuver,
                        "Failed $expected at size=$size fg=${fg.toUInt().toString(16)} bg=${bg.toUInt().toString(16)} badge=$badge"
                    )
                    // Mirrored glyph must NEVER match the same sided maneuver.
                    val mirrored = glyph.mirroredHorizontally()
                    val mirroredMatch = matcher.match(mirrored)?.label?.maneuver
                    if (expected != Maneuver.STRAIGHT && expected != Maneuver.ARRIVAL && expected != Maneuver.MERGE) {
                        assertNotEquals(
                            expected,
                            mirroredMatch,
                            "Mirrored $expected matched same side at size=$size"
                        )
                    }
                }
            }
        }
    }

    @Test
    fun rejectsAmbiguousSymmetricLeftRightForkWithWideOppositeSideMargin() {
        assertTrue(TurnIconMatcher.OPPOSITE_SIDE_MARGIN >= 0.18)
        val matcher = TurnIconMatcher.default()
        // Symmetric T-junction pointing both left and right equally: must NOT guess a side!
        val tJunction = TurnIconGlyph.fromArgb(
            64,
            64,
            renderBitmap(64, 64) { set ->
                drawLine(64, 64, 32.0, 56.0, 32.0, 20.0, 4.5, set)
                drawLine(64, 64, 12.0, 20.0, 52.0, 20.0, 4.5, set)
                filledPolyTriangle(64, 64, 6.0, 20.0, 20.0, 10.0, 20.0, 30.0, set)
                filledPolyTriangle(64, 64, 58.0, 20.0, 44.0, 10.0, 44.0, 30.0, set)
            }
        )!!
        assertNull(matcher.match(tJunction), "Ambiguous symmetric T-junction must return null")
    }

    @Test
    fun userExactAndUserShapeEnforceLeftRightSymmetryAndOppositeBuiltInMargin() {
        // 1. USER_EXACT rejects a symmetric shape labelled with a left/right-sided maneuver.
        val tJunction = TurnIconGlyph.fromArgb(
            64,
            64,
            renderBitmap(64, 64) { set ->
                drawLine(64, 64, 32.0, 56.0, 32.0, 20.0, 4.5, set)
                drawLine(64, 64, 12.0, 20.0, 52.0, 20.0, 4.5, set)
                filledPolyTriangle(64, 64, 6.0, 20.0, 20.0, 10.0, 20.0, 30.0, set)
                filledPolyTriangle(64, 64, 58.0, 20.0, 44.0, 10.0, 44.0, 30.0, set)
            }
        )!!
        val badExact = TurnIconTemplate(
            hash = tJunction.hash,
            bitsHex = tJunction.toHexBits(),
            label = TurnIconLabel(Maneuver.TURN_LEFT)
        )
        assertNull(
            TurnIconMatcher.withUserTemplates(listOf(badExact)).match(tJunction),
            "USER_EXACT must reject a symmetric shape labelled TURN_LEFT"
        )

        // 2. USER_SHAPE rejects a mislabelled rider template when an opposite-handed built-in is close.
        val leftArrow = TurnIconGlyph.fromArgb(64, 64, makeLeftArrow(64))!!
        val tweakedLeft = TurnIconGlyph.fromArgb(
            64,
            64,
            renderBitmap(64, 64) { set ->
                val s = 64.0
                drawLine(64, 64, s * 0.62, s * 0.87, s * 0.62, s * 0.40, s * 0.08, set)
                drawLine(64, 64, s * 0.62, s * 0.40, s * 0.24, s * 0.40, s * 0.08, set)
                drawLine(64, 64, s * 0.20, s * 0.40, s * 0.36, s * 0.24, s * 0.075, set)
                drawLine(64, 64, s * 0.20, s * 0.40, s * 0.36, s * 0.56, s * 0.075, set)
            }
        )!!
        assertNotEquals(leftArrow.hash, tweakedLeft.hash)
        val mislabelledUser = TurnIconTemplate(
            hash = tweakedLeft.hash,
            bitsHex = tweakedLeft.toHexBits(),
            label = TurnIconLabel(Maneuver.TURN_RIGHT)
        )
        assertNull(
            TurnIconMatcher.withUserTemplates(listOf(mislabelledUser)).match(leftArrow),
            "USER_SHAPE must reject TURN_RIGHT when opposite-handed built-in TURN_LEFT is within OPPOSITE_SIDE_MARGIN"
        )
    }

    @Test
    fun distinctHandDrawnShapesNeverReturnWrongOrFlippedManeuvers() {
        val matcher = TurnIconMatcher.default()
        val cases = listOf(
            // Sharp 90-degree corner turn left (no rounded elbow, thinner stem, offset right)
            Maneuver.TURN_LEFT to renderBitmap(72, 72) { set ->
                drawLine(72, 72, 48.0, 62.0, 48.0, 22.0, 4.0, set)
                drawLine(72, 72, 48.0, 22.0, 18.0, 22.0, 4.0, set)
                drawLine(72, 72, 16.0, 22.0, 28.0, 12.0, 3.8, set)
                drawLine(72, 72, 16.0, 22.0, 28.0, 32.0, 3.8, set)
            },
            // Sharp 90-degree corner turn right
            Maneuver.TURN_RIGHT to renderBitmap(72, 72) { set ->
                drawLine(72, 72, 24.0, 62.0, 24.0, 22.0, 4.0, set)
                drawLine(72, 72, 24.0, 22.0, 54.0, 22.0, 4.0, set)
                drawLine(72, 72, 56.0, 22.0, 44.0, 12.0, 3.8, set)
                drawLine(72, 72, 56.0, 22.0, 44.0, 32.0, 3.8, set)
            },
            // Narrow upward chevron straight
            Maneuver.STRAIGHT to renderBitmap(72, 72) { set ->
                drawLine(72, 72, 36.0, 64.0, 36.0, 14.0, 4.2, set)
                drawLine(72, 72, 36.0, 12.0, 20.0, 30.0, 4.0, set)
                drawLine(72, 72, 36.0, 12.0, 52.0, 30.0, 4.0, set)
            }
        )
        var right = 0
        var unknown = 0
        for ((expected, pixels) in cases) {
            val glyph = TurnIconGlyph.fromArgb(72, 72, pixels)!!
            val res = matcher.match(glyph)
            if (res == null) {
                unknown++
            } else {
                assertEquals(expected, res.label.maneuver, "Wrong maneuver for independent shape $expected: got ${res.label.maneuver}")
                right++
            }
        }
        assertTrue(right + unknown == cases.size, "Expected right + unknown == cases.size")
    }

    @Test
    fun builtInLeftArrowMislabelledAsRightIsRejectedEvenOnExactHashMatch() {
        val leftArrow = TurnIconGlyph.fromArgb(
            64,
            64,
            renderBitmap(64, 64) { set ->
                drawLine(64, 64, 42.0, 54.0, 42.0, 22.0, 5.0, set)
                drawLine(64, 64, 42.0, 22.0, 16.0, 22.0, 5.0, set)
                drawLine(64, 64, 14.0, 22.0, 26.0, 11.0, 4.2, set)
                drawLine(64, 64, 14.0, 22.0, 26.0, 33.0, 4.2, set)
            }
        )!!
        // Verify built-in recognizes it as TURN_LEFT first.
        assertEquals(Maneuver.TURN_LEFT, TurnIconMatcher.default().match(leftArrow)?.label?.maneuver)

        val mislabelled = TurnIconTemplate(
            hash = leftArrow.hash,
            bitsHex = leftArrow.toHexBits(),
            label = TurnIconLabel(Maneuver.TURN_RIGHT),
            createdAtMs = 1L
        )
        val matcher = TurnIconMatcher.withUserTemplates(listOf(mislabelled))
        assertNull(matcher.match(leftArrow), "Built-in left arrow mislabelled as right must be rejected even on exact hash match")

        // A genuinely asymmetric custom shape that does not match the opposite arrow still matches USER_EXACT.
        val customRight = TurnIconGlyph.fromArgb(
            64,
            64,
            renderBitmap(64, 64) { set ->
                for (y in 12..22) for (x in 12..52) set(x, y)
                for (y in 28..52) for (x in 12..30) set(x, y)
                for (y in 36..52) for (x in 38..52) set(x, y)
            }
        )!!
        val validCustom = TurnIconTemplate(
            hash = customRight.hash,
            bitsHex = customRight.toHexBits(),
            label = TurnIconLabel(Maneuver.TURN_RIGHT),
            createdAtMs = 2L
        )
        val customMatcher = TurnIconMatcher.withUserTemplates(listOf(validCustom))
        val matched = customMatcher.match(customRight)
        assertNotNull(matched)
        assertEquals(IconMatchResult.Source.USER_EXACT, matched!!.source)
        assertEquals(Maneuver.TURN_RIGHT, matched.label.maneuver)
    }
}
