package com.clusternav.android.car

import com.clusternav.android.AppContainer
import com.clusternav.android.companion.CompanionCoordinator
import com.clusternav.android.group.GroupUiState
import com.clusternav.android.navigation.OwnRidePhase
import com.clusternav.android.navigation.OwnRideUiState
import com.clusternav.android.ui.ride.formatDistance
import com.clusternav.core.companion.CompanionCrashAlert
import com.clusternav.core.companion.CompanionFeed
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.destinations.Favourite
import com.clusternav.core.destinations.SavedPlaces
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.RideClock
import com.clusternav.core.domain.SessionId
import com.clusternav.core.guidance.AdmittedFix
import com.clusternav.core.guidance.LocationSample
import com.clusternav.core.guidance.SharpBend
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.RideDestination
import com.clusternav.core.session.RideHealthEvaluator
import com.clusternav.core.session.SavedRouteRef
import com.clusternav.core.weather.WeatherHazard
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.roundToLong

data class CarSavedRouteItem(
    val id: String,
    val name: String
)

interface CarNavigationPorts {
    val clock: RideClock
    val scope: CoroutineScope
    val companion: CompanionCoordinator
    val ownUi: StateFlow<OwnRideUiState>
    val groupUi: StateFlow<GroupUiState>
    val latestFix: StateFlow<AdmittedFix?>
    val places: StateFlow<SavedPlaces>
    val favourites: List<Favourite>
    val savedRoutes: List<CarSavedRouteItem>
    fun catchUpCrashSafety()
    fun realCrashIncidentId(): UUID?
    fun acknowledgeRealCrash(id: UUID)
    fun navigateToPlace(place: Favourite)
    fun rideSavedRoute(ref: SavedRouteRef)
    fun selectCandidate(index: Int)
    fun startSelectedRoute()
    fun cancelDestination()
    fun endRide()
}

class AppContainerCarPorts(private val container: AppContainer) : CarNavigationPorts {
    override val clock: RideClock get() = container.clock
    override val scope: CoroutineScope get() = container.appScope
    override val companion: CompanionCoordinator get() = container.companionCoordinator
    override val ownUi: StateFlow<OwnRideUiState> get() = container.ownNavigation.ui
    override val groupUi: StateFlow<GroupUiState> get() = container.groupRide.ui
    override val latestFix: StateFlow<AdmittedFix?> get() = container.locationSource.latestFix
    override val places: StateFlow<SavedPlaces> get() = container.savedPlacesStore.places
    override val favourites: List<Favourite>
        get() = container.savedPlacesStore.favourites.value.items

    override val savedRoutes: List<CarSavedRouteItem>
        get() = container.routeLibrary.routes.value.map { CarSavedRouteItem(it.id, it.name) }

    override fun catchUpCrashSafety() {
        container.crashWatch.catchUp()
    }

    override fun realCrashIncidentId(): UUID? {
        val incident = container.crashWatch.incident.value ?: return null
        return if (!incident.rehearsal) incident.id else null
    }

    override fun acknowledgeRealCrash(id: UUID) {
        container.crashWatch.okay(id)
    }

    override fun navigateToPlace(place: Favourite) {
        container.ownNavigation.planTo(
            RideDestination(
                coordinate = place.coordinate,
                label = place.label.ifBlank { "Destination" },
                provenance = DestinationProvenance.MANUAL
            )
        )
    }

    override fun rideSavedRoute(ref: SavedRouteRef) {
        container.ownNavigation.rideRoute(ref)
    }

    override fun selectCandidate(index: Int) {
        container.ownNavigation.selectCandidate(index)
    }

    override fun startSelectedRoute() {
        container.ownNavigation.startSelectedRoute()
    }

    override fun cancelDestination() {
        container.ownNavigation.cancelDestination()
    }

    override fun endRide() {
        container.ownNavigation.endRide(userEnded = true)
    }
}

class CarNavigationCoordinator(
    private val ports: CarNavigationPorts,
    private val surface: CarSurface
) : CarSurfaceDelegate {
    private var connected = false
    private var ready = false
    private var connectionId: UUID? = null
    private var eventObserver: UUID? = null
    private var stateObserver: UUID? = null
    private val collectorJobs = mutableListOf<Job>()
    private var fixExpiryJob: Job? = null
    private var fixExpiresAt: MonotonicInstant? = null

    private var preview: CarTrip? = null
    private var previewCandidateIndices: List<Int> = emptyList()
    private var activeTrip: CarTrip? = null
    private var arrivedSession: SessionId? = null
    private var lastError: String? = null
    private var lastCrash: CompanionCrashAlert? = null

    fun connect() {
        if (connected) return
        connected = true
        val id = UUID.randomUUID()
        connectionId = id
        surface.delegate = this
        surface.installRoot { success ->
            if (!connected || ready || connectionId != id) return@installRoot
            if (!success) {
                disconnect()
                return@installRoot
            }
            ready = true
            ports.catchUpCrashSafety()
            stateObserver = ports.companion.observeState {
                if (connected && ready && connectionId == id) {
                    surface.revalidateNavigationAlerts()
                    refresh()
                }
            }
            eventObserver = ports.companion.observeEvents { events ->
                if (connected && ready && connectionId == id) {
                    receive(events)
                }
            }
            collectorJobs.add(
                ports.scope.launch {
                    ports.ownUi.collect {
                        if (connected && ready && connectionId == id) refresh()
                    }
                }
            )
            collectorJobs.add(
                ports.scope.launch {
                    ports.groupUi.collect {
                        if (connected && ready && connectionId == id) refresh()
                    }
                }
            )
            collectorJobs.add(
                ports.scope.launch {
                    ports.latestFix.collect {
                        if (connected && ready && connectionId == id) refresh()
                    }
                }
            )
            showExistingAlerts()
            refresh()
        }
    }

    fun disconnect() {
        if (!connected) return
        connected = false
        ready = false
        connectionId = null
        surface.revalidateNavigationAlerts()
        eventObserver?.let { ports.companion.removeEventObserver(it) }
        stateObserver?.let { ports.companion.removeStateObserver(it) }
        eventObserver = null
        stateObserver = null
        collectorJobs.forEach { it.cancel() }
        collectorJobs.clear()
        clearFixTimer()
        if (preview != null) {
            surface.hidePreview()
            preview = null
            previewCandidateIndices = emptyList()
        }
        if (activeTrip != null) {
            surface.endGuidance(arrived = false)
            activeTrip = null
        }
        lastCrash = null
        surface.updateCrashAlert(null)
        surface.delegate = null
    }

    override fun showDestinations() {
        if (!connected || !ready) return
        val sections = mutableListOf<CarPlaceSection>()
        val places = ports.places.value
        val shortcuts = buildList {
            places.home?.let { add(CarPlace("Home", CarDestination.Place(it))) }
            places.work?.let { add(CarPlace("Work", CarDestination.Place(it))) }
        }
        if (shortcuts.isNotEmpty()) sections.add(CarPlaceSection("Shortcuts", shortcuts))

        val favourites = ports.favourites.map {
            CarPlace(it.label.trim().ifEmpty { "Saved place" }, CarDestination.Place(it))
        }
        if (favourites.isNotEmpty()) sections.add(CarPlaceSection("Favourites", favourites))

        val recents = places.recents.map {
            CarPlace(it.label.trim().ifEmpty { "Saved place" }, CarDestination.Place(it))
        }
        if (recents.isNotEmpty()) sections.add(CarPlaceSection("Recent", recents))

        val routes = ports.savedRoutes.map {
            CarPlace(it.name.trim().ifEmpty { "Saved route" }, CarDestination.Route(SavedRouteRef(id = it.id)))
        }
        if (routes.isNotEmpty()) sections.add(CarPlaceSection("Saved routes", routes))

        surface.showPlaces(sections)
    }

    override fun selectDestination(destination: CarDestination) {
        if (!connected || !ready) return
        when (destination) {
            is CarDestination.Place -> ports.navigateToPlace(destination.place)
            is CarDestination.Route -> ports.rideSavedRoute(destination.route)
        }
    }

    override fun previewRoute(index: Int) {
        if (!connected || !ready) return
        val candidateIndex = previewCandidateIndices.getOrElse(index) { index }
        ports.selectCandidate(candidateIndex)
    }

    override fun startRoute(index: Int) {
        if (!connected || !ready) return
        val ui = ports.ownUi.value
        if (ui.phase != OwnRidePhase.PREVIEW) return
        val candidateIndex = previewCandidateIndices.getOrElse(index) { index }
        if (candidateIndex !in ui.candidates.indices) return
        ports.selectCandidate(candidateIndex)
        if (ports.ownUi.value.selectedCandidateIndex != candidateIndex) return
        ports.startSelectedRoute()
    }

    override fun cancelRoute() {
        if (!connected) return
        val phase = ports.ownUi.value.phase
        if (phase == OwnRidePhase.IDLE) return
        if (activeTrip != null) {
            surface.endGuidance(arrived = false)
            activeTrip = null
        }
        if (preview != null) {
            surface.hidePreview()
            preview = null
            previewCandidateIndices = emptyList()
        }
        when (phase) {
            OwnRidePhase.CONFIRMING, OwnRidePhase.PREVIEW -> ports.cancelDestination()
            OwnRidePhase.NAVIGATING, OwnRidePhase.AT_STOP, OwnRidePhase.ARRIVED, OwnRidePhase.FREE_RIDE ->
                ports.endRide()
            OwnRidePhase.IDLE -> Unit
        }
        if (ready) refresh()
    }

    override fun acknowledgeCrash(id: UUID) {
        if (!connected || !ready) return
        if (ports.companion.state.value.crash?.id != id) return
        val realIncidentId = ports.realCrashIncidentId() ?: return
        if (realIncidentId != id) return
        ports.acknowledgeRealCrash(id)
    }

    private fun refresh() {
        if (!connected) return
        val ui = ports.ownUi.value
        val state = ports.companion.state.value
        if (state.crash != lastCrash) {
            lastCrash = state.crash
            surface.updateCrashAlert(state.crash)
        }

        val line = if (ui.isSimulating) emptyList() else routeLine(ui)
        val fix = currentFix()
        val group = ports.groupUi.value
        surface.renderMap(
            CarMapContent(
                line = line,
                fix = fix,
                metresToTurn = if (ui.isSimulating) null else state.navigation?.step?.distanceMetres?.toDouble(),
                markers = group.riders,
                meeting = group.meet?.at,
                isPreview = !ui.isSimulating && ui.phase == OwnRidePhase.PREVIEW
            )
        )

        val idle = ui.phase == OwnRidePhase.IDLE || ui.isSimulating
        surface.setControls(placesEnabled = idle, cancelEnabled = !idle)

        if (ui.isSimulating) {
            if (preview != null) {
                surface.hidePreview()
                preview = null
                previewCandidateIndices = emptyList()
            }
            if (activeTrip != null) {
                surface.endGuidance(arrived = false)
                activeTrip = null
            }
            return
        }

        when (ui.phase) {
            OwnRidePhase.PREVIEW -> {
                val trip = buildTrip(ui, line, fix)
                if (trip != null && preview != trip) {
                    preview = trip
                    surface.showPreview(trip)
                }
            }
            OwnRidePhase.NAVIGATING, OwnRidePhase.AT_STOP, OwnRidePhase.ARRIVED -> {
                if (preview != null) {
                    surface.hidePreview()
                    preview = null
                }
                if (activeTrip == null && (arrivedSession == null || arrivedSession != state.session)) {
                    val trip = buildActiveTrip(ui, line, fix)
                    if (trip != null) {
                        activeTrip = trip
                        surface.beginGuidance(trip)
                    }
                }
                if (state.navigation?.state == NavigationState.Arrived || ui.phase == OwnRidePhase.ARRIVED) {
                    finishArrival(state.session)
                }
                if (activeTrip != null) {
                    surface.updateGuidance(state.navigation)
                }
            }
            OwnRidePhase.IDLE, OwnRidePhase.CONFIRMING, OwnRidePhase.FREE_RIDE -> {
                if (preview != null) {
                    surface.hidePreview()
                    preview = null
                }
                if (activeTrip != null) {
                    surface.endGuidance(arrived = false)
                    activeTrip = null
                }
                if (state.session == null) {
                    arrivedSession = null
                }
            }
        }

        val error = ui.routeError
        if (error != null && error != lastError) {
            surface.showNavigationAlert(urgent = false) {
                if (connected && ports.ownUi.value.routeError == error) error else null
            }
        }
        lastError = error
    }

    private fun routeLine(ui: OwnRideUiState): List<Coordinate> {
        if (ui.activeRouteLine.isNotEmpty() &&
            (ui.phase == OwnRidePhase.NAVIGATING || ui.phase == OwnRidePhase.AT_STOP || ui.phase == OwnRidePhase.ARRIVED)
        ) {
            return ui.activeRouteLine
        }
        return ui.selectedCandidate?.line.orEmpty()
    }

    private fun currentFix(): LocationSample? {
        val now = ports.clock.now
        val fix = ports.latestFix.value ?: run {
            clearFixTimer()
            return null
        }
        val accuracy = fix.sample.horizontalAccuracy
        if (fix.measuredAt > now || !accuracy.isFinite() || accuracy !in 0.0..MAX_FIX_ACCURACY_METRES) {
            clearFixTimer()
            return null
        }
        val maxExpiry = fix.measuredAt + RideHealthEvaluator.MAX_MEASUREMENT_AGE
        val expiry = if (fix.expiresAt < maxExpiry) fix.expiresAt else maxExpiry
        if (now >= expiry) {
            clearFixTimer()
            return null
        }
        if (fixExpiresAt != expiry) {
            clearFixTimer()
            fixExpiresAt = expiry
            val delayMs = (expiry - now).inWholeMilliseconds.coerceAtLeast(1L)
            val id = connectionId
            fixExpiryJob = ports.scope.launch {
                delay(delayMs)
                if (connected && connectionId == id) {
                    fixExpiryJob = null
                    fixExpiresAt = null
                    refresh()
                }
            }
        }
        return fix.sample
    }

    private fun clearFixTimer() {
        fixExpiryJob?.cancel()
        fixExpiryJob = null
        fixExpiresAt = null
    }

    private fun buildTrip(ui: OwnRideUiState, line: List<Coordinate>, fix: LocationSample?): CarTrip? {
        val destination = ui.destination?.coordinate ?: return null
        val title = ui.destination.label.ifBlank { "Destination" }
        if (ui.candidates.isEmpty()) return null
        val indices = if (ui.candidates.size <= 3) {
            ui.candidates.indices.toList()
        } else if (ui.selectedCandidateIndex >= 3 && ui.selectedCandidateIndex in ui.candidates.indices) {
            listOf(0, 1, ui.selectedCandidateIndex)
        } else {
            listOf(0, 1, 2)
        }
        val options = indices.map { ui.candidates[it].option }
        val selected = indices.indexOf(ui.selectedCandidateIndex).takeIf { it >= 0 } ?: 0
        val origin = line.firstOrNull() ?: fix?.coordinate ?: return null
        previewCandidateIndices = indices
        return CarTrip(
            origin = origin,
            destination = destination,
            title = title,
            choices = options,
            selectedIndex = selected
        )
    }

    private fun buildActiveTrip(ui: OwnRideUiState, line: List<Coordinate>, fix: LocationSample?): CarTrip? {
        val destination = ui.destination?.coordinate ?: return null
        val title = ui.destination.label.ifBlank { "Destination" }
        val origin = line.firstOrNull() ?: fix?.coordinate ?: destination
        return CarTrip(
            origin = origin,
            destination = destination,
            title = title,
            choices = ui.candidates.take(3).map { it.option }
        )
    }

    private fun receive(events: List<CompanionFeed.Event>) {
        if (!connected) return
        for (event in events) {
            when (event) {
                is CompanionFeed.Event.SharpBendAlert -> {
                    val bend = event.bend
                    surface.showNavigationAlert(
                        urgent = true,
                        currentText = currentAlert(sameGeneration = true) { state ->
                            val current = state.bend ?: return@currentAlert null
                            if (!current.along.isFinite() || !bend.along.isFinite()) return@currentAlert null
                            if (current.along.roundToLong() != bend.along.roundToLong() ||
                                current.isLeft != bend.isLeft ||
                                current.isHairpin != bend.isHairpin
                            ) {
                                return@currentAlert null
                            }
                            bendText(current)
                        }
                    )
                }
                is CompanionFeed.Event.GroupSOS -> {
                    val call = event.call
                    surface.showGroupSOS(
                        currentText = currentAlert(sameGeneration = false, checkSession = false) { state ->
                            state.calls.firstOrNull { it.id == call.id }?.text
                        }
                    )
                }
                is CompanionFeed.Event.Weather -> {
                    val hazard = event.hazard
                    surface.showNavigationAlert(
                        urgent = false,
                        currentText = currentAlert(sameGeneration = true) { state ->
                            if (hazard in state.weather) weatherText(hazard) else null
                        }
                    )
                }
                is CompanionFeed.Event.Crash -> {
                    val current = ports.companion.state.value.crash
                    if (current != null && current.id == event.alert.id) {
                        lastCrash = current
                        surface.updateCrashAlert(current)
                    }
                }
                CompanionFeed.Event.Arrival -> {
                    if (ports.companion.state.value.navigation?.state == NavigationState.Arrived) {
                        finishArrival(ports.companion.state.value.session)
                    }
                }
                CompanionFeed.Event.Stopped -> {
                    if (ports.companion.state.value.session == null && activeTrip != null) {
                        surface.endGuidance(arrived = false)
                        activeTrip = null
                    }
                }
                is CompanionFeed.Event.NewStep,
                is CompanionFeed.Event.Approach,
                is CompanionFeed.Event.DistanceMilestone -> Unit
            }
        }
    }

    private fun showExistingAlerts() {
        val state = ports.companion.state.value
        val replay = mutableListOf<CompanionFeed.Event>()
        state.crash?.let { replay.add(CompanionFeed.Event.Crash(it)) }
        state.calls.forEach { replay.add(CompanionFeed.Event.GroupSOS(it)) }
        state.bend?.let { replay.add(CompanionFeed.Event.SharpBendAlert(it)) }
        state.weather.forEach { replay.add(CompanionFeed.Event.Weather(it)) }
        receive(replay)
    }

    private fun finishArrival(session: SessionId?) {
        if (session == null || arrivedSession == session || activeTrip == null) return
        arrivedSession = session
        surface.endGuidance(arrived = true)
        activeTrip = null
    }

    private fun currentAlert(
        sameGeneration: Boolean,
        checkSession: Boolean = true,
        text: (CompanionFeed.State) -> String?
    ): () -> String? {
        val session = ports.companion.state.value.session
        val generation = ports.companion.state.value.generation
        val conn = connectionId
        return {
            if (!connected || !ready || connectionId != conn) {
                null
            } else {
                val state = ports.companion.state.value
                if ((checkSession && state.session != session) ||
                    (sameGeneration && state.generation != generation)
                ) {
                    null
                } else {
                    text(state)
                }
            }
        }
    }

    companion object {
        const val MAX_FIX_ACCURACY_METRES = 50.0

        private fun bendText(bend: SharpBend): String {
            val name = if (bend.isHairpin) "Hairpin" else "Sharp bend"
            val side = if (bend.isLeft) "left" else "right"
            return "$name $side in ${formatDistance(bend.distanceMetres)}."
        }

        private fun weatherText(hazard: WeatherHazard): String = when (hazard) {
            WeatherHazard.THUNDERSTORM -> "Thunderstorms on the route ahead."
            WeatherHazard.GUSTS -> "Strong wind gusts on the route ahead."
            WeatherHazard.RAIN -> "Rain on the route ahead."
            WeatherHazard.COLDER -> "Much colder weather on the route ahead."
        }
    }
}
