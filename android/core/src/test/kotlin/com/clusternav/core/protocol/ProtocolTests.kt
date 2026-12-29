package com.clusternav.core.protocol

import com.clusternav.core.TestVectors
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

class ProtocolTests {
    @Serializable
    private data class GoldenVectors(
        val upstreamCommit: String,
        val tbt: List<TbtVector>,
        val general: List<GeneralVector>
    )

    @Serializable
    private data class TbtVector(
        val name: String,
        val type: Int,
        val icon: Int,
        val am: Boolean,
        val stepMetres: Int,
        val totalMetres: Int,
        val etaHour: Int,
        val etaMinute: Int,
        val roundaboutExit: Int,
        val text: String? = null,
        val hex: String
    ) {
        fun toFields() = TbtFields(
            frameType = if (type == 0) TbtFields.FrameType.STOP else TbtFields.FrameType.NAVIGATION,
            icon = icon,
            isAM = am,
            stepMetres = stepMetres,
            totalMetres = totalMetres,
            etaHour = etaHour,
            etaMinute = etaMinute,
            roundaboutExit = roundaboutExit,
            text = text
        )
    }

    @Serializable
    private data class GeneralVector(
        val name: String,
        val profile: String,
        val volume: Int,
        val battery: Int,
        val heartbeat: Int,
        val model: String,
        val hex: String
    )

    private val json = Json { ignoreUnknownKeys = true }

    private val vectors: GoldenVectors by lazy {
        val text = TestVectors.rideCoreResources.resolve("golden-vectors.json").readText()
        json.decodeFromString(text)
    }

    private fun compactHex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02X".format(it.toInt() and 0xFF) }

    @Test
    fun vectorsArePinned() {
        assertEquals("530632e4ae116645a16710a15f73e492159a7699", vectors.upstreamCommit)
        assertTrue(vectors.tbt.size > 80)
        assertTrue(vectors.general.size > 20)
    }

    @TestFactory
    fun tbtFramesMatchOracle(): List<DynamicTest> =
        vectors.tbt.map { v ->
            DynamicTest.dynamicTest(v.name) {
                val frame = if (v.name == "stop") TbtFrame.stop() else TbtFrame.encode(v.toFields())
                assertEquals(v.hex, compactHex(frame))
                assertTrue(TbtFrame.hasValidChecksum(frame))
            }
        }

    @TestFactory
    fun generalPacketsMatchOracle(): List<DynamicTest> =
        vectors.general.map { v ->
            DynamicTest.dynamicTest(v.name) {
                val profile = if (v.profile == "legacy55") GeneralStatusProfile.LEGACY_55 else GeneralStatusProfile.V2_89
                val packet = GeneralStatusEncoder.encode(
                    profile,
                    GeneralStatusFields(
                        volume = v.volume,
                        batteryBars = v.battery,
                        heartbeat = v.heartbeat,
                        phoneModel = v.model
                    )
                )
                assertEquals(v.hex, compactHex(packet))
            }
        }

    @Test
    fun stopFrameIsNotAllZeros() {
        val stop = TbtFrame.stop()
        assertEquals(48, stop.size)
        assertEquals(0x10, stop[0].toInt() and 0xFF)
        assertEquals(0x05, stop[12].toInt() and 0xFF)
        assertEquals(0x15, stop[47].toInt() and 0xFF)
        assertTrue(stop.indices.all { it in setOf(0, 12, 47) || stop[it].toInt() == 0 })
    }

    @Test
    fun startFrameMatchesOfficialStart() {
        val vector = vectors.tbt.first { it.name == "start" }
        assertEquals(vector.hex, compactHex(TbtFrame.start()))
    }

    @Test
    fun corruptedFixtureIsDetected() {
        val vector = vectors.tbt.first { it.name == "step-1010" }
        val corrupted = HexBytes.parse(vector.hex)!!
        corrupted[4] = (corrupted[4].toInt() xor 0x01).toByte()
        assertNotEquals(compactHex(corrupted), compactHex(TbtFrame.encode(vector.toFields())))
        assertFalse(TbtFrame.hasValidChecksum(corrupted))
    }

    @Test
    fun distanceKeepsUpstreamFloatingPointTruncation() {
        assertEquals(DistanceWords(1, 999, 0), TbtFrame.distanceWords(999))
        assertEquals(DistanceWords(0, 1, 0), TbtFrame.distanceWords(1_000))
        assertEquals(DistanceWords(0, 1, 1), TbtFrame.distanceWords(1_010))
        assertEquals(DistanceWords(0, 1, 99), TbtFrame.distanceWords(1_999))
        assertEquals(DistanceWords(0, 4, 34), TbtFrame.distanceWords(4_350))
    }

    private fun baseFields(
        icon: Int = ClusterIcon.TURN_LEFT,
        step: Int = 250,
        total: Int = 4_000,
        hour: Int = 9,
        minute: Int = 30,
        exit: Int = 0
    ) = TbtFields(
        frameType = TbtFields.FrameType.NAVIGATION,
        icon = icon,
        isAM = true,
        stepMetres = step,
        totalMetres = total,
        etaHour = hour,
        etaMinute = minute,
        roundaboutExit = exit
    )

    @Test
    fun rejectsOutOfRangeValues() {
        assertThrows(TbtEncodingError.DistanceOutOfRange::class.java) { TbtFrame.encode(baseFields(step = -1)) }
        assertThrows(TbtEncodingError.DistanceOutOfRange::class.java) { TbtFrame.encode(baseFields(total = 65_536_000)) }
        assertThrows(TbtEncodingError.EtaHourOutOfRange::class.java) { TbtFrame.encode(baseFields(hour = 13)) }
        assertThrows(TbtEncodingError.EtaMinuteOutOfRange::class.java) { TbtFrame.encode(baseFields(minute = 60)) }
        assertThrows(TbtEncodingError.RoundaboutExitOutOfRange::class.java) { TbtFrame.encode(baseFields(exit = 8)) }
        assertThrows(TbtEncodingError.UnknownIcon::class.java) { TbtFrame.encode(baseFields(icon = 77)) }
        assertThrows(TbtEncodingError.UnknownIcon::class.java) { TbtFrame.encode(baseFields(icon = 0)) }
    }

    @Test
    fun textIsBoundedAscii() {
        val accented = TbtFrame.encode(baseFields().copy(text = "é".repeat(50) + "Road"))
        assertEquals(4, accented[14].toInt() and 0xFF)
        assertEquals("Road", String(accented, 15, 4, Charsets.UTF_8))

        val long = TbtFrame.encode(baseFields().copy(text = "A".repeat(40)))
        assertEquals(31, long[14].toInt() and 0xFF)
    }

    @Test
    fun summaryDecodesFrame() {
        val frame = TbtFrame.encode(
            baseFields(icon = ClusterIcon.ROUNDABOUT_RIGHT, step = 1_250, exit = 3).copy(
                text = "MG Road",
                isAM = false
            )
        )
        val summary = TbtFrameSummary.decode(frame)
        assertNotNull(summary)
        summary!!
        assertEquals(ClusterIcon.ROUNDABOUT_RIGHT, summary.icon)
        assertEquals("1.25 km", summary.stepText)
        assertEquals("4.00 km", summary.totalText)
        assertEquals(3, summary.roundaboutExit)
        assertTrue(summary.isPM)
        assertEquals("MG Road", summary.text)
        assertTrue(summary.checksumValid)
    }

    @Test
    fun everySupportedManeuverHasKnownIcon() {
        for (maneuver in Maneuver.entries.filter { it != Maneuver.UNSUPPORTED }) {
            val far = ManeuverMapper.icon(maneuver, 500)
            val near = ManeuverMapper.icon(maneuver, 50)
            assertNotNull(far)
            assertNotNull(near)
            assertTrue(ClusterIcon.isKnown(far!!))
            assertTrue(ClusterIcon.isKnown(near!!))
        }
        assertNull(ManeuverMapper.icon(Maneuver.UNSUPPORTED, 500))
        assertNull(ManeuverMapper.icon(Maneuver.UNSUPPORTED, 10))
    }

    @Test
    fun blinksBelowOneHundredMetresExceptArrival() {
        assertEquals(ClusterIcon.TURN_LEFT, ManeuverMapper.icon(Maneuver.TURN_LEFT, 100))
        assertEquals(ClusterIcon.TURN_LEFT + 32, ManeuverMapper.icon(Maneuver.TURN_LEFT, 99))
        assertEquals(ClusterIcon.TURN_LEFT + 32, ManeuverMapper.icon(Maneuver.TURN_LEFT, 0))
        assertEquals(ClusterIcon.DESTINATION_REACHED, ManeuverMapper.icon(Maneuver.ARRIVAL, 10))
    }

    @Test
    fun directionsAndRoundaboutCalibrationAreCorrect() {
        assertEquals(73, ManeuverMapper.icon(Maneuver.TURN_LEFT, 500))
        assertEquals(74, ManeuverMapper.icon(Maneuver.TURN_RIGHT, 500))
        assertEquals(79, ManeuverMapper.icon(Maneuver.U_TURN_LEFT, 500))
        assertEquals(80, ManeuverMapper.icon(Maneuver.U_TURN_RIGHT, 500))
        assertEquals(90, ManeuverMapper.icon(Maneuver.KEEP_LEFT, 500))
        assertEquals(88, ManeuverMapper.icon(Maneuver.KEEP_RIGHT, 500))

        assertEquals(ClusterIcon.ROUNDABOUT_LEFT, ManeuverMapper.icon(Maneuver.ROUNDABOUT_CLOCKWISE, 500))
        assertEquals(ClusterIcon.ROUNDABOUT_RIGHT, ManeuverMapper.icon(Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE, 500))
        assertEquals(1, ManeuverMapper.roundaboutExit(Maneuver.ROUNDABOUT_CLOCKWISE, RoundaboutDirection.SHARP_LEFT))
        assertEquals(4, ManeuverMapper.roundaboutExit(Maneuver.ROUNDABOUT_CLOCKWISE, RoundaboutDirection.STRAIGHT))
        assertEquals(7, ManeuverMapper.roundaboutExit(Maneuver.ROUNDABOUT_CLOCKWISE, RoundaboutDirection.SHARP_RIGHT))
        assertEquals(1, ManeuverMapper.roundaboutExit(Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE, RoundaboutDirection.RIGHT))
        assertEquals(6, ManeuverMapper.roundaboutExit(Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE, RoundaboutDirection.SHARP_LEFT))
        assertNull(ManeuverMapper.roundaboutExit(Maneuver.ROUNDABOUT_CLOCKWISE, RoundaboutDirection.U_TURN))
        assertNull(ManeuverMapper.roundaboutExit(Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE, RoundaboutDirection.SHARP_RIGHT))
        assertNull(ManeuverMapper.roundaboutExit(Maneuver.ROUNDABOUT_CLOCKWISE, null))
        assertEquals(0, ManeuverMapper.roundaboutExit(Maneuver.TURN_LEFT, null))
    }

    @Test
    fun generalStatusHeartbeatModelAndUtf8Prefix() {
        val counter = HeartbeatCounter()
        assertEquals(1, counter.next())
        repeat(253) { counter.next() }
        assertEquals(255, counter.next())
        assertEquals(0, counter.next())
        assertEquals(1, counter.next())

        val long = GeneralStatusEncoder.encode(
            GeneralStatusProfile.V2_89,
            GeneralStatusFields(heartbeat = 1, phoneModel = "é".repeat(20))
        )
        assertEquals(32, long[55].toInt() and 0xFF)

        val tabbed = GeneralStatusEncoder.encode(
            GeneralStatusProfile.V2_89,
            GeneralStatusFields(heartbeat = 1, phoneModel = "\tAndroid\u200B\n")
        )
        assertEquals(7, tabbed[55].toInt() and 0xFF)
        assertEquals("Android", String(tabbed, 56, 7, Charsets.UTF_8))

        for (profile in GeneralStatusProfile.entries) {
            val neg = GeneralStatusEncoder.encode(profile, GeneralStatusFields(batteryBars = -1, heartbeat = 1))
            val min = GeneralStatusEncoder.encode(profile, GeneralStatusFields(batteryBars = Int.MIN_VALUE, heartbeat = 1))
            val zero = GeneralStatusEncoder.encode(profile, GeneralStatusFields(batteryBars = 0, heartbeat = 1))
            assertTrue(neg.contentEquals(zero))
            assertTrue(min.contentEquals(zero))
        }

        assertEquals("Ride", String(GeneralStatusEncoder.utf8Prefix("Ride", 4), Charsets.UTF_8))
        assertEquals("a", String(GeneralStatusEncoder.utf8Prefix("aé", 2), Charsets.UTF_8))
        assertEquals("a", String(GeneralStatusEncoder.utf8Prefix("a\uD83D\uDC69\u200D\uD83D\uDC69\u200D\uD83D\uDC66", 12), Charsets.UTF_8))
        assertEquals("a", String(GeneralStatusEncoder.utf8Prefix("ae\u0301", 2), Charsets.UTF_8))

        assertEquals("01 02 FF", HexBytes.format(byteArrayOf(1, 2, 0xFF.toByte()), grouping = 1))
        assertEquals("01 02 FF", HexBytes.format(byteArrayOf(1, 2, 0xFF.toByte()), grouping = 0))
        assertEquals(0, GeneralStatusFields.batteryBars(0.1))
        assertEquals(2, GeneralStatusFields.batteryBars(0.5))
        assertEquals(4, GeneralStatusFields.batteryBars(1.0))
    }

    @Test
    fun parseOverridesAndApplyRecomputesV2Checksum() {
        val overrides = GeneralStatusEncoder.parseOverrides("54=7, 3=0x1F")
        assertEquals(mapOf(54 to 7, 3 to 0x1F), overrides)
        assertNull(GeneralStatusEncoder.parseOverrides("bad"))
        assertNull(GeneralStatusEncoder.parseOverrides("1=999"))

        val base = GeneralStatusEncoder.encode(GeneralStatusProfile.V2_89, GeneralStatusFields(heartbeat = 1))
        val patched = GeneralStatusEncoder.applying(overrides!!, base, GeneralStatusProfile.V2_89)
        assertEquals(7, patched[54].toInt() and 0xFF)
        assertEquals(0x1F, patched[3].toInt() and 0xFF)
        var expected = 0
        for (i in 0 until 88) expected = (expected + (patched[i].toInt() and 0xFF)) and 0xFF
        assertEquals(expected, patched[88].toInt() and 0xFF)
    }
}
