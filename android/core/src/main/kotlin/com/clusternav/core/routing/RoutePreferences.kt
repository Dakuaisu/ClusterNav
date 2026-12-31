package com.clusternav.core.routing

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

@Serializable(with = RouteCurvinessSerializer::class)
enum class RouteCurviness(val wireValue: String, val title: String) {
    FAST("fast", "Fast"),
    FLOWING("flowing", "Flowing"),
    TWISTY("twisty", "Twisty");

    companion object {
        fun fromWire(value: String?): RouteCurviness =
            entries.firstOrNull { it.wireValue == value } ?: FAST
    }
}

object RouteCurvinessSerializer : KSerializer<RouteCurviness> {
    override val descriptor: SerialDescriptor =
        PrimitiveSerialDescriptor("RouteCurviness", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: RouteCurviness) {
        encoder.encodeString(value.wireValue)
    }

    override fun deserialize(decoder: Decoder): RouteCurviness =
        RouteCurviness.fromWire(runCatching { decoder.decodeString() }.getOrNull())
}

@Serializable
data class RoutePreferences(
    val avoidTolls: Boolean = false,
    val avoidHighways: Boolean = false,
    val curviness: RouteCurviness = RouteCurviness.FAST,
    val prefersPaved: Boolean = false
)
