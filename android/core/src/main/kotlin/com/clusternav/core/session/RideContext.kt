package com.clusternav.core.session

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.routing.RoutePreferences
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.descriptors.element
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.Locale
import java.util.UUID

@Serializable
@JvmInline
value class RideId(val raw: String = UUID.randomUUID().toString()) {
    override fun toString(): String = raw.uppercase(Locale.ROOT)
}

@Serializable
enum class DestinationProvenance {
    MANUAL, SAVED, SHARED, MAP_SELECTION, SEARCH_RESULT, UNKNOWN
}

@Serializable(with = RideDestinationSerializer::class)
data class RideDestination(
    val id: String = UUID.randomUUID().toString(),
    val coordinate: Coordinate,
    val label: String,
    val provenance: DestinationProvenance
) {
    val cleanLabel: String = cleaned(label)

    companion object {
        const val MAX_LABEL_LENGTH = 60

        fun cleaned(label: String): String =
            label.trim().take(MAX_LABEL_LENGTH).trim()
    }
}

object RideDestinationSerializer : KSerializer<RideDestination> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("RideDestination") {
        element<String>("id")
        element<Coordinate>("coordinate")
        element<String>("label")
        element<DestinationProvenance>("provenance")
    }

    override fun serialize(encoder: Encoder, value: RideDestination) {
        val jsonEnc = encoder as? JsonEncoder ?: throw SerializationException("RideDestination requires JSON")
        val obj = buildJsonObject {
            put("id", value.id)
            put("coordinate", jsonEnc.json.encodeToJsonElement(Coordinate.serializer(), value.coordinate))
            put("label", value.cleanLabel)
            put("provenance", jsonEnc.json.encodeToJsonElement(DestinationProvenance.serializer(), value.provenance))
        }
        jsonEnc.encodeJsonElement(obj)
    }

    override fun deserialize(decoder: Decoder): RideDestination {
        val jsonDec = decoder as? JsonDecoder ?: throw SerializationException("RideDestination requires JSON")
        val obj = jsonDec.decodeJsonElement().jsonObject
        val id = obj["id"]?.jsonPrimitive?.takeIf { it.isString }?.content
            ?: throw SerializationException("Missing RideDestination id")
        if (runCatching { UUID.fromString(id) }.isFailure) {
            throw SerializationException("Invalid RideDestination uuid: $id")
        }
        val coordEl = obj["coordinate"] ?: throw SerializationException("Missing coordinate")
        val rawCoord = jsonDec.json.decodeFromJsonElement(Coordinate.serializer(), coordEl)
        val coord = Coordinate.of(rawCoord.latitude, rawCoord.longitude)
            ?: throw SerializationException("Invalid coordinate")
        val label = obj["label"]?.jsonPrimitive?.takeIf { it.isString }?.content
            ?: throw SerializationException("Missing label")
        if (label.length > RideDestination.MAX_LABEL_LENGTH) {
            throw SerializationException("RideDestination label too long")
        }
        val provEl = obj["provenance"] ?: throw SerializationException("Missing provenance")
        val prov = jsonDec.json.decodeFromJsonElement(DestinationProvenance.serializer(), provEl)
        return RideDestination(id = id, coordinate = coord, label = RideDestination.cleaned(label), provenance = prov)
    }
}

@Serializable(with = ItinerarySerializer::class)
data class Itinerary(
    val final: RideDestination,
    val stops: List<RideDestination> = emptyList()
) {
    val stop: RideDestination? get() = stops.firstOrNull()
    val isFull: Boolean get() = stops.size >= MAX_STOPS

    fun insertingNext(stop: RideDestination): Itinerary =
        copy(stops = (listOf(stop) + stops).take(MAX_STOPS))

    fun droppingFirstStop(): Itinerary =
        copy(stops = if (stops.isEmpty()) emptyList() else stops.drop(1))

    fun droppingAllStops(): Itinerary = copy(stops = emptyList())

    companion object {
        const val MAX_STOPS = 8
    }
}

object ItinerarySerializer : KSerializer<Itinerary> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("Itinerary") {
        element<RideDestination>("final")
        element<List<RideDestination>>("stops")
    }

    override fun serialize(encoder: Encoder, value: Itinerary) {
        val jsonEnc = encoder as? JsonEncoder ?: throw SerializationException("Itinerary requires JSON")
        val obj = buildJsonObject {
            put("final", jsonEnc.json.encodeToJsonElement(RideDestination.serializer(), value.final))
            put("stops", jsonEnc.json.encodeToJsonElement(ListSerializer(RideDestination.serializer()), value.stops))
        }
        jsonEnc.encodeJsonElement(obj)
    }

    override fun deserialize(decoder: Decoder): Itinerary {
        val jsonDec = decoder as? JsonDecoder ?: throw SerializationException("Itinerary requires JSON")
        val obj = jsonDec.decodeJsonElement().jsonObject
        val finalEl = obj["final"] ?: throw SerializationException("Missing final destination")
        val finalDest = jsonDec.json.decodeFromJsonElement(RideDestination.serializer(), finalEl)
        val stopsEl = obj["stops"]
        val stops = when {
            stopsEl != null && stopsEl !is JsonNull -> {
                jsonDec.json.decodeFromJsonElement(ListSerializer(RideDestination.serializer()), stopsEl)
            }
            obj["stop"] != null && obj["stop"] !is JsonNull -> {
                listOf(jsonDec.json.decodeFromJsonElement(RideDestination.serializer(), obj["stop"]!!))
            }
            else -> emptyList()
        }
        if (stops.size > Itinerary.MAX_STOPS) {
            throw SerializationException("Too many stops in itinerary: ${stops.size}")
        }
        return Itinerary(final = finalDest, stops = stops)
    }
}

@Serializable
enum class LegPhase { TO_STOP, AT_STOP, TO_FINAL }

@Serializable
data class SavedRouteRef(
    val id: String,
    val reversed: Boolean = false
)

@ConsistentCopyVisibility
@Serializable(with = RideContextSerializer::class)
data class RideContext internal constructor(
    val id: RideId,
    val itinerary: Itinerary,
    val phase: LegPhase,
    val preferences: RoutePreferences,
    val savedRoute: SavedRouteRef?
) {
    val activeTarget: RideDestination
        get() = when (phase) {
            LegPhase.TO_STOP -> itinerary.stop ?: itinerary.final
            LegPhase.AT_STOP -> itinerary.stops.drop(1).firstOrNull() ?: itinerary.final
            LegPhase.TO_FINAL -> itinerary.final
        }

    val isFinalLeg: Boolean get() = phase == LegPhase.TO_FINAL

    internal fun arrivingAtStop(): RideContext = copy(phase = LegPhase.AT_STOP)

    internal fun leavingStopBehind(): RideContext {
        val next = itinerary.droppingFirstStop()
        return copy(itinerary = next, phase = if (next.stop == null) LegPhase.TO_FINAL else LegPhase.TO_STOP)
    }

    internal fun goingFirstTo(stop: RideDestination): RideContext =
        copy(itinerary = itinerary.insertingNext(stop), phase = LegPhase.TO_STOP)

    companion object {
        fun of(
            id: RideId = RideId(),
            itinerary: Itinerary,
            phase: LegPhase? = null,
            preferences: RoutePreferences = RoutePreferences(),
            savedRoute: SavedRouteRef? = null
        ): RideContext? {
            val resolved = phase ?: if (itinerary.stop == null) LegPhase.TO_FINAL else LegPhase.TO_STOP
            if (resolved != LegPhase.TO_FINAL && itinerary.stop == null) return null
            val cleaned = if (resolved == LegPhase.TO_FINAL) itinerary.droppingAllStops() else itinerary
            return RideContext(id, cleaned, resolved, preferences, savedRoute)
        }
    }
}

object RideContextSerializer : KSerializer<RideContext> {
    override val descriptor: SerialDescriptor = buildClassSerialDescriptor("RideContext") {
        element<RideId>("id")
        element<Itinerary>("itinerary")
        element<LegPhase>("phase")
        element<RoutePreferences>("preferences")
        element<SavedRouteRef?>("savedRoute", isOptional = true)
    }

    override fun serialize(encoder: Encoder, value: RideContext) {
        val jsonEnc = encoder as? JsonEncoder ?: throw SerializationException("RideContext requires JSON")
        val obj = buildJsonObject {
            put("id", value.id.raw)
            put("itinerary", jsonEnc.json.encodeToJsonElement(Itinerary.serializer(), value.itinerary))
            put("phase", jsonEnc.json.encodeToJsonElement(LegPhase.serializer(), value.phase))
            put("preferences", jsonEnc.json.encodeToJsonElement(RoutePreferences.serializer(), value.preferences))
            value.savedRoute?.let {
                put("savedRoute", jsonEnc.json.encodeToJsonElement(SavedRouteRef.serializer(), it))
            }
        }
        jsonEnc.encodeJsonElement(obj)
    }

    override fun deserialize(decoder: Decoder): RideContext {
        val jsonDec = decoder as? JsonDecoder ?: throw SerializationException("RideContext requires JSON")
        val obj = jsonDec.decodeJsonElement().jsonObject
        val idRaw = obj["id"]?.jsonPrimitive?.takeIf { it.isString }?.content
            ?: throw SerializationException("Missing RideContext id")
        val itinerary = obj["itinerary"]?.let { jsonDec.json.decodeFromJsonElement(Itinerary.serializer(), it) }
            ?: throw SerializationException("Missing itinerary")
        val phase = obj["phase"]?.let { jsonDec.json.decodeFromJsonElement(LegPhase.serializer(), it) }
            ?: throw SerializationException("Missing phase")
        val prefs = obj["preferences"]?.let { jsonDec.json.decodeFromJsonElement(RoutePreferences.serializer(), it) }
            ?: RoutePreferences()
        val saved = obj["savedRoute"]?.takeIf { it !is JsonNull }?.let {
            jsonDec.json.decodeFromJsonElement(SavedRouteRef.serializer(), it)
        }
        return RideContext.of(RideId(idRaw), itinerary, phase, prefs, saved)
            ?: throw SerializationException("Invalid RideContext phase $phase for itinerary")
    }
}
