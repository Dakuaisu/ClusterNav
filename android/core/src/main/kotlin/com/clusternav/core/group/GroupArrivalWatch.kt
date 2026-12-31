package com.clusternav.core.group

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.MonotonicInstant
import java.util.UUID

class GroupArrivalWatch {
    data class Place(val at: Coordinate, val label: String)

    data class Arrival(
        val riderId: UUID,
        val riderName: String,
        val place: Place
    ) {
        val english: String get() = "$riderName reached ${place.label}."
        val spanish: String
            get() = if (place.label == "the meeting point") {
                "$riderName llegó al punto de encuentro."
            } else {
                "$riderName llegó a ${place.label}."
            }
    }

    private data class Key(val riderId: UUID, val place: Place)

    private val announced = mutableSetOf<Key>()
    private val awaitingReturn = mutableSetOf<Key>()

    fun reset() {
        announced.clear()
        awaitingReturn.clear()
    }

    fun check(
        riders: List<GroupRider>,
        places: List<Place>,
        now: MonotonicInstant
    ): List<Arrival> {
        val validKeys = buildSet {
            for (r in riders) {
                for (p in places) add(Key(r.id, p))
            }
        }
        announced.retainAll(validKeys)
        awaitingReturn.retainAll(validKeys)

        val arrivals = mutableListOf<Arrival>()
        for (rider in riders) {
            if (rider.isStale(now)) continue
            val pos = rider.position ?: continue
            val speed = pos.speed
            for (place in places) {
                val key = Key(rider.id, place)
                val distance = pos.at.distanceTo(place.at)
                if (distance >= REARM_METRES) {
                    if (announced.remove(key)) {
                        awaitingReturn.add(key)
                    }
                    if (key in awaitingReturn) continue
                } else {
                    awaitingReturn.remove(key)
                }
                if (speed == null || !speed.isFinite() || speed < 0.0 || speed >= MAX_SPEED_MPS) continue
                if (!pos.accuracy.isFinite() || pos.accuracy < 0.0 || pos.accuracy > MAX_ACCURACY_METRES) continue
                val radius = maxOf(MIN_RADIUS_METRES, pos.accuracy)
                if (distance <= radius && announced.add(key)) {
                    arrivals.add(Arrival(rider.id, rider.name, place))
                }
            }
        }
        return arrivals
    }

    companion object {
        const val MIN_RADIUS_METRES = 80.0
        const val MAX_ACCURACY_METRES = 500.0
        const val REARM_METRES = 300.0
        const val MAX_SPEED_MPS = 3.0
    }
}
