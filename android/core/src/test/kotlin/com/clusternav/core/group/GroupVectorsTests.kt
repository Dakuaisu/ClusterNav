package com.clusternav.core.group

import com.clusternav.core.TestVectors
import com.clusternav.core.protocol.HexBytes
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class GroupVectorsTests {
    @Test
    fun matchesRelayGroupVectorsByteForByte() {
        val file = File(TestVectors.relayVectors, "group-vectors.json")
        val root = Json.parseToJsonElement(file.readText()).jsonObject

        val secret = HexBytes.parse(root["secretHex"]!!.jsonPrimitive.content)!!
        val invite = GroupInvite(secret)
        assertEquals(root["room"]!!.jsonPrimitive.content, invite.room)
        assertEquals(root["keyHex"]!!.jsonPrimitive.content, invite.keyBytes.joinToString("") { "%02x".format(it) })
        assertEquals(root["link"]!!.jsonPrimitive.content, invite.link("relay.example.dev"))

        val now = root["now"]!!.jsonPrimitive.double

        for (el in root["sealed"]!!.jsonArray) {
            val obj = el.jsonObject
            val label = obj["name"]!!.jsonPrimitive.content
            val base64 = obj["base64"]!!.jsonPrimitive.content
            val expectedId = obj["id"]!!.jsonPrimitive.content
            assertEquals(expectedId, RelayFrame.idOf(base64), label)
            val opened = GroupMessage.open("0 $base64", invite, now)
            assertNotNull(opened, "sealed case failed to open: $label")
            assertEquals(0L, opened!!.second.inWholeMilliseconds)
        }

        for (el in root["frames"]!!.jsonArray) {
            val obj = el.jsonObject
            val frame = obj["frame"]!!.jsonPrimitive.content
            val opens = obj["opens"]!!.jsonPrimitive.boolean
            val opened = GroupMessage.open(frame, invite, now)
            if (opens) {
                assertNotNull(opened, "frame should open: $frame")
                assertEquals(obj["heldMs"]!!.jsonPrimitive.longOrNull, opened!!.second.inWholeMilliseconds)
            } else {
                assertNull(opened, "frame should NOT open: $frame")
            }
        }

        for (el in root["fragments"]!!.jsonArray) {
            val obj = el.jsonObject
            val hash = obj["hash"]!!.jsonPrimitive.content
            val expected = obj["secret"]?.jsonPrimitive?.content.takeUnless { obj["secret"] is kotlinx.serialization.json.JsonNull }
            assertEquals(expected, GroupInvite.fromFragment(hash), "fragment: $hash")
        }

        for (el in root["links"]!!.jsonArray) {
            val obj = el.jsonObject
            val text = obj["text"]!!.jsonPrimitive.content
            val ownRelay = obj["ownRelay"]!!.jsonPrimitive.content
            val expectedKind = obj["kind"]?.jsonPrimitive?.content.takeUnless { obj["kind"] is kotlinx.serialization.json.JsonNull }
            val expectedRelay = obj["relay"]?.jsonPrimitive?.content.takeUnless { obj["relay"] is kotlinx.serialization.json.JsonNull }
            val result = GroupLink.parse(text, ownRelay)
            when (expectedKind) {
                "invitation" -> {
                    assertTrue(result is GroupLink.Invitation, "link should be invitation: $text")
                    assertEquals(expectedRelay, (result as GroupLink.Invitation).relay, "relay for $text")
                }
                "incomplete" -> assertEquals(GroupLink.Incomplete, result, "link should be incomplete: $text")
                null -> assertNull(result, "link should be null: $text")
            }
        }

        for (el in root["messages"]!!.jsonArray) {
            val obj = el.jsonObject
            val label = obj["name"]!!.jsonPrimitive.content
            val plaintext = obj["plaintext"]!!.jsonPrimitive.content
            val opens = obj["opens"]!!.jsonPrimitive.boolean
            val decoded = GroupMessage.decodePlaintext(plaintext, now)
            if (opens) {
                assertNotNull(decoded, "message should decode: $label")
                val keeps = obj["keeps"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet()
                assertEquals("position" in keeps, decoded!!.position != null, "position in $label")
                assertEquals("speed" in keeps, decoded.position?.speed != null, "speed in $label")
                assertEquals("course" in keeps, decoded.position?.course != null, "course in $label")
                assertEquals("meet" in keeps, decoded.meet != null, "meet in $label")
                assertEquals("plan" in keeps, decoded.plan != null, "plan in $label")
                if ("role" in keeps) assertNotNull(GroupMessage.Role.fromWire(decoded.role), "role in $label")
                else assertNull(GroupMessage.Role.fromWire(decoded.role), "role dropped in $label")
            } else {
                assertNull(decoded, "message should NOT decode: $label")
            }
        }

        for (el in root["cleaned"]!!.jsonArray) {
            val obj = el.jsonObject
            val input = obj["text"]!!.jsonPrimitive.content
            val expected = obj["result"]!!.jsonPrimitive.content
            assertEquals(expected, GroupMessage.cleaned(input), "cleaned mismatch")
        }

        for (el in root["labels"]!!.jsonArray) {
            val obj = el.jsonObject
            val input = obj["text"]!!.jsonPrimitive.content
            val expected = obj["result"]!!.jsonPrimitive.content
            assertEquals(expected, GroupMessage.Plan.Place.shortenLabel(input), "label mismatch")
        }
    }
}
