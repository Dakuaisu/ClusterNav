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
        val blob = TurnIconGlyph.fromArgb(64, 64, makeUnknownBlob(64))!!
        val template = TurnIconTemplate(
            hash = blob.hash,
            bitsHex = blob.toHexBits(),
            label = TurnIconLabel(Maneuver.ROUNDABOUT_CLOCKWISE, roundaboutExit = 2),
            createdAtMs = 1000L
        )
        val matcher = TurnIconMatcher.withUserTemplates(listOf(template))
        val exact = matcher.match(blob)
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
                iconGlyph = blob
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
}
