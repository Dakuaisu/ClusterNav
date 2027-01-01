package com.clusternav.android.car

import android.app.Application
import androidx.car.app.AppManager
import androidx.car.app.HandshakeInfo
import androidx.car.app.HostDispatcher
import androidx.car.app.model.Alert
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutePreviewNavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.testing.TestCarContext
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import com.clusternav.core.companion.CompanionCrashAlert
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
import java.util.UUID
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
    fun routePreviewScreenStartsWithPhonesSelectedRouteAndSyncsOnUpdate() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val carContext = TestCarContext.createCarContext(app)
        val fast = RouteOption(0, "Fast", 1_500.0, 180.0, false, false, 1.0, RouteSource.ON_DEVICE)
        val twisty = RouteOption(1, "Twisty", 2_200.0, 260.0, false, false, 4.0, RouteSource.ON_DEVICE)
        var startedWith: Int? = null
        val trip = CarTrip(
            origin = coord(28.61, 77.20),
            destination = coord(28.62, 77.21),
            title = "Hills",
            choices = listOf(fast, twisty),
            selectedIndex = 1
        )
        val screen = CarRoutePreviewScreen(carContext, trip, {}, { startedWith = it }, {})
        @Suppress("DEPRECATION")
        val template = screen.onGetTemplate() as RoutePreviewNavigationTemplate
        assertEquals(1, template.itemList?.selectedIndex)
        template.navigateAction?.onClickDelegate?.sendClick(object : androidx.car.app.OnDoneCallback {})
        assertEquals(1, startedWith)

        screen.updateTrip(trip.copy(selectedIndex = 0))
        @Suppress("DEPRECATION")
        val updated = screen.onGetTemplate() as RoutePreviewNavigationTemplate
        assertEquals(0, updated.itemList?.selectedIndex)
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

    @Test
    fun crashCountdownReplacesWithoutDismissFlickerAndDrainsQueueOnShowError() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val carContext = TestCarContext.createCarContext(app)
        carContext.updateHandshakeInfo(HandshakeInfo("test-host", 5))
        assertTrue("Expected API >= 5", carContext.carAppApiLevel >= 5)
        val owner = object : androidx.lifecycle.LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        val shownAlerts = mutableListOf<Alert>()
        val dismissedIds = mutableListOf<Int>()
        var failNextCrashShow = false
        var invalidations = 0
        val recordingAppManager = object : AppManager(carContext, HostDispatcher(), owner.lifecycle) {
            override fun showAlert(alert: Alert) {
                if (failNextCrashShow) {
                    failNextCrashShow = false
                    throw IllegalStateException("Host rejected alert")
                }
                shownAlerts.add(alert)
            }

            override fun dismissAlert(alertId: Int) {
                dismissedIds.add(alertId)
            }

            override fun invalidate() {
                invalidations += 1
            }
        }
        val surface = CarTemplateSurface(
            carContext = carContext,
            appManager = recordingAppManager,
            navigationManager = carContext.getCarService(NavigationManager::class.java),
            onMapChanged = {}
        )
        val root = CarNavigationScreen(carContext, surface)
        surface.attachRoot(root)
        val crashId = UUID.randomUUID()
        surface.updateCrashAlert(CompanionCrashAlert(crashId, "Possible crash. Are you OK? 30 seconds."))
        surface.updateCrashAlert(CompanionCrashAlert(crashId, "Possible crash. Are you OK? 29 seconds."))
        assertEquals(2, shownAlerts.size)
        assertTrue("Expected no dismissAlert when replacing active crash alert", dismissedIds.isEmpty())
        assertTrue(shownAlerts[1].id != shownAlerts[0].id)

        // Queue a Group SOS while crash is active, then throw when updating crash alert.
        surface.showGroupSOS { "Group SOS" }
        failNextCrashShow = true
        surface.updateCrashAlert(CompanionCrashAlert(UUID.randomUUID(), "New crash"))
        assertTrue("Expected queued Group SOS to show after crash showAlert threw", shownAlerts.last().title.toString().contains("Group SOS"))
        assertEquals(0, invalidations)
    }

    @Test
    fun updateGuidanceNullSendsSteplessTripToCluster() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val carContext = TestCarContext.createCarContext(app)
        val navManager = carContext.getCarService(androidx.car.app.testing.navigation.TestNavigationManager::class.java)
        val surface = CarTemplateSurface(
            carContext = carContext,
            appManager = carContext.getCarService(AppManager::class.java),
            navigationManager = navManager,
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
                step = GuidanceStep(maneuver = Maneuver.TURN_LEFT, distanceMetres = 120, roadText = "MG Rd", sequence = 1),
                remainingMetres = 900,
                remainingSeconds = 90,
                observedAt = MonotonicInstant(10.seconds),
                measurementAt = MonotonicInstant(10.seconds)
            )
        )
        assertEquals(1, navManager.tripsSent.size)
        assertEquals(1, navManager.tripsSent.last().steps.size)

        surface.updateGuidance(null)
        assertEquals("Clearing guidance must send a new trip without a step", 2, navManager.tripsSent.size)
        assertTrue("New cluster trip must have no steps", navManager.tripsSent.last().steps.isEmpty())
    }

    @Test
    fun idleCarNavigationScreenNotesNotTriedOnTheRoad() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val carContext = TestCarContext.createCarContext(app)
        val navManager = carContext.getCarService(androidx.car.app.testing.navigation.TestNavigationManager::class.java)
        val surface = CarTemplateSurface(
            carContext = carContext,
            appManager = carContext.getCarService(AppManager::class.java),
            navigationManager = navManager,
            onMapChanged = {}
        )
        val screen = CarNavigationScreen(carContext, surface)
        surface.attachRoot(screen)
        val template = screen.onGetTemplate() as androidx.car.app.navigation.model.NavigationTemplate
        val msg = (template.navigationInfo as androidx.car.app.navigation.model.MessageInfo).title?.toString().orEmpty()
        assertTrue("Expected idle Car screen to note not tried on the road, got: $msg", msg.contains("Not tried on the road."))
    }
}
