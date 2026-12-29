package com.clusternav.core.destinations

import kotlinx.serialization.Serializable

@Serializable
data class SavedPlaces(
    val home: Favourite? = null,
    val work: Favourite? = null,
    val recents: List<Favourite> = emptyList()
) {
    fun recordingRecent(label: String, coordinate: Coordinate): SavedPlaces {
        val filtered = recents.filterNot { it.coordinate.distanceTo(coordinate) < SAME_PLACE_METRES }
        val entry = Favourite(label = FavouritesList.normalised(label, coordinate), coordinate = coordinate)
        return copy(recents = (listOf(entry) + filtered).take(MAX_RECENTS))
    }

    fun clearingRecents(): SavedPlaces = copy(recents = emptyList())

    companion object {
        const val MAX_RECENTS = 8
        const val SAME_PLACE_METRES = 75.0
    }
}
