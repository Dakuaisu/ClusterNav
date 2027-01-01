package com.clusternav.android.car

import com.clusternav.core.companion.CompanionCrashAlert
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.destinations.Favourite
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.group.GroupRider
import com.clusternav.core.guidance.LocationSample
import com.clusternav.core.routing.RouteOption
import com.clusternav.core.session.SavedRouteRef

sealed class CarDestination {
    data class Place(val place: Favourite) : CarDestination()
    data class Route(val route: SavedRouteRef) : CarDestination()
}

data class CarPlace(
    val title: String,
    val destination: CarDestination
)

data class CarPlaceSection(
    val title: String,
    val places: List<CarPlace>
)

data class CarTrip(
    val origin: Coordinate,
    val destination: Coordinate,
    val title: String,
    val choices: List<RouteOption>,
    val selectedIndex: Int = 0
)

data class CarMapContent(
    val line: List<Coordinate> = emptyList(),
    val fix: LocationSample? = null,
    val metresToTurn: Double? = null,
    val markers: List<GroupRider> = emptyList(),
    val meeting: Coordinate? = null,
    val isPreview: Boolean = false
)

interface CarSurfaceDelegate {
    fun showDestinations()
    fun selectDestination(destination: CarDestination)
    fun previewRoute(index: Int)
    fun startRoute(index: Int)
    fun cancelRoute()
    fun acknowledgeCrash(id: java.util.UUID) {}
}

interface CarSurface {
    var delegate: CarSurfaceDelegate?
    fun installRoot(completion: (Boolean) -> Unit)
    fun setControls(placesEnabled: Boolean, cancelEnabled: Boolean)
    fun showPlaces(sections: List<CarPlaceSection>)
    fun showPreview(trip: CarTrip)
    fun hidePreview()
    fun beginGuidance(trip: CarTrip)
    fun updateGuidance(snapshot: NavigationSnapshot?)
    fun endGuidance(arrived: Boolean)
    fun showNavigationAlert(text: String, urgent: Boolean)
    fun showNavigationAlert(urgent: Boolean, currentText: () -> String?) {
        currentText()?.let { showNavigationAlert(it, urgent) }
    }
    fun showGroupSOS(currentText: () -> String?) {
        showNavigationAlert(urgent = true, currentText = currentText)
    }
    fun revalidateNavigationAlerts() {}
    fun updateCrashAlert(alert: CompanionCrashAlert?)
    fun renderMap(content: CarMapContent)
}
