package com.clusternav.core.garage

import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
data class FuelEntry(
    val id: String = UUID.randomUUID().toString(),
    val dateMs: Long,
    val odometerKm: Double,
    val litres: Double,
    val cost: Double,
    val isFull: Boolean
)

data class FuelTank(
    val kilometres: Double,
    val litres: Double,
    val cost: Double
) {
    val kilometresPerLitre: Double get() = kilometres / litres
    val costPerKilometre: Double get() = cost / kilometres
}

@Serializable
data class GarageBike(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val linkedBikeId: String? = null,
    val odometerKm: Double,
    val odometerSetAtMs: Long,
    val serviceItems: List<ServiceItem> = emptyList(),
    val fuelEntries: List<FuelEntry> = emptyList()
) {
    fun addFuel(entry: FuelEntry): GarageBike? {
        if (!entry.odometerKm.isFinite() || entry.odometerKm < 0.0 ||
            !entry.litres.isFinite() || entry.litres <= 0.0 ||
            !entry.cost.isFinite() || entry.cost < 0.0 ||
            entry.odometerKm < (fuelEntries.lastOrNull()?.odometerKm ?: 0.0)
        ) {
            return null
        }
        return copy(fuelEntries = fuelEntries + entry)
    }

    /** Null when the reading doesn't fit between the entries around it. Odometer follows when it rests on this entry. */
    fun updateFuel(entry: FuelEntry): GarageBike? {
        val index = fuelEntries.indexOfFirst { it.id == entry.id }
        if (index < 0 ||
            !entry.odometerKm.isFinite() || entry.odometerKm < 0.0 ||
            !entry.litres.isFinite() || entry.litres <= 0.0 ||
            !entry.cost.isFinite() || entry.cost < 0.0 ||
            (index > 0 && entry.odometerKm < fuelEntries[index - 1].odometerKm) ||
            (index < fuelEntries.lastIndex && entry.odometerKm > fuelEntries[index + 1].odometerKm)
        ) {
            return null
        }
        val old = fuelEntries[index]
        val updated = fuelEntries.toMutableList().apply { this[index] = entry }
        return if (index == fuelEntries.lastIndex && odometerSetAtMs == old.dateMs) {
            copy(
                fuelEntries = updated,
                odometerKm = maxOf(odometerKm + entry.odometerKm - old.odometerKm, 0.0),
                odometerSetAtMs = entry.dateMs
            )
        } else {
            copy(fuelEntries = updated)
        }
    }

    fun removeFuel(id: String): GarageBike? {
        val index = fuelEntries.indexOfFirst { it.id == id }
        if (index < 0) return null
        return copy(fuelEntries = fuelEntries.filterIndexed { i, _ -> i != index })
    }

    val tanks: List<FuelTank>
        get() {
            var previous: FuelEntry? = null
            var litres = 0.0
            var cost = 0.0
            val out = mutableListOf<FuelTank>()
            for (entry in fuelEntries) {
                if (previous != null) {
                    litres += entry.litres
                    cost += entry.cost
                }
                if (!entry.isFull) continue
                if (previous != null) {
                    if (entry.odometerKm > previous.odometerKm && litres > 0.0) {
                        out.add(FuelTank(entry.odometerKm - previous.odometerKm, litres, cost))
                    } else if (entry.odometerKm == previous.odometerKm && out.isNotEmpty() && litres > 0.0) {
                        val last = out[out.lastIndex]
                        out[out.lastIndex] = FuelTank(last.kilometres, last.litres + litres, last.cost + cost)
                    }
                }
                previous = entry
                litres = 0.0
                cost = 0.0
            }
            return out
        }

    val recentFuelAverage: FuelTank?
        get() {
            val recent = tanks.takeLast(5)
            if (recent.isEmpty()) return null
            return FuelTank(
                kilometres = recent.sumOf { it.kilometres },
                litres = recent.sumOf { it.litres },
                cost = recent.sumOf { it.cost }
            )
        }
}
