package com.clusternav.android.car

import android.app.Application
import androidx.car.app.AppManager
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutePreviewNavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.testing.TestCarContext
import androidx.test.core.app.ApplicationProvider
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.destinations.Favourite
import com.clusternav.core.domain.GuidanceStep
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.routing.RouteOption
import com.clusternav.core.routing.RouteSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CarScreensRobolectricTests {
    private fun coord(lat: Double, lon: Double): Coordinate = Coordinate.of(lat, lon)!!

    @Test
    fun routePreviewScreenBuildsValidSpansAndPreservesSelectedIndex() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val carContext = TestCarContext.createCarContext(app)
        val trip = CarTrip(
            origin = coord(28.61, 77.20),
            destination = coord(28.62, 77.21),
            title = "Cafe",
            choices = listOf(
                RouteOption(0, "Fast", 1_500.0, 180.0, false, false, 1.0, RouteSource.ON_DEVICE),
                RouteOption(1, "Flowing", 2_200.0, 260.0, false, false, 2.0, RouteSource.ON_DEVICE)
            )
        )
        val screen = CarRoutePreviewScreen(carContext, trip, {}, {}, {})
        @Suppress("DEPRECATION")
        val template = screen.onGetTemplate() as RoutePreviewNavigationTemplate
        assertEquals(2, template.itemList?.items?.size)
        assertEquals(0, template.itemList?.selectedIndex)
    }

    @Test
    fun placesScreenCapsRowsAndSanitizesBlankTitles() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val carContext = TestCarContext.createCarContext(app)
        val places = (1..10).map { i ->
            CarPlace(
                title = if (i == 1) "   " else "Place $i",
                destination = CarDestination.Place(Favourite(label = "P$i", coordinate = coord(28.6 + i * 0.001, 77.2)))
            )
        }
        val screen = CarPlacesScreen(
            carContext = carContext,
            sections = listOf(CarPlaceSection("Favourites", places)),
            onSelect = {}
        )
        val template = screen.onGetTemplate() as ListTemplate
        val items = template.sectionedLists.flatMap { it.itemList.items }
        assertTrue("Row count must be capped at list limit (6), got ${items.size}", items.size <= 6)
        assertEquals("Saved place", (items.first() as Row).title?.toString())
    }

    @Test
    fun roundaboutWithoutExitBuildsNavigationTemplateWithoutThrowing() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val carContext = TestCarContext.createCarContext(app)
        val surface = CarTemplateSurface(
            carContext = carContext,
            appManager = carContext.getCarService(AppManager::class.java),
            navigationManager = carContext.getCarService(NavigationManager::class.java),
            onMapChanged = {}
        )
        val screen = CarNavigationScreen(carContext, surface)
        surface.attachRoot(screen)
        surface.beginGuidance(CarTrip(coord(28.61, 77.20), coord(28.62, 77.21), "Cafe", emptyList()))
        surface.updateGuidance(
            NavigationSnapshot(
                session = SessionId(),
                generation = RouteGeneration(1),
                state = NavigationState.Active,
                step = GuidanceStep(
                    maneuver = Maneuver.ROUNDABOUT_CLOCKWISE,
                    distanceMetres = 120,
                    roadText = "Circle",
                    roundaboutExit = null,
                    sequence = 1
                ),
                remainingMetres = 900,
                remainingSeconds = null,
                observedAt = MonotonicInstant(10.seconds),
                measurementAt = MonotonicInstant(10.seconds)
            )
        )
        val template = screen.onGetTemplate() as NavigationTemplate
        assertTrue(template.navigationInfo is RoutingInfo)
    }
}
