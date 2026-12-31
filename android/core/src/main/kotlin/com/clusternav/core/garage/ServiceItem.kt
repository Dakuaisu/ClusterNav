package com.clusternav.core.garage

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
data class ServiceItem(
    val id: String = UUID.randomUUID().toString(),
    val kind: Kind,
    val everyKm: Double? = null,
    val everyDays: Int? = null,
    val lastDoneKm: Double,
    val lastDoneAtMs: Long
) {
    @Serializable
    sealed class Kind {
        @Serializable data object ChainLube : Kind()
        @Serializable data object EngineOil : Kind()
        @Serializable data object AirFilter : Kind()
        @Serializable data object BrakePads : Kind()
        @Serializable data object TyrePressure : Kind()
        @Serializable data object AnnualService : Kind()
        @Serializable data class Named(val name: String) : Kind()

        val title: String
            get() = when (this) {
                ChainLube -> "Chain lube"
                EngineOil -> "Engine oil"
                AirFilter -> "Air filter"
                BrakePads -> "Brake pads"
                TyrePressure -> "Tyre pressure"
                AnnualService -> "Annual service"
                is Named -> name
            }
    }

    enum class Status { FINE, DUE_SOON, OVERDUE }

    fun status(odometerKm: Double, nowMs: Long): Status {
        val kmInterval = everyKm?.takeIf { it > 0.0 && it.isFinite() }
        val remainingKm = kmInterval?.let { lastDoneKm + it - odometerKm }
        val remainingMs = everyDays?.takeIf { it > 0 }?.let { lastDoneAtMs + it.toLong() * DAY_MS - nowMs }
        if ((remainingKm != null && remainingKm < 0.0) || (remainingMs != null && remainingMs < 0L)) {
            return Status.OVERDUE
        }
        if (remainingKm != null && remainingKm <= kmInterval / 10.0) {
            return Status.DUE_SOON
        }
        if (remainingMs != null && remainingMs <= 7L * DAY_MS) {
            return Status.DUE_SOON
        }
        return Status.FINE
    }

    companion object {
        const val DAY_MS = 86_400_000L

        fun defaults(lastDoneKm: Double, lastDoneAtMs: Long): List<ServiceItem> = listOf(
            ServiceItem(kind = Kind.ChainLube, everyKm = 500.0, lastDoneKm = lastDoneKm, lastDoneAtMs = lastDoneAtMs),
            ServiceItem(kind = Kind.EngineOil, everyKm = 5_000.0, everyDays = 180, lastDoneKm = lastDoneKm, lastDoneAtMs = lastDoneAtMs),
            ServiceItem(kind = Kind.AirFilter, everyKm = 10_000.0, lastDoneKm = lastDoneKm, lastDoneAtMs = lastDoneAtMs),
            ServiceItem(kind = Kind.BrakePads, everyKm = 5_000.0, lastDoneKm = lastDoneKm, lastDoneAtMs = lastDoneAtMs),
            ServiceItem(kind = Kind.TyrePressure, everyDays = 14, lastDoneKm = lastDoneKm, lastDoneAtMs = lastDoneAtMs),
            ServiceItem(kind = Kind.AnnualService, everyDays = 365, lastDoneKm = lastDoneKm, lastDoneAtMs = lastDoneAtMs)
        )
    }
}
