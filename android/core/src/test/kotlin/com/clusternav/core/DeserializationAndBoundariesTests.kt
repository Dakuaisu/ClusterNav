package com.clusternav.core

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.group.GroupMessage
import com.clusternav.core.routing.GPXExport
import com.clusternav.core.routing.OnDeviceRouteMapper
import com.clusternav.core.routing.RouteWaypoint
import com.clusternav.core.session.Itinerary
import com.clusternav.core.session.RecoveryPolicy
import com.clusternav.core.session.RideContext
import com.clusternav.core.session.RideDestination
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

class DeserializationAndBoundariesTests {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun decodePolyline6RejectsOverflowAndLongShiftsCleanly() {
        // 8 continuation bytes followed by terminating byte -> shift exceeds 35.
        val tooManyBytes = "~~~~~~~?"
        assertNull(OnDeviceRouteMapper.decodePolyline6(tooManyBytes))

        // Valid large delta that exceeds Int.MAX_VALUE (~2.14e9) twice so Long accumulation stays safe & returns null (invalid coord) instead of Int wraparound!
        // Encode delta = 3_000_000_000L (3000 deg) -> zigzag = 6_000_000_000L.
        fun encodeVarint(v: Long): String {
            var n = if (v < 0) (v shl 1).inv() else (v shl 1)
            val sb = StringBuilder()
            while (n >= 0x20L) {
                sb.append(((0x20L or (n and 0x1FL)) + 63L).toInt().toChar())
                n = n ushr 5
            }
            sb.append((n + 63L).toInt().toChar())
            return sb.toString()
        }
        val hugeWrap = encodeVarint(4_294_967_296L) + encodeVarint(0L) + encodeVarint(100_000L) + encodeVarint(100_000L)
        // With Int arithmetic, 4_294_967_296 wraps to 0 and succeeds as valid coordinate (0.0, 0.0)!
        assertNull(OnDeviceRouteMapper.decodePolyline6(hugeWrap))
    }

    @Test
    fun groupMessageExactLongPreserves64BitIntegersAndRejectsFloatsAndExponents() {
        val id = UUID.randomUUID().toString().uppercase()
        // 9007199254740993 (> 2^53) loses precision if passed through Double!
        val bigSent = 9_007_199_254_740_993L
        val validJson = """{"v":1,"rider":"$id","sent":$bigSent,"name":"Alex"}"""
        val decoded = GroupMessage.decodePlaintext(validJson, nowEpochSec = 1_767_000_000.0)
        assertNotNull(decoded)
        assertEquals(bigSent, decoded!!.sent)

        // Exact integer decimals and exponents matching group-vectors.json remain valid.
        val wholeDec = GroupMessage.decodePlaintext("""{"v":1.0,"rider":"$id","sent":1.8e12,"name":"Alex"}""", 1_800_000_000.0)
        assertNotNull(wholeDec)
        assertEquals(1, wholeDec!!.v)
        assertEquals(1_800_000_000_000L, wholeDec.sent)

        // Fractional decimals, pathological exponents, and out-of-Long values are rejected.
        assertNull(GroupMessage.decodePlaintext("""{"v":1,"rider":"$id","sent":1767000000.5,"name":"Alex"}""", 1_767_000_000.0))
        assertNull(GroupMessage.decodePlaintext("""{"v":1,"rider":"$id","sent":1e99999999,"name":"Alex"}""", 1_767_000_000.0))
        assertNull(GroupMessage.decodePlaintext("""{"v":1,"rider":"$id","sent":99999999999999999999,"name":"Alex"}""", 1_767_000_000.0))
    }

    @Test
    fun rideContextDeserializationValidatesLabelsStopsPhaseAndLegacyStop() {
        val coord = """{"latitude":28.6,"longitude":77.2}"""
        val destId = UUID.randomUUID().toString()
        val tooLongLabel = "a".repeat(RideDestination.MAX_LABEL_LENGTH + 1)
        assertThrows(SerializationException::class.java) {
            json.decodeFromString(
                RideDestination.serializer(),
                """{"id":"$destId","coordinate":$coord,"label":"$tooLongLabel","provenance":"MANUAL"}"""
            )
        }
        assertThrows(SerializationException::class.java) {
            json.decodeFromString(
                RideDestination.serializer(),
                """{"id":"not-a-uuid","coordinate":$coord,"label":"Home","provenance":"MANUAL"}"""
            )
        }

        // Legacy single "stop" key must deserialize into stops[0].
        val legacyJson = """
            {
              "final":{"id":"$destId","coordinate":$coord,"label":"End","provenance":"MANUAL"},
              "stop":{"id":"${UUID.randomUUID()}","coordinate":$coord,"label":"Tea","provenance":"MANUAL"}
            }
        """.trimIndent()
        val legacyItinerary = json.decodeFromString(Itinerary.serializer(), legacyJson)
        assertEquals(1, legacyItinerary.stops.size)
        assertEquals("Tea", legacyItinerary.stop?.label)

        // > 8 stops must be rejected.
        val nineStops = (1..9).joinToString(",") {
            """{"id":"${UUID.randomUUID()}","coordinate":$coord,"label":"S$it","provenance":"MANUAL"}"""
        }
        assertThrows(SerializationException::class.java) {
            json.decodeFromString(
                Itinerary.serializer(),
                """{"final":{"id":"$destId","coordinate":$coord,"label":"End","provenance":"MANUAL"},"stops":[$nineStops]}"""
            )
        }

        // TO_STOP phase with empty stops must be rejected.
        val invalidCtxJson = """
            {
              "id":"${UUID.randomUUID()}",
              "itinerary":{"final":{"id":"$destId","coordinate":$coord,"label":"End","provenance":"MANUAL"},"stops":[]},
              "phase":"TO_STOP",
              "preferences":{"avoidTolls":false,"avoidHighways":false}
            }
        """.trimIndent()
        assertThrows(SerializationException::class.java) {
            json.decodeFromString(RideContext.serializer(), invalidCtxJson)
        }
    }

    @Test
    fun recoveryPolicyIsCurrentDoesNotOverflowAtExtremeTimestamps() {
        assertFalse(RecoveryPolicy.isCurrent(Long.MIN_VALUE, nowMs = 1_767_000_000_000L))
        assertFalse(RecoveryPolicy.isCurrent(Long.MIN_VALUE + 1_000L, nowMs = Long.MAX_VALUE))
        assertFalse(RecoveryPolicy.isCurrent(Long.MAX_VALUE, nowMs = -1_000L))
        assertTrue(RecoveryPolicy.isCurrent(1_767_000_000_000L - 1_000L, 1_767_000_000_000L))
    }

    @Test
    fun gpxPlanTrimsAfterTruncationAndWaypointClassifiesBeforeTruncation() {
        // 59 'A's + space + "Extra" -> take(60) ends with a space -> trimmed to 59 'A's.
        val rawName = "A".repeat(59) + " Extra"
        val xml = """<?xml version="1.0" encoding="UTF-8"?><gpx version="1.1" xmlns:cn="urn:clusternav:plan:1"><rte><name>$rawName</name><rtept lat="28.6" lon="77.2"><name>End</name></rtept></rte><extensions><cn:plan avoidTolls="false" avoidHighways="false"/></extensions></gpx>"""
        val plan = GPXExport.readPlan(xml.encodeToByteArray())
        assertNotNull(plan)
        assertEquals("A".repeat(59), plan!!.name)

        // Keyword "petrol" sits past index 40 -> must STILL classify as FUEL!
        val p0 = Coordinate.of(28.60, 77.20)!!
        val p1 = p0.moved(1_000.0, 0.0)!!
        val longName = "Very Scenic Highway Rest Area Outside City Petrol"
        assertTrue(longName.length > RouteWaypoint.MAX_NAME_LENGTH)
        val wps = RouteWaypoint.along(listOf(p0, p1), 1_000.0, listOf(Triple(p0.moved(500.0, 0.0)!!, longName, "")))
        assertEquals(1, wps.size)
        assertEquals(RouteWaypoint.Kind.FUEL, wps.single().kind)
        assertEquals(RouteWaypoint.MAX_NAME_LENGTH, wps.single().name.length)
    }
}
