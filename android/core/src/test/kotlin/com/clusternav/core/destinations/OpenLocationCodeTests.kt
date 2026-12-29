package com.clusternav.core.destinations

import com.clusternav.core.TestVectors
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.abs

class OpenLocationCodeTests {
    @Test
    fun matchesAllSharedValidityVectors() {
        val file = File(TestVectors.rideCoreResources, "olc/validityTests.csv")
        var checked = 0
        for (line in file.readLines()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val parts = trimmed.split(",")
            assertEquals(4, parts.size, "Unexpected line: $trimmed")
            val code = parts[0]
            val expectedValid = parts[1].toBoolean()
            val expectedShort = parts[2].toBoolean()
            val expectedFull = parts[3].toBoolean()
            assertEquals(expectedValid, OpenLocationCode.isValid(code), "isValid($code)")
            assertEquals(expectedShort, OpenLocationCode.isShort(code), "isShort($code)")
            assertEquals(expectedFull, OpenLocationCode.isFull(code), "isFull($code)")
            checked += 1
        }
        assertTrue(checked >= 25, "Expected validity vectors, saw $checked")
    }

    @Test
    fun matchesAllSharedDecodingVectors() {
        val file = File(TestVectors.rideCoreResources, "olc/decoding.csv")
        var checked = 0
        for (line in file.readLines()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue
            val parts = trimmed.split(",")
            assertEquals(6, parts.size, "Unexpected line: $trimmed")
            val code = parts[0]
            val expectedLen = parts[1].toInt()
            val latLo = parts[2].toDouble()
            val lngLo = parts[3].toDouble()
            val latHi = parts[4].toDouble()
            val lngHi = parts[5].toDouble()
            val area = OpenLocationCode.decode(code)
            assertNotNull(area, "decode($code) returned null")
            area!!
            assertEquals(expectedLen, area.length, "length($code)")
            assertTrue(abs(area.latitudeLo - latLo) < 1e-10, "latLo($code): ${area.latitudeLo} vs $latLo")
            assertTrue(abs(area.longitudeLo - lngLo) < 1e-10, "lngLo($code): ${area.longitudeLo} vs $lngLo")
            assertTrue(abs(area.latitudeHi - latHi) < 1e-10, "latHi($code): ${area.latitudeHi} vs $latHi")
            assertTrue(abs(area.longitudeHi - lngHi) < 1e-10, "lngHi($code): ${area.longitudeHi} vs $lngHi")
            checked += 1
        }
        assertTrue(checked >= 380, "Expected hundreds of decoding vectors, saw $checked")
    }

    @Test
    fun parsesCoordinatesAndPlusCodesAndDeduplicatesFavourites() {
        val ok = DestinationInputParser.parse("28.6139, 77.2090")
        assertTrue(ok is DestinationParseResult.Success)
        val shortCode = DestinationInputParser.parse("2345+G6")
        assertEquals(DestinationParseResult.Failure(DestinationParseError.ShortPlusCode), shortCode)
        val full = DestinationInputParser.parse("7JWVJ675+HJ New Delhi")
        assertTrue(full is DestinationParseResult.Success)
        val outOfRange = DestinationInputParser.parse("95.0, 77.0")
        assertEquals(DestinationParseResult.Failure(DestinationParseError.LatitudeOutOfRange), outOfRange)

        val (list1, first) = FavouritesList().add("India Gate", Coordinate.of(28.6129, 77.2295)!!)
        val (list2, second) = list1.add("Duplicate", Coordinate.of(28.61295, 77.22955)!!)
        assertEquals(1, list2.items.size)
        assertEquals(first.id, second.id)
    }
}
