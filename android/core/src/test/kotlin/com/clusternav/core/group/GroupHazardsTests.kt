package com.clusternav.core.group

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.MonotonicInstant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.time.Duration.Companion.seconds

class GroupHazardsTests {
    private val invite = GroupInvite.generate()
    private val nowSec = 1_704_067_200.0
    private val nowMs = (nowSec * 1_000.0).toLong()

    private fun frame(json: String, invite: GroupInvite, heldMs: Long = 0L): String {
        val iv = ByteArray(12) { it.toByte() }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(invite.keyBytes, "AES"), GCMParameterSpec(128, iv))
        val sealed = cipher.doFinal(json.toByteArray(Charsets.UTF_8))
        return "$heldMs ${Base64.getEncoder().encodeToString(iv + sealed)}"
    }

    @Test
    fun hazardsRoundTripFiveDecimalsOmitsEmptyAndCapsAtFour() {
        val emptyMsg = GroupMessage(rider = UUID.randomUUID(), sent = nowMs, name = "A")
        assertFalse(emptyMsg.toJsonString().contains("hazards"))

        val five = (0 until 5).map { i ->
            GroupMessage.Hazard.create(
                kind = GroupMessage.HazardKind.entries[i],
                at = Coordinate.of(28.6139456 + i * 0.001, 77.2090144)!!,
                age = i.toDouble()
            )
        }
        val msg = GroupMessage(rider = UUID.randomUUID(), sent = nowMs, name = "A", hazards = five)
        val raw = "0 ${msg.sealed(invite)}"
        val opened = GroupMessage.open(raw, invite, nowSec)
        assertNotNull(opened)
        val decoded = opened!!.first.hazards!!
        assertEquals(4, decoded.size)
        assertEquals(28.61395, decoded[0].at.latitude, 1e-9)
        assertEquals(77.20901, decoded[0].at.longitude, 1e-9)
    }

    @Test
    fun lossyDecodeSkipsMalformedHazardsAndUnknownKindsWithoutDroppingMessage() {
        val rider = UUID.randomUUID()
        val goodId = UUID.randomUUID()
        val json = """
            {"v":1,"rider":"${rider}","sent":$nowMs,"name":"Sam","hazards":[
              "bad-item",
              {"id":"not-a-uuid","kind":"pothole","at":{"latitude":28.6,"longitude":77.2},"age":5},
              {"id":"${UUID.randomUUID()}","kind":"meteor","at":{"latitude":28.6,"longitude":77.2},"age":5},
              {"id":"${UUID.randomUUID()}","kind":"pothole","at":{"latitude":28.6,"longitude":77.2},"age":1801},
              {"id":"$goodId","kind":"gravel","at":{"latitude":28.61,"longitude":77.21},"age":10}
            ]}
        """.trimIndent()
        val opened = GroupMessage.open(frame(json, invite), invite, nowSec)
        assertNotNull(opened)
        val hazards = opened!!.first.hazards!!
        assertEquals(1, hazards.size)
        assertEquals(goodId, hazards[0].id)
        assertEquals("gravel", hazards[0].kind)
    }

    @Test
    fun rosterDedupsCapsAt64ExpiresAt30MinGatesEventAt10MinAndOutlivesLeavingRider() {
        val roster = GroupRoster()
        val t0 = MonotonicInstant(10_000.seconds)
        val rider = UUID.randomUUID()
        val freshId = UUID.randomUUID()
        val oldId = UUID.randomUUID()
        val coord = Coordinate.of(28.61, 77.21)!!

        val first = GroupMessage(
            rider = rider,
            sent = nowMs,
            name = "Alex",
            hazards = listOf(
                GroupMessage.Hazard.create(freshId, GroupMessage.HazardKind.POTHOLE, coord, age = 100.0),
                GroupMessage.Hazard.create(oldId, GroupMessage.HazardKind.WATER, coord, age = 601.0)
            )
        )
        val events = roster.receive(first, heldFor = 0.seconds, now = t0)
        assertEquals(2, roster.hazards.size)
        // Only the <= 600 s pin produces an event.
        val hazardEvents = events.filterIsInstance<GroupRoster.Event.Hazard>()
        assertEquals(listOf(freshId), hazardEvents.map { it.id })

        // First copy wins (re-receiving same ID with different kind does not replace or re-emit).
        val dup = GroupMessage(
            rider = rider,
            sent = nowMs + 1,
            name = "Alex",
            hazards = listOf(GroupMessage.Hazard.create(freshId, GroupMessage.HazardKind.POLICE, coord, age = 0.0))
        )
        val dupEvents = roster.receive(dup, heldFor = 0.seconds, now = t0 + 1.seconds)
        assertTrue(dupEvents.filterIsInstance<GroupRoster.Event.Hazard>().isEmpty())
        assertEquals(GroupMessage.HazardKind.POTHOLE, roster.hazards.first { it.id == freshId }.kind)

        // Rider leaves; hazard pins remain!
        roster.receive(GroupMessage(rider = rider, sent = nowMs + 2, name = "Alex", leaving = true), 0.seconds, t0 + 2.seconds)
        assertTrue(roster.riders.isEmpty())
        assertEquals(2, roster.hazards.size)

        // Cap at 64 evicting oldest markedAt.
        repeat(64) { i ->
            roster.addHazard(
                GroupMessage.Hazard.create(UUID.randomUUID(), GroupMessage.HazardKind.GRAVEL, coord, age = 0.0),
                by = "B",
                rider = UUID.randomUUID(),
                heldFor = 0.seconds,
                now = t0 + (10 + i).seconds
            )
        }
        assertEquals(64, roster.hazards.size)
        assertNull(roster.hazards.firstOrNull { it.id == oldId })
        assertNull(roster.hazards.firstOrNull { it.id == freshId })

        // Prune removes pins >= 1800 s old.
        roster.prune(t0 + 1_900.seconds)
        assertTrue(roster.hazards.isEmpty())
    }
}
