package com.clusternav.core.group

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.roundHalfAwayFromZero
import com.clusternav.core.input.GroupQuickNote
import com.clusternav.core.session.Itinerary
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.text.BreakIterator
import java.util.Base64
import java.util.Locale
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.floor
import kotlin.math.round
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

data class GroupMessage(
    val v: Int = VERSION,
    val rider: UUID,
    val sent: Long,
    val name: String,
    val position: Position? = null,
    val note: SentNote? = null,
    val meet: Meet? = null,
    val leaving: Boolean? = null,
    val plan: Plan? = null,
    val role: String? = null,
    val hazards: List<Hazard>? = null
) {
    enum class HazardKind(val wireValue: String) {
        POTHOLE("pothole"),
        GRAVEL("gravel"),
        WATER("water"),
        POLICE("police"),
        ROADBLOCK("roadblock");

        companion object {
            fun fromWire(value: String?): HazardKind? = entries.firstOrNull { it.wireValue == value }
        }
    }

    data class Hazard(
        val id: UUID,
        val kind: String,
        val at: Coordinate,
        val age: Double
    ) {
        companion object {
            fun create(
                id: UUID = UUID.randomUUID(),
                kind: HazardKind,
                at: Coordinate,
                age: Double
            ): Hazard = createRaw(id = id, rawKind = kind.wireValue, at = at, age = age)

            internal fun createRaw(
                id: UUID,
                rawKind: String,
                at: Coordinate,
                age: Double
            ): Hazard {
                val roundedLat = (at.latitude * 100_000.0).roundHalfAwayFromZero() / 100_000.0
                val roundedLon = (at.longitude * 100_000.0).roundHalfAwayFromZero() / 100_000.0
                return Hazard(
                    id = id,
                    kind = rawKind,
                    at = Coordinate.of(roundedLat, roundedLon) ?: at,
                    age = age
                )
            }
        }
    }
    data class Position(
        val at: Coordinate,
        val accuracy: Double,
        val speed: Double? = null,
        val course: Double? = null,
        val age: Double = 0.0
    )

    data class SentNote(val id: UUID = UUID.randomUUID(), val kind: String) {
        constructor(id: UUID = UUID.randomUUID(), kind: GroupQuickNote) : this(id, kind.wireValue)
    }

    data class Meet(val at: Coordinate?, val by: String, val set: Long)

    data class Plan(val places: List<Place>, val by: String, val set: Long) {
        data class Place(val at: Coordinate, val label: String) {
            companion object {
                fun create(at: Coordinate, label: String): Place {
                    val roundedLat = (at.latitude * 100_000.0).roundHalfAwayFromZero() / 100_000.0
                    val roundedLon = (at.longitude * 100_000.0).roundHalfAwayFromZero() / 100_000.0
                    return Place(
                        at = Coordinate.of(roundedLat, roundedLon) ?: at,
                        label = shortenLabel(label)
                    )
                }

                fun shortenLabel(label: String): String {
                    val cleaned = cleaned(label)
                    val clusters = graphemeClusters(cleaned)
                    val out = StringBuilder()
                    for (cluster in clusters) {
                        val next = out.toString() + cluster
                        if (next.toByteArray(StandardCharsets.UTF_8).size > MAX_NAME_LENGTH) break
                        out.append(cluster)
                    }
                    return out.toString()
                }
            }
        }
    }

    enum class Role(val wireValue: String) {
        LEAD("lead"),
        SWEEP("sweep");

        companion object {
            fun fromWire(value: String?): Role? = entries.firstOrNull { it.wireValue == value }
        }
    }

    fun toJsonString(): String {
        val obj = buildJsonObject {
            if (!hazards.isNullOrEmpty()) {
                put(
                    "hazards",
                    buildJsonArray {
                        hazards.forEach { h ->
                            add(
                                buildJsonObject {
                                    put("age", h.age)
                                    put("at", buildJsonObject { put("latitude", h.at.latitude); put("longitude", h.at.longitude) })
                                    put("id", h.id.toString().uppercase(Locale.ROOT))
                                    put("kind", h.kind)
                                }
                            )
                        }
                    }
                )
            }
            meet?.let { m ->
                put(
                    "meet",
                    buildJsonObject {
                        m.at?.let { at ->
                            put("at", buildJsonObject { put("latitude", at.latitude); put("longitude", at.longitude) })
                        }
                        put("by", m.by)
                        put("set", m.set)
                    }
                )
            }
            put("name", cleaned(name))
            note?.let { n ->
                put(
                    "note",
                    buildJsonObject {
                        put("id", n.id.toString().uppercase(Locale.ROOT))
                        put("kind", n.kind)
                    }
                )
            }
            plan?.let { p ->
                put(
                    "plan",
                    buildJsonObject {
                        put("by", p.by)
                        put(
                            "places",
                            buildJsonArray {
                                p.places.forEach { place ->
                                    add(
                                        buildJsonObject {
                                            put("a", place.at.latitude)
                                            put("l", place.label)
                                            put("o", place.at.longitude)
                                        }
                                    )
                                }
                            }
                        )
                        put("set", p.set)
                    }
                )
            }
            position?.let { pos ->
                put(
                    "position",
                    buildJsonObject {
                        put("accuracy", pos.accuracy)
                        put("age", pos.age)
                        put("at", buildJsonObject { put("latitude", pos.at.latitude); put("longitude", pos.at.longitude) })
                        pos.course?.let { put("course", it) }
                        pos.speed?.let { put("speed", it) }
                    }
                )
            }
            leaving?.let { put("leaving", it) }
            put("rider", rider.toString().uppercase(Locale.ROOT))
            role?.let { put("role", it) }
            put("sent", sent)
            put("v", v)
        }
        return jsonCodec.encodeToString(JsonObject.serializer(), obj)
    }

    fun sealed(invite: GroupInvite, nonce: ByteArray? = null): String {
        val iv = nonce ?: ByteArray(12).also { random.nextBytes(it) }
        require(iv.size == 12) { "AES-GCM nonce must be 12 bytes" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(invite.keyBytes, "AES"), GCMParameterSpec(128, iv))
        val ciphertext = cipher.doFinal(toJsonString().toByteArray(StandardCharsets.UTF_8))
        return Base64.getEncoder().encodeToString(iv + ciphertext)
    }

    companion object {
        const val VERSION = 1
        const val MAX_SEALED_LENGTH = 2_048
        const val MAX_NAME_LENGTH = 24
        const val MAX_NAME_BYTES = 96
        const val MAX_HAZARDS = 4
        const val FURTHEST_AHEAD_SEC = 86_400.0

        private val jsonCodec = Json { ignoreUnknownKeys = true }
        private val random = SecureRandom()
        private val uuidRegex = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

        private fun graphemeClusters(text: String): List<String> {
            val it = BreakIterator.getCharacterInstance(Locale.ROOT)
            it.setText(text)
            val result = mutableListOf<String>()
            var start = it.first()
            var end = it.next()
            while (end != BreakIterator.DONE) {
                result.add(text.substring(start, end))
                start = end
                end = it.next()
            }
            return result
        }

        fun cleaned(raw: String): String {
            val sb = StringBuilder(raw.length)
            var i = 0
            while (i < raw.length) {
                val cp = raw.codePointAt(i)
                val type = Character.getType(cp)
                val isJoiner = cp == 0x200C || cp == 0x200D
                val isControl = !isJoiner && (type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt())
                if (isControl) sb.append(' ') else sb.appendCodePoint(cp)
                i += Character.charCount(cp)
            }
            val trimmed = sb.toString().trim { it == ' ' || it == '\t' }
            val clusters = graphemeClusters(trimmed).take(MAX_NAME_LENGTH)
            val out = StringBuilder()
            for (c in clusters) {
                val next = out.toString() + c
                if (next.toByteArray(StandardCharsets.UTF_8).size > MAX_NAME_BYTES) break
                out.append(c)
            }
            return out.toString()
        }

        fun open(frame: String, invite: GroupInvite, nowEpochSec: Double): Pair<GroupMessage, Duration>? {
            val parts = frame.split(' ', limit = 2)
            if (parts.size != 2) return null
            if (parts[0].isEmpty() || !parts[0].all { it in '0'..'9' }) return null
            val heldMs = parts[0].toLongOrNull() ?: return null
            if (heldMs < 0L || heldMs >= 86_400_000L) return null
            val b64 = parts[1]
            if (b64.isEmpty() || b64.length % 4 != 0 || b64.any { it == '-' || it == '_' || it.isWhitespace() }) return null
            val combined = try {
                Base64.getDecoder().decode(b64)
            } catch (_: Exception) {
                return null
            }
            if (combined.size <= 28) return null
            val iv = combined.copyOfRange(0, 12)
            val cipherAndTag = combined.copyOfRange(12, combined.size)
            val plaintext = try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(invite.keyBytes, "AES"), GCMParameterSpec(128, iv))
                cipher.doFinal(cipherAndTag)
            } catch (_: Exception) {
                return null
            }
            val msg = decodePlaintext(String(plaintext, StandardCharsets.UTF_8), nowEpochSec) ?: return null
            val filtered = msg.hazards
                ?.filter { it.age.isFinite() && it.age in 0.0..1_800.0 && HazardKind.fromWire(it.kind) != null }
                ?.take(MAX_HAZARDS)
            return msg.copy(hazards = filtered) to heldMs.milliseconds
        }

        fun decodePlaintext(text: String, nowEpochSec: Double): GroupMessage? {
            val root = try {
                jsonCodec.parseToJsonElement(text) as? JsonObject
            } catch (_: Exception) {
                null
            } ?: return null

            val v = exactLong(root["v"]) ?: return null
            if (v != VERSION.toLong()) return null
            val rider = strictUuid(root["rider"]) ?: return null
            val sent = exactLong(root["sent"]) ?: return null
            if (!isTime(sent)) return null
            val name = strictString(root["name"])?.let(::cleaned) ?: return null

            val leavingEl = root["leaving"]
            val leaving = when (leavingEl) {
                null, JsonNull -> null
                is JsonPrimitive -> {
                    if (leavingEl.isString) return null
                    leavingEl.booleanOrNull ?: return null
                }
                else -> return null
            }

            val roleEl = root["role"]
            val role = when (roleEl) {
                null, JsonNull -> null
                else -> strictString(roleEl) ?: return null
            }

            val posEl = root["position"]
            val position = when (posEl) {
                null, JsonNull -> null
                is JsonObject -> decodePosition(posEl) ?: return null
                else -> return null
            }

            val noteEl = root["note"]
            val note = when (noteEl) {
                null, JsonNull -> null
                is JsonObject -> {
                    val id = strictUuid(noteEl["id"]) ?: return null
                    val kind = strictString(noteEl["kind"]) ?: return null
                    SentNote(id, kind)
                }
                else -> return null
            }

            val meetEl = root["meet"]
            val meet = when (meetEl) {
                null, JsonNull -> null
                is JsonObject -> {
                    val by = strictString(meetEl["by"])?.let(::cleaned) ?: return null
                    val set = exactLong(meetEl["set"]) ?: return null
                    val atEl = meetEl["at"]
                    val at = when (atEl) {
                        null, JsonNull -> null
                        is JsonObject -> decodeCoord(atEl) ?: return null
                        else -> return null
                    }
                    if (isNow(set, nowEpochSec)) Meet(at, by, set) else null
                }
                else -> return null
            }

            val planEl = root["plan"]
            val plan = when (planEl) {
                null, JsonNull -> null
                is JsonObject -> {
                    val by = strictString(planEl["by"])?.let(::cleaned) ?: return null
                    val set = exactLong(planEl["set"]) ?: return null
                    val arr = planEl["places"] as? JsonArray ?: return null
                    val places = arr.map { elem ->
                        val o = elem as? JsonObject ?: return null
                        val lat = strictDouble(o["a"]) ?: return null
                        val lon = strictDouble(o["o"]) ?: return null
                        val coord = Coordinate.of(lat, lon) ?: return null
                        val label = strictString(o["l"]) ?: return null
                        Plan.Place.create(coord, label)
                    }
                    if (places.isNotEmpty() && places.size <= Itinerary.MAX_STOPS + 1 && isNow(set, nowEpochSec)) {
                        Plan(places, by, set)
                    } else {
                        null
                    }
                }
                else -> return null
            }

            val hazardsEl = root["hazards"]
            val hazards = when (hazardsEl) {
                null, JsonNull -> null
                is JsonArray -> hazardsEl.mapNotNull { elem ->
                    val o = elem as? JsonObject ?: return@mapNotNull null
                    val id = strictUuid(o["id"]) ?: return@mapNotNull null
                    val kind = strictString(o["kind"]) ?: return@mapNotNull null
                    val atObj = o["at"] as? JsonObject ?: return@mapNotNull null
                    val at = decodeCoord(atObj) ?: return@mapNotNull null
                    val age = strictDouble(o["age"]) ?: return@mapNotNull null
                    Hazard.createRaw(id = id, rawKind = kind, at = at, age = age)
                }
                else -> emptyList()
            }

            return GroupMessage(
                v = VERSION,
                rider = rider,
                sent = sent,
                name = name,
                position = position,
                note = note,
                meet = meet,
                leaving = leaving,
                plan = plan,
                role = role,
                hazards = hazards
            )
        }

        private fun decodePosition(obj: JsonObject): Position? {
            val atObj = obj["at"] as? JsonObject ?: return null
            val at = decodeCoord(atObj) ?: return null
            val accuracy = strictDouble(obj["accuracy"]) ?: return null
            val age = strictDouble(obj["age"]) ?: return null
            if (!accuracy.isFinite() || accuracy !in 0.0..10_000.0) return null
            if (!age.isFinite() || age !in 0.0..86_400.0) return null
            val speedEl = obj["speed"]
            val speed = when (speedEl) {
                null, JsonNull -> null
                else -> (strictDouble(speedEl) ?: return null).takeIf { it.isFinite() && it in 0.0..150.0 }
            }
            val courseEl = obj["course"]
            val course = when (courseEl) {
                null, JsonNull -> null
                else -> (strictDouble(courseEl) ?: return null).takeIf { it.isFinite() && it >= 0.0 && it < 360.0 }
            }
            return Position(at, accuracy, speed, course, age)
        }

        private fun decodeCoord(obj: JsonObject): Coordinate? {
            val lat = strictDouble(obj["latitude"]) ?: return null
            val lon = strictDouble(obj["longitude"]) ?: return null
            return Coordinate.of(lat, lon)
        }

        private fun strictString(el: JsonElement?): String? =
            (el as? JsonPrimitive)?.takeIf { it.isString }?.content

        private fun strictDouble(el: JsonElement?): Double? {
            val p = el as? JsonPrimitive ?: return null
            if (p.isString || p.booleanOrNull != null) return null
            return p.doubleOrNull?.takeIf { it.isFinite() }
        }

        private fun exactLong(el: JsonElement?): Long? {
            val p = el as? JsonPrimitive ?: return null
            if (p.isString || p.booleanOrNull != null) return null
            val raw = p.content
            raw.toLongOrNull()?.let { return it }
            if (raw.length > 32) return null
            val bd = runCatching { java.math.BigDecimal(raw) }.getOrNull() ?: return null
            if (bd.scale() < -20 || bd.scale() > 20) return null
            return runCatching { bd.longValueExact() }.getOrNull()
        }

        private fun strictUuid(el: JsonElement?): UUID? {
            val s = strictString(el) ?: return null
            if (!uuidRegex.matches(s)) return null
            return runCatching { UUID.fromString(s) }.getOrNull()
        }

        private fun isTime(ms: Long): Boolean = ms > 0L && ms < Long.MAX_VALUE / 2L

        private fun isNow(ms: Long, nowEpochSec: Double): Boolean =
            isTime(ms) && (ms / 1_000.0) < nowEpochSec + FURTHEST_AHEAD_SEC
    }
}
