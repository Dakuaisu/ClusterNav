package com.clusternav.core.drivers

import com.clusternav.core.TestVectors
import com.clusternav.core.input.HandlebarButton
import com.clusternav.core.input.HandlebarEvent
import com.clusternav.core.input.HandlebarPress
import com.clusternav.core.protocol.HexBytes
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.protocol.RoundaboutDirection
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OpenHUDTests {
    @Serializable
    private data class Vectors(
        val uuids: Uuids,
        val cases: List<Case>,
        val heartbeats: List<Heartbeat>,
        val clear: Clear,
        val events: List<Event>
    ) {
        @Serializable data class Uuids(val service: String, val frame: String, val events: String)
        @Serializable data class Bend(val isLeft: Boolean, val isHairpin: Boolean)
        @Serializable data class Input(
            val phase: String,
            val maneuver: String,
            val stepMetres: Int,
            val remainingMetres: Int,
            val remainingMinutes: Int,
            val arrivalHour24: Int,
            val arrivalMinute: Int,
            val roadText: String? = null,
            val roundaboutDirection: String? = null,
            val roundaboutExit: Int? = null,
            val bend: Bend? = null,
            val groupNeedsHelp: Boolean? = null
        )
        @Serializable data class Case(val name: String, val seq: Int, val input: Input, val frames: List<String>? = null)
        @Serializable data class Heartbeat(val name: String, val frame: String, val seq: Int, val hour: Int, val minute: Int, val second: Int, val batteryBars: Int, val groupNeedsHelp: Boolean)
        @Serializable data class Clear(val seq: Int, val frame: String)
        @Serializable data class Fields(val type: String, val major: Int? = null, val minor: Int? = null, val capabilities: Int? = null, val buttons: Int? = null, val button: Int? = null, val press: String? = null, val percent: Int? = null, val charging: Boolean? = null)
        @Serializable data class Event(val name: String, val hex: String, val fields: Fields)
    }

    private val json = Json { ignoreUnknownKeys = true }

    private val vectors: Vectors by lazy {
        val text = TestVectors.hudVectors.resolve("open-hud-v1.json").readText()
        json.decodeFromString(text)
    }

    private val driver = OpenHUDDriver()

    private fun parseHex(s: String): ByteArray = HexBytes.parse(s.replace(" ", ""))!!

    private fun parseManeuver(raw: String): Maneuver = when (raw) {
        "straight" -> Maneuver.STRAIGHT
        "turnLeft" -> Maneuver.TURN_LEFT
        "turnRight" -> Maneuver.TURN_RIGHT
        "slightLeft" -> Maneuver.SLIGHT_LEFT
        "slightRight" -> Maneuver.SLIGHT_RIGHT
        "sharpLeft" -> Maneuver.SHARP_LEFT
        "sharpRight" -> Maneuver.SHARP_RIGHT
        "keepLeft" -> Maneuver.KEEP_LEFT
        "keepRight" -> Maneuver.KEEP_RIGHT
        "forkLeft" -> Maneuver.FORK_LEFT
        "forkRight" -> Maneuver.FORK_RIGHT
        "rampLeft" -> Maneuver.RAMP_LEFT
        "rampRight" -> Maneuver.RAMP_RIGHT
        "merge" -> Maneuver.MERGE
        "uTurnLeft" -> Maneuver.U_TURN_LEFT
        "uTurnRight" -> Maneuver.U_TURN_RIGHT
        "roundaboutClockwise" -> Maneuver.ROUNDABOUT_CLOCKWISE
        "roundaboutCounterClockwise" -> Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE
        "ferry" -> Maneuver.FERRY
        "ferryTrain" -> Maneuver.FERRY_TRAIN
        "arrival" -> Maneuver.ARRIVAL
        else -> Maneuver.UNSUPPORTED
    }

    private fun parseDir(raw: String?): RoundaboutDirection? = when (raw) {
        "sharpLeft" -> RoundaboutDirection.SHARP_LEFT
        "left" -> RoundaboutDirection.LEFT
        "slightLeft" -> RoundaboutDirection.SLIGHT_LEFT
        "straight" -> RoundaboutDirection.STRAIGHT
        "slightRight" -> RoundaboutDirection.SLIGHT_RIGHT
        "right" -> RoundaboutDirection.RIGHT
        "sharpRight" -> RoundaboutDirection.SHARP_RIGHT
        "uTurn" -> RoundaboutDirection.U_TURN
        else -> null
    }

    private fun toGuidance(i: Vectors.Input): ClusterGuidance = ClusterGuidance(
        phase = when (i.phase) {
            "turn" -> ClusterGuidance.Phase.TURN
            "rerouting" -> ClusterGuidance.Phase.REROUTING
            else -> ClusterGuidance.Phase.ARRIVED
        },
        maneuver = parseManeuver(i.maneuver),
        roundaboutExit = i.roundaboutExit,
        roundaboutDirection = parseDir(i.roundaboutDirection),
        stepMetres = i.stepMetres,
        remainingMetres = i.remainingMetres,
        remainingMinutes = i.remainingMinutes,
        arrivalHour24 = i.arrivalHour24,
        arrivalMinute = i.arrivalMinute,
        roadText = i.roadText,
        bend = i.bend?.let { ClusterGuidance.Bend(it.isLeft, it.isHairpin) },
        groupNeedsHelp = i.groupNeedsHelp == true
    )

    @Test
    fun everyCaseMatchesOpenHudVectorsByteForByte() {
        assertEquals(18, vectors.cases.size)
        for (v in vectors.cases) {
            val display = driver.display(toGuidance(v.input))
            val expectedFrames = v.frames
            if (expectedFrames == null) {
                assertNull(display, v.name)
                continue
            }
            assertNotNull(display, v.name)
            val raw = display!!.opening + display.words + display.packets
            val sent = raw.mapIndexed { idx, bytes -> driver.numbered(bytes, v.seq + idx) }
            val expected = expectedFrames.map(::parseHex)
            assertEquals(expected.size, sent.size, v.name)
            sent.zip(expected).forEach { (actual, exp) ->
                assertEquals(HexBytes.format(exp), HexBytes.format(actual), v.name)
            }
        }
    }

    @Test
    fun heartbeatAndClearMatchVectors() {
        for (hb in vectors.heartbeats) {
            val clock = ClusterClock(hb.hour, hb.minute, hb.second)
            val actual = driver.numbered(driver.keepalive(clock, hb.batteryBars, hb.groupNeedsHelp), hb.seq)
            assertEquals(HexBytes.format(parseHex(hb.frame)), HexBytes.format(actual), hb.name)
        }
        val clear = driver.clear.map { driver.numbered(it, vectors.clear.seq) }
        assertEquals(HexBytes.format(parseHex(vectors.clear.frame)), HexBytes.format(clear.single()))
    }

    @Test
    fun eventsDecodeAndSessionChecksVersion() {
        for (ev in vectors.events) {
            val decoded = OpenHUDEvent.decode(parseHex(ev.hex))
            assertNotNull(decoded, ev.name)
            val f = ev.fields
            val expected = when (f.type) {
                "hello" -> OpenHUDEvent.Hello(f.major!!, f.minor!!, f.capabilities!!, f.buttons!!)
                "button" -> OpenHUDEvent.Button(f.button!!, f.press == "long")
                else -> OpenHUDEvent.Battery(f.percent, f.charging == true)
            }
            assertEquals(expected, decoded, ev.name)
        }

        val session = OpenHUDSession()
        assertEquals(listOf(ClusterStep.Refuse(OpenHUDSession.WRONG_VERSION)), session.received(parseHex(vectors.events.first { it.name == "hello-of-another-version" }.hex), OpenHUD.EVENTS))

        val okSession = OpenHUDSession()
        assertEquals(listOf(ClusterStep.Ready), okSession.received(parseHex(vectors.events.first { it.name == "hello" }.hex), OpenHUD.EVENTS))
        val shortPress = okSession.received(parseHex(vectors.events.first { it.name == "short-press" }.hex), OpenHUD.EVENTS)
        assertEquals(listOf(ClusterStep.Button(HandlebarEvent(HandlebarButton.select, HandlebarEvent.Kind.Press(HandlebarPress.SHORT)))), shortPress)
        assertTrue(ClusterProfile.openHUD.reportsButtons)
        assertEquals(vectors.uuids.service, ClusterProfile.openHUD.service)
        assertEquals(vectors.uuids.frame, ClusterProfile.openHUD.write)
        assertEquals(vectors.uuids.events, ClusterProfile.openHUD.notify)
    }

    @Test
    fun noFrameExceedsTwentyBytesAndRoadTextNeverSplitsUtf8() {
        for (m in Maneuver.entries) {
            val g = ClusterGuidance(
                maneuver = m,
                roundaboutExit = 3,
                stepMetres = Int.MAX_VALUE,
                remainingMetres = Int.MAX_VALUE,
                remainingMinutes = Int.MAX_VALUE,
                arrivalHour24 = 23,
                arrivalMinute = 59,
                roadText = "ಬೆಂಗಳೂರು ".repeat(40)
            )
            val d = driver.display(g) ?: continue
            assertTrue((d.words + d.packets).all { it.size <= 20 })
            assertTrue(d.words.size in 1..3)
            val reassembled = d.words.flatMap { it.drop(4) }.toByteArray()
            assertTrue(reassembled.size <= 48)
            assertFalse(String(reassembled, Charsets.UTF_8).contains('\uFFFD'))
        }
    }
}
