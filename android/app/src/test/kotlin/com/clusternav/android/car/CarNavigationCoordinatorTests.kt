package com.clusternav.android.car

import com.clusternav.android.companion.CompanionCoordinator
import com.clusternav.android.group.GroupUiState
import com.clusternav.android.navigation.OwnRidePhase
import com.clusternav.android.navigation.OwnRideUiState
import com.clusternav.core.companion.CompanionCall
import com.clusternav.core.companion.CompanionCrashAlert
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.destinations.Favourite
import com.clusternav.core.destinations.SavedPlaces
import com.clusternav.core.domain.GuidanceStep
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.RideClock
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.guidance.AdmittedFix
import com.clusternav.core.guidance.LocationSample
import com.clusternav.core.guidance.PlannedRoute
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.routing.PlannedCandidate
import com.clusternav.core.routing.RouteOption
import com.clusternav.core.routing.RouteSource
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.RideDestination
import com.clusternav.core.session.SavedRouteRef
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

private class FakeClock(var nowInstant: MonotonicInstant = MonotonicInstant(100.seconds)) : RideClock {
    override val now: MonotonicInstant get() = nowInstant
    override val wallNowMs: Long get() = 1_700_000_000_000L + nowInstant.offset.inWholeMilliseconds
}

private class FakeCarSurface : CarSurface {
    override var delegate: CarSurfaceDelegate? = null
    var pendingInstall: ((Boolean) -> Unit)? = null
    var autoInstall = true
    var placesShown: List<CarPlaceSection> = emptyList()
    var previewTrip: CarTrip? = null
    var activeTrip: CarTrip? = null
    var endedArrivedFlags = mutableListOf<Boolean>()
    var crashAlert: CompanionCrashAlert? = null
    var mapUpdates = mutableListOf<CarMapContent>()
    var alerts = mutableListOf<Pair<Boolean, () -> String?>>()
    var sosAlerts = mutableListOf<() -> String?>()
    var revalidateCount = 0

    override fun installRoot(completion: (Boolean) -> Unit) {
        if (autoInstall) completion(true) else pendingInstall = completion
    }

    override fun setControls(placesEnabled: Boolean, cancelEnabled: Boolean) = Unit
    override fun showPlaces(sections: List<CarPlaceSection>) { placesShown = sections }
    override fun showPreview(trip: CarTrip) { previewTrip = trip }
    override fun hidePreview() { previewTrip = null }
    override fun beginGuidance(trip: CarTrip) { activeTrip = trip }
    override fun updateGuidance(snapshot: NavigationSnapshot?) = Unit
    override fun endGuidance(arrived: Boolean) {
        activeTrip = null
        endedArrivedFlags.add(arrived)
    }

    override fun showNavigationAlert(text: String, urgent: Boolean) {
        alerts.add(urgent to { text })
    }

    override fun showNavigationAlert(urgent: Boolean, currentText: () -> String?) {
        alerts.add(urgent to currentText)
    }

    override fun showGroupSOS(currentText: () -> String?) {
        sosAlerts.add(currentText)
    }

    override fun revalidateNavigationAlerts() {
        revalidateCount += 1
    }

    override fun updateCrashAlert(alert: CompanionCrashAlert?) {
        crashAlert = alert
    }

    override fun renderMap(content: CarMapContent) {
        mapUpdates.add(content)
    }
}

private class FakeCarPorts(
    override val clock: FakeClock,
    override val scope: TestScope
) : CarNavigationPorts {
    override val companion = CompanionCoordinator()
    override val ownUi = MutableStateFlow(OwnRideUiState())
    override val groupUi = MutableStateFlow(GroupUiState())
    override val latestFix = MutableStateFlow<AdmittedFix?>(null)
    override val places = MutableStateFlow(SavedPlaces())
    override var favourites: List<Favourite> = emptyList()
    override var savedRoutes: List<CarSavedRouteItem> = emptyList()

    var catchUpCalls = 0
    var realIncident: UUID? = null
    var ackedCrashes = mutableListOf<UUID>()
    var navigatedPlaces = mutableListOf<Favourite>()
    var riddenRoutes = mutableListOf<SavedRouteRef>()
    var selectedCandidateIndex = 0
    var startedCount = 0
    var cancelledCount = 0
    var endRideCount = 0

    override fun catchUpCrashSafety() { catchUpCalls += 1 }
    override fun realCrashIncidentId(): UUID? = realIncident
    override fun acknowledgeRealCrash(id: UUID) { ackedCrashes.add(id) }
    override fun navigateToPlace(place: Favourite) { navigatedPlaces.add(place) }
    override fun rideSavedRoute(ref: SavedRouteRef) { riddenRoutes.add(ref) }
    override fun selectCandidate(index: Int) {
        selectedCandidateIndex = index
        ownUi.value = ownUi.value.copy(selectedCandidateIndex = index)
    }
    override fun startSelectedRoute() { startedCount += 1 }
    override fun cancelDestination() { cancelledCount += 1 }
    override fun endRide() { endRideCount += 1 }
}

@OptIn(ExperimentalCoroutinesApi::class)
class CarNavigationCoordinatorTests {
    private fun coord(lat: Double, lon: Double): Coordinate = Coordinate.of(lat, lon)!!

    private fun candidate(id: Int, name: String): PlannedCandidate {
        val line = listOf(coord(28.61, 77.20), coord(28.62, 77.21))
        val route = PlannedRoute(
            steps = emptyList(),
            expectedTravelSeconds = 180.0
        )
        return PlannedCandidate(
            route = route,
            line = line,
            option = RouteOption(id, name, 1_500.0, 180.0, false, false, 1.0, RouteSource.ON_DEVICE)
        )
    }

    @Test
    fun staleInstallCompletionIsIgnoredAfterDisconnect() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val clock = FakeClock()
        val ports = FakeCarPorts(clock, scope)
        val surface = FakeCarSurface().apply { autoInstall = false }
        val coordinator = CarNavigationCoordinator(ports, surface)

        coordinator.connect()
        val stale = surface.pendingInstall!!
        coordinator.disconnect()
        stale(true)
        scope.runCurrent()

        assertEquals(0, ports.catchUpCalls)
    }

    @Test
    fun destinationsShowAllFourSectionsAndDisconnectPreservesPhoneRide() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val clock = FakeClock()
        val ports = FakeCarPorts(clock, scope)
        val home = Favourite(label = "Home", coordinate = coord(28.60, 77.20))
        val work = Favourite(label = "Work", coordinate = coord(28.65, 77.25))
        val fav = Favourite(label = "Cafe", coordinate = coord(28.63, 77.22))
        val recent = Favourite(label = "Pass", coordinate = coord(28.70, 77.30))
        ports.places.value = SavedPlaces(home = home, work = work, recents = listOf(recent))
        ports.favourites = listOf(fav)
        ports.savedRoutes = listOf(CarSavedRouteItem("route-1", "Hills Loop"))

        val surface = FakeCarSurface()
        val coordinator = CarNavigationCoordinator(ports, surface)
        coordinator.connect()
        scope.runCurrent()

        assertEquals(1, ports.catchUpCalls)
        coordinator.showDestinations()
        assertEquals(
            listOf("Shortcuts", "Favourites", "Recent", "Saved routes"),
            surface.placesShown.map { it.title }
        )
        assertEquals(listOf("Home", "Work"), surface.placesShown[0].places.map { it.title })

        val session = SessionId()
        ports.ownUi.value = OwnRideUiState(
            phase = OwnRidePhase.NAVIGATING,
            destination = RideDestination(coordinate = fav.coordinate, label = fav.label, provenance = DestinationProvenance.MANUAL),
            candidates = listOf(candidate(0, "Fast")),
            activeRouteLine = listOf(coord(28.61, 77.20), fav.coordinate)
        )
        ports.companion.update(
            session = session,
            generation = RouteGeneration(1),
            snapshot = NavigationSnapshot(
                session = session,
                generation = RouteGeneration(1),
                state = NavigationState.Active,
                step = GuidanceStep(maneuver = Maneuver.TURN_LEFT, distanceMetres = 200, roadText = "MG Rd", sequence = 1),
                remainingMetres = 1_200,
                remainingSeconds = 120,
                observedAt = clock.now,
                measurementAt = clock.now
            ),
            now = clock.now,
            eligible = true,
            bend = null,
            calls = emptyList(),
            weather = emptyList()
        )
        scope.runCurrent()
        assertNotNull(surface.activeTrip)

        coordinator.disconnect()
        assertEquals(0, ports.endRideCount)
        assertEquals(listOf(false), surface.endedArrivedFlags)
    }

    @Test
    fun groupSosSurvivesGenerationChangeAndArrivalFiresOnce() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val clock = FakeClock()
        val ports = FakeCarPorts(clock, scope)
        val surface = FakeCarSurface()
        val coordinator = CarNavigationCoordinator(ports, surface)
        coordinator.connect()
        scope.runCurrent()

        val session = SessionId()
        val callId = UUID.randomUUID()
        val dest = RideDestination(coordinate = coord(28.62, 77.21), label = "Cafe", provenance = DestinationProvenance.MANUAL)
        ports.ownUi.value = OwnRideUiState(
            phase = OwnRidePhase.NAVIGATING,
            destination = dest,
            candidates = listOf(candidate(0, "Fast")),
            activeRouteLine = listOf(coord(28.61, 77.20), dest.coordinate)
        )
        ports.companion.update(
            session = session,
            generation = RouteGeneration(1),
            snapshot = NavigationSnapshot(
                session = session,
                generation = RouteGeneration(1),
                state = NavigationState.Active,
                step = GuidanceStep(maneuver = Maneuver.TURN_LEFT, distanceMetres = 150, roadText = "Main", sequence = 1),
                remainingMetres = 300,
                remainingSeconds = 30,
                observedAt = clock.now,
                measurementAt = clock.now
            ),
            now = clock.now,
            eligible = true,
            bend = null,
            calls = listOf(CompanionCall(callId, "Alex needs help")),
            weather = emptyList()
        )
        scope.runCurrent()
        assertEquals(1, surface.sosAlerts.size)

        clock.nowInstant = clock.nowInstant + 1.seconds
        ports.companion.update(
            session = session,
            generation = RouteGeneration(2),
            snapshot = NavigationSnapshot(
                session = session,
                generation = RouteGeneration(2),
                state = NavigationState.Arrived,
                step = null,
                remainingMetres = 0,
                remainingSeconds = 0,
                observedAt = clock.now,
                measurementAt = clock.now
            ),
            now = clock.now,
            eligible = true,
            bend = null,
            calls = listOf(CompanionCall(callId, "Alex needs help")),
            weather = emptyList()
        )
        scope.runCurrent()

        assertEquals("Alex needs help", surface.sosAlerts.single().invoke())
        assertEquals(listOf(true), surface.endedArrivedFlags)

        // Repeated arrival in same session does not fire endGuidance again.
        ports.companion.update(
            session = session,
            generation = RouteGeneration(2),
            snapshot = NavigationSnapshot(
                session = session,
                generation = RouteGeneration(2),
                state = NavigationState.Arrived,
                step = null,
                remainingMetres = 0,
                remainingSeconds = 0,
                observedAt = clock.now,
                measurementAt = clock.now
            ),
            now = clock.now,
            eligible = true,
            bend = null,
            calls = listOf(CompanionCall(callId, "Alex needs help")),
            weather = emptyList()
        )
        scope.runCurrent()
        assertEquals(1, surface.endedArrivedFlags.size)
    }

    @Test
    fun crashAcknowledgementAllowsRealMatchingIncidentOnlyAndFixExpires() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val clock = FakeClock()
        val ports = FakeCarPorts(clock, scope)
        val surface = FakeCarSurface()
        val coordinator = CarNavigationCoordinator(ports, surface)
        coordinator.connect()
        scope.runCurrent()

        val id = UUID.randomUUID()
        val other = UUID.randomUUID()
        val session = SessionId()
        ports.companion.update(
            session = session,
            generation = RouteGeneration(1),
            snapshot = null,
            now = clock.now,
            eligible = false,
            bend = null,
            calls = emptyList(),
            weather = emptyList(),
            crash = CompanionCrashAlert(id, "Checking in")
        )
        scope.runCurrent()

        // Rehearsal / no real incident rejected.
        ports.realIncident = null
        coordinator.acknowledgeCrash(id)
        assertTrue(ports.ackedCrashes.isEmpty())

        // Mismatched ID rejected.
        ports.realIncident = other
        coordinator.acknowledgeCrash(id)
        assertTrue(ports.ackedCrashes.isEmpty())

        // Matching real incident accepted.
        ports.realIncident = id
        coordinator.acknowledgeCrash(id)
        assertEquals(listOf(id), ports.ackedCrashes)

        // Fix freshness expiry clears rider marker on map.
        val sample = LocationSample(
            coordinate = coord(28.61, 77.20),
            horizontalAccuracy = 8.0,
            timestampMs = clock.wallNowMs
        )
        ports.latestFix.value = AdmittedFix(sample, clock.now, clock.now + 3.seconds)
        scope.runCurrent()
        assertNotNull(surface.mapUpdates.last().fix)

        clock.nowInstant = clock.nowInstant + 3.seconds
        scope.advanceTimeBy(3_001L)
        scope.runCurrent()
        assertNull(surface.mapUpdates.last().fix)

        // Start route only works when in PREVIEW.
        ports.ownUi.value = OwnRideUiState(
            phase = OwnRidePhase.PREVIEW,
            candidates = listOf(candidate(0, "Fast"), candidate(1, "Flowing"))
        )
        scope.runCurrent()
        coordinator.startRoute(1)
        assertEquals(1, ports.selectedCandidateIndex)
        assertEquals(1, ports.startedCount)
        assertFalse(surface.alerts.any { it.first })
    }

    @Test
    fun activeGuidanceStartsEvenWhenCandidatesAreEmpty() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val clock = FakeClock()
        val ports = FakeCarPorts(clock, scope)
        val surface = FakeCarSurface()
        val coordinator = CarNavigationCoordinator(ports, surface)
        coordinator.connect()
        scope.runCurrent()

        val dest = RideDestination(coordinate = coord(28.62, 77.21), label = "Cafe", provenance = DestinationProvenance.MANUAL)
        ports.ownUi.value = OwnRideUiState(
            phase = OwnRidePhase.NAVIGATING,
            destination = dest,
            candidates = emptyList(),
            activeRouteLine = listOf(coord(28.61, 77.20), dest.coordinate)
        )
        scope.runCurrent()

        assertNotNull(surface.activeTrip)
        assertEquals("Cafe", surface.activeTrip?.title)
        assertTrue(surface.activeTrip!!.choices.isEmpty())
    }

    @Test
    fun previewCarriesPhonesSelectedIndexIncludingFourthTwistierCandidate() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val clock = FakeClock()
        val ports = FakeCarPorts(clock, scope)
        val surface = FakeCarSurface()
        val coordinator = CarNavigationCoordinator(ports, surface)
        coordinator.connect()
        scope.runCurrent()

        val dest = RideDestination(coordinate = coord(28.62, 77.21), label = "Hills", provenance = DestinationProvenance.MANUAL)
        ports.ownUi.value = OwnRideUiState(
            phase = OwnRidePhase.PREVIEW,
            destination = dest,
            candidates = listOf(candidate(0, "Fast"), candidate(1, "Flowing"), candidate(2, "Back road"), candidate(3, "Twisty")),
            selectedCandidateIndex = 3
        )
        scope.runCurrent()

        val preview = surface.previewTrip
        assertNotNull(preview)
        assertEquals("Twisty", preview!!.choices[preview.selectedIndex].name)
        coordinator.startRoute(preview.selectedIndex)
        assertEquals(3, ports.selectedCandidateIndex)
        assertEquals(1, ports.startedCount)
    }

    @Test
    fun simulationRideSendsNothingToAndroidAuto() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val clock = FakeClock()
        val ports = FakeCarPorts(clock, scope)
        val surface = FakeCarSurface()
        val coordinator = CarNavigationCoordinator(ports, surface)
        coordinator.connect()
        scope.runCurrent()

        val dest = RideDestination(coordinate = coord(28.62, 77.21), label = "Demo", provenance = DestinationProvenance.MANUAL)
        ports.ownUi.value = OwnRideUiState(
            phase = OwnRidePhase.PREVIEW,
            isSimulating = true,
            destination = dest,
            candidates = listOf(candidate(0, "Demo route"))
        )
        scope.runCurrent()
        assertNull("Simulation preview must not be sent to Android Auto", surface.previewTrip)
        assertTrue(surface.mapUpdates.last().line.isEmpty())

        ports.ownUi.value = OwnRideUiState(
            phase = OwnRidePhase.NAVIGATING,
            isSimulating = true,
            destination = dest,
            candidates = listOf(candidate(0, "Demo route")),
            activeRouteLine = listOf(coord(28.61, 77.20), dest.coordinate)
        )
        scope.runCurrent()
        assertNull("Simulation guidance must not start on Android Auto", surface.activeTrip)
        assertTrue("Simulation line must not be drawn on Android Auto", surface.mapUpdates.last().line.isEmpty())
    }
}
