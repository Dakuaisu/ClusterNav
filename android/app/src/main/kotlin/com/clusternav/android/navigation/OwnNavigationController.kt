package com.clusternav.android.navigation

import android.content.Context
import android.os.Build
import android.os.PowerManager
import com.clusternav.android.ble.BikeLinkController
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.location.LocationOwner
import com.clusternav.android.packs.OfflinePackStore
import com.clusternav.android.persistence.HeldRoutes
import com.clusternav.android.persistence.IncomingInbox
import com.clusternav.android.persistence.IncomingStatus
import com.clusternav.android.persistence.RecoveryStore
import com.clusternav.android.persistence.RidePlanStore
import com.clusternav.android.persistence.RideSettingsStore
import com.clusternav.android.persistence.RouteLibrary
import com.clusternav.android.persistence.SavedPlacesStore
import com.clusternav.android.persistence.SavedRoute
import com.clusternav.android.weather.RouteWeatherCoordinator
import com.clusternav.android.weather.RouteWeatherState
import com.clusternav.core.destinations.Favourite
import com.clusternav.core.destinations.FavouritesList
import com.clusternav.core.destinations.RidePlan
import com.clusternav.core.destinations.RidePlanList
import com.clusternav.core.routing.ElevationProfile
import com.clusternav.core.routing.RouteWaypoint
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.diagnostics.DiagnosticsLog
import com.clusternav.core.domain.BikeLinkState
import com.clusternav.core.domain.GuidanceStep
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.guidance.AdmittedFix
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.domain.RideClock
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.drivers.ClusterGuidance
import com.clusternav.core.guidance.DrivingSide
import com.clusternav.core.guidance.FollowCamera
import com.clusternav.core.guidance.GuidanceEngine
import com.clusternav.core.guidance.GuidanceEngineConfiguration
import com.clusternav.core.guidance.GuidanceEstimate
import com.clusternav.core.guidance.LocationFix
import com.clusternav.core.guidance.LocationSample
import com.clusternav.core.guidance.PlannedRoute
import com.clusternav.core.guidance.RouteRehearsal
import com.clusternav.core.guidance.SharpBend
import com.clusternav.core.guidance.estimate
import com.clusternav.core.guidance.secondsDouble
import com.clusternav.core.guidance.sharpBend
import com.clusternav.core.navigation.FixtureNavigationSource
import com.clusternav.core.navigation.FixtureRoute
import com.clusternav.core.navigation.NavigationMode
import com.clusternav.core.navigation.NavigationSource
import com.clusternav.core.navigation.NavigationSourceState
import com.clusternav.core.routing.BlockedRoad
import com.clusternav.core.routing.DirectionsQuery
import com.clusternav.core.routing.ForwardRoute
import com.clusternav.core.routing.PlannedCandidate
import com.clusternav.core.routing.RouteLine
import com.clusternav.core.routing.RouteAuthorization
import com.clusternav.core.routing.RoutePreferences
import com.clusternav.core.routing.RouteRequestFailure
import com.clusternav.core.routing.RouteRequestGate
import com.clusternav.core.routing.RouteRequestPolicy
import com.clusternav.core.routing.RouteResult
import com.clusternav.core.routing.RouteTicket
import com.clusternav.core.routing.InMemoryUsageCounterStore
import com.clusternav.core.routing.Twistiness
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.Itinerary
import com.clusternav.core.session.ItineraryPolicy
import com.clusternav.core.session.LegPhase
import com.clusternav.core.session.RecoveryOffer
import com.clusternav.core.session.RideContext
import com.clusternav.core.session.RideDestination
import com.clusternav.core.session.RideHealth
import com.clusternav.core.session.RideHealthEvaluator
import com.clusternav.core.session.RideHealthInput
import com.clusternav.core.session.RideId
import com.clusternav.core.session.SavedRouteRef
import com.clusternav.core.session.SessionCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

enum class OwnRidePhase {
    IDLE,
    CONFIRMING,
    PREVIEW,
    NAVIGATING,
    AT_STOP,
    ARRIVED,
    FREE_RIDE
}

data class FreeRideState(
    val rideId: RideId,
    val startedAtMs: Long,
    val elapsedSeconds: Double = 0.0,
    val distanceMetres: Double = 0.0,
    val speedMps: Double? = null,
    val altitudeMetres: Double? = null,
    val recording: Boolean = false,
    val hasGpsFix: Boolean = false
)

data class PendingDestination(
    val coordinate: Coordinate,
    val label: String,
    val provenance: DestinationProvenance = DestinationProvenance.MANUAL,
    val stops: List<RideDestination> = emptyList(),
    val inboxItemId: String? = null
)

data class OwnRideUiState(
    val phase: OwnRidePhase = OwnRidePhase.IDLE,
    val pendingDestination: PendingDestination? = null,
    val destination: RideDestination? = null,
    val stops: List<RideDestination> = emptyList(),
    val candidates: List<PlannedCandidate> = emptyList(),
    val selectedCandidateIndex: Int = 0,
    val activeRouteLine: List<Coordinate> = emptyList(),
    val isCalculating: Boolean = false,
    val routeError: String? = null,
    val outsideOfflineMap: Boolean = false,
    val snapshot: NavigationSnapshot? = null,
    val estimate: GuidanceEstimate? = null,
    val sharpBend: SharpBend? = null,
    val health: RideHealth? = null,
    val riderSample: LocationSample? = null,
    val followRider: Boolean = true,
    val cameraDistanceMetres: Double = 700.0,
    val cameraPitch: Double = 0.0,
    val blockedRoadsCount: Int = 0,
    val activeContext: RideContext? = null,
    val recoveryOffer: RecoveryOffer? = null,
    val speedMps: Double? = null,
    val altitudeMetres: Double? = null,
    val isSimulating: Boolean = false,
    val isPhoneHot: Boolean = false,
    val cockpitMode: Boolean = false,
    val voiceEnabled: Boolean = true,
    val waitingForLocationPermission: Boolean = false,
    val routeApproach: RouteApproach? = null,
    val nearestSkips: Double? = null,
    val joinsNearest: Boolean = false,
    val activeElevation: ElevationProfile? = null,
    val activeWaypoints: List<RouteWaypoint> = emptyList(),
    val routeBack: SavedRouteRef? = null,
    val routeMessage: String? = null,
    val savedRoutesLeadingToDestination: List<SavedRouteRef> = emptyList(),
    val freeRide: FreeRideState? = null,
    val asksAboutFreeRide: Boolean = false,
    val freeRideMessage: String? = null,
    val twistySearch: TwistySearchState = TwistySearchState.IDLE,
    val weather: RouteWeatherState = RouteWeatherState()
) {
    val selectedCandidate: PlannedCandidate?
        get() = candidates.getOrNull(selectedCandidateIndex)

    val twistiestIndex: Int?
        get() = Twistiness.standout(candidates.map { it.option.twistiness })

    val directionEligible: Boolean
        get() = health?.directionEligible == true

    val eligibleSnapshot: NavigationSnapshot?
        get() = snapshot?.takeIf {
            directionEligible && (it.state == NavigationState.Active || it.state == NavigationState.Arrived)
        }

    val eligibleStep: GuidanceStep?
        get() = eligibleSnapshot
            ?.takeIf { it.state == NavigationState.Active }
            ?.step
            ?.takeIf { it.maneuver != Maneuver.UNSUPPORTED && it.distanceMetres >= 0 }

    val labelledEstimate: GuidanceEstimate?
        get() = estimate?.takeIf { health?.estimating == true }
}

class OwnNavigationController(
    private val context: Context,
    private val clock: RideClock,
    private val location: AndroidLocationSource,
    private val router: OnDeviceRouter,
    private val packs: OfflinePackStore,
    private val coordinator: SessionCoordinator,
    private val bikeLink: BikeLinkController,
    private val settingsStore: RideSettingsStore,
    private val recoveryStore: RecoveryStore,
    val voice: AndroidVoiceGuide,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val routeGate: RouteRequestGate = RouteRequestGate(
        policy = RouteRequestPolicy.Unmetered,
        store = InMemoryUsageCounterStore(),
        clock = clock
    ),
    private val routeLibrary: RouteLibrary? = null,
    private val ridePlanStore: RidePlanStore? = null,
    private val heldRoutes: HeldRoutes? = null,
    private val incomingInbox: IncomingInbox? = null
) : NavigationSource {
    override val mode: NavigationMode = NavigationMode.OWN_NAVIGATION

    private val _state = MutableStateFlow(NavigationSourceState(mode))
    override val state: StateFlow<NavigationSourceState> = _state.asStateFlow()

    private val _ui = MutableStateFlow(OwnRideUiState())
    val ui: StateFlow<OwnRideUiState> = _ui.asStateFlow()

    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val routeStyle = RouteStyleCoordinator(scope)
    val loopCoordinator = LoopCoordinator(scope)
    private var weatherCoordinator: RouteWeatherCoordinator? = null
    private var weatherCollectJob: Job? = null
    var onRoadAlertsStop: (() -> Unit)? = null
    private var thermalListener: Any? = null
    private var engine: GuidanceEngine? = null
    private var routeLine: RouteLine? = null
    private var fixture: FixtureNavigationSource? = null
    private var tickerJob: Job? = null
    private var sessionId: SessionId? = null
    private var generation = RouteGeneration(0)
    private var blockedRoads = mutableListOf<BlockedRoad>()
    private data class ActiveRouteOperation(
        val id: UUID,
        val ticket: RouteTicket,
        val target: RideDestination,
        val context: RideContext,
        val session: SessionId?,
        val sourceGeneration: RouteGeneration?,
        val isPreview: Boolean,
        val inboxItemId: String? = null
    )

    private data class WaitingPlan(
        val destination: RideDestination,
        val stops: List<RideDestination> = emptyList(),
        val savedRouteRef: SavedRouteRef? = null,
        val savedLine: RouteLine? = null,
        val overrideContext: RideContext? = null,
        val preserveBlockedRoads: Boolean = false,
        val inboxItemId: String? = null
    )

    private data class WaitingSavedRoute(
        val ref: SavedRouteRef,
        val joinsNearest: Boolean,
        val overrideContext: RideContext?,
        val preserveBlockedRoads: Boolean
    )

    private var activeOperation: ActiveRouteOperation? = null
    private var pendingRouteJob: Job? = null
    private var pendingRouteAction: (() -> Unit)? = null
    private var pendingRouteCancel: (() -> Unit)? = null
    private var waitingPlan: WaitingPlan? = null
    private var waitingSavedRoute: WaitingSavedRoute? = null
    private var rideTabHidden: Boolean = false
    private var sampleListenerId: UUID? = null
    private var fixListenerId: UUID? = null
    private var followCamera = FollowCamera()
    private var lastEstimateSpokeForSeq: Int? = null
    private var lastAdmittedFix: AdmittedFix? = null
    private var lastSpeedOnRoute: Pair<Double, MonotonicInstant>? = null
    private var rideStartedAtMs: Long = 0L
    private var resumingRideId: RideId? = null
    private var resumingStartedAtMs: Long = 0L
    private var activeFollow: FollowedRoute? = null
    private var savedRouteFollow: FollowedRoute? = null
    private var activeJoinAlong: Double = 0.0
    private var activeApproaching: Boolean = false
    private var lastApproachRerouteAt: MonotonicInstant? = null
    private var lineProgressAlong: Double? = null
    private var previewFollow: FollowedRoute? = null
    private var previewJoinAlong: Double = 0.0
    private var previewApproach: RouteApproach? = null
    private var previewInboxItem: Pair<RideId, String>? = null
    private var freeRideAccumulator: com.clusternav.core.history.RideAccumulator? = null
    private var freeRideLastSampleMs: Long = 0L
    private var lastNavStateLogged: NavigationState? = null
    private var inGpsGap = false
    private var lastEstimateOn = false

    val locationGrantedFlow: StateFlow<Boolean>
        get() = location.permissionGranted

    val locationEnabled: StateFlow<Boolean>
        get() = location.locationEnabled

    fun hasNotificationPermission(): Boolean = location.hasNotificationPermission()

    var isOtherModeActive: () -> Boolean = { false }
    var onDiagnosticsEvent: ((DiagnosticsLog.Event) -> Unit)? = null
    var onRideCompleted: ((RideContext, Long, Double) -> Unit)? = null
    var onRideLocationSample: ((LocationSample) -> Unit)? = null
    var onRideAdmittedFix: ((AdmittedFix) -> Unit)? = null
    var onRideStarted: ((RideContext) -> Unit)? = null
    var onRideResumed: ((RideContext, Long) -> Unit)? = null
    var onRideArrived: ((RideContext) -> Unit)? = null
    var onRideEnded: (() -> Unit)? = null
    var onRideEndedKeepingGroup: (() -> Unit)? = null
    var onFreeRideStarted: ((RideId, Long, Boolean) -> Unit)? = null
    var onFreeRideEnded: ((RideId, Long, Double, Double, Boolean) -> Boolean)? = null
    var onFreeRideSaved: (() -> Unit)? = null

    init {
        followCamera = FollowCamera(settingsStore.settings.value.followZoomBias)
        fixListenerId = location.addAdmittedFixListener { admitted -> onFix(admitted) }
        sampleListenerId = location.addSampleListener { sample -> handleSample(sample) }
        val pm = powerManager
        if (pm != null) {
            val listener = PowerManager.OnThermalStatusChangedListener { status ->
                val hot = status >= PowerManager.THERMAL_STATUS_SEVERE
                if (_ui.value.isPhoneHot != hot) {
                    onDiagnosticsEvent?.invoke(DiagnosticsLog.Event.Heat(hot))
                }
                _ui.value = _ui.value.copy(isPhoneHot = hot)
            }
            thermalListener = listener
            try {
                pm.addThermalStatusListener(listener)
            } catch (_: Exception) {
            }
        }
        refreshRecoveryOffer()
        syncVoiceConfig()
    }

    fun syncVoiceConfig() {
        val s = settingsStore.settings.value
        voice.configure(
            enabled = s.voiceEnabled,
            style = s.voiceStyle,
            voiceName = s.voiceName,
            languageCode = s.voiceLanguageCode,
            allowSpeakerFallback = s.allowSpeakerFallback,
            headsetWake = s.headsetWake,
            headsetWakeLeadMs = s.headsetWakeLeadMs
        )
        _ui.value = _ui.value.copy(voiceEnabled = s.voiceEnabled)
        engine?.setDrivingSide(s.drivingSide.resolved())
        refreshWeather()
    }

    fun attachWeather(coordinator: RouteWeatherCoordinator) {
        weatherCoordinator = coordinator
        coordinator.onRefresh = { refreshWeather() }
        coordinator.isOnRoute = {
            val state = _ui.value
            state.phase == OwnRidePhase.NAVIGATING &&
                state.snapshot?.state == NavigationState.Active &&
                !activeApproaching
        }
        weatherCollectJob?.cancel()
        weatherCollectJob = scope.launch {
            coordinator.state.collect { weatherState ->
                _ui.value = _ui.value.copy(weather = weatherState)
            }
        }
        refreshWeather()
    }

    fun refreshWeather() {
        val w = weatherCoordinator ?: return
        val current = _ui.value
        if (!settingsStore.settings.value.weatherAlongRoute || current.isSimulating || !w.isAvailable) {
            w.pause()
            return
        }
        when (current.phase) {
            OwnRidePhase.NAVIGATING, OwnRidePhase.AT_STOP -> {
                val ctx = current.activeContext ?: return w.pause()
                val line = routeLine ?: return w.pause()
                val along = (engine?.progressMetres ?: 0.0).coerceIn(0.0, line.length)
                val points = line.ahead(along, line.length)
                val snap = current.snapshot?.takeIf {
                    it.session == sessionId && it.generation == generation
                }
                val seconds = snap?.remainingSeconds?.toDouble()
                    ?: (line.seconds * maxOf(line.length - along, 0.0) / line.length)
                val elevation = if (ctx.isFinalLeg) current.activeElevation else null
                val elevationLine = if (ctx.isFinalLeg) activeFollow?.line else null
                w.update(points, seconds, ctx.itinerary, elevation, elevationLine, riding = true)
            }
            OwnRidePhase.PREVIEW -> {
                val ctx = current.activeContext ?: return w.pause()
                val candidate = current.selectedCandidate ?: return w.pause()
                val points = candidate.route.steps.flatMap { it.points }
                val elevation = if (ctx.isFinalLeg) current.activeElevation else null
                val elevationLine = if (ctx.isFinalLeg) previewFollow?.line else null
                w.update(points, candidate.option.expectedSeconds, ctx.itinerary, elevation, elevationLine, riding = false)
            }
            else -> w.pause()
        }
    }

    fun refreshRecoveryOffer() {
        _ui.value = _ui.value.copy(recoveryOffer = recoveryStore.pendingOffer(clock.wallNowMs))
    }

    fun setRideTabVisible(visible: Boolean) {
        rideTabHidden = !visible
        if (visible) {
            location.acquire(LocationOwner.RIDE_TAB)
            if (waitingPlan != null || waitingSavedRoute != null) {
                location.acquire(LocationOwner.PLANNING)
            }
            onLocationPermissionChanged()
        } else {
            location.release(LocationOwner.RIDE_TAB)
            location.release(LocationOwner.PLANNING)
        }
    }

    fun onLocationPermissionChanged() {
        location.refreshPermission()
        val granted = location.hasFinePermission()
        onDiagnosticsEvent?.invoke(
            DiagnosticsLog.Event.Permission(
                when {
                    !granted -> DiagnosticsLog.PermissionSummary.LOCATION_DENIED
                    location.hasBackgroundPermission() -> DiagnosticsLog.PermissionSummary.LOCATION_ALWAYS
                    else -> DiagnosticsLog.PermissionSummary.LOCATION_WHEN_IN_USE
                }
            )
        )
        val wp = waitingPlan
        val ws = waitingSavedRoute
        if (granted && wp != null) {
            if (!rideTabHidden) location.acquire(LocationOwner.PLANNING)
            val sample = location.latestSample.value
            if (sample != null && isUsableForPlanning(sample)) {
                waitingPlan = null
                planTo(wp.destination, wp.stops, wp.savedRouteRef, wp.savedLine, wp.overrideContext, wp.preserveBlockedRoads, wp.inboxItemId)
            } else {
                _ui.value = _ui.value.copy(
                    waitingForLocationPermission = false,
                    routeError = "Waiting for a GPS position to calculate the route."
                )
            }
        } else if (granted && ws != null) {
            if (!rideTabHidden) location.acquire(LocationOwner.PLANNING)
            val sample = location.latestSample.value
            if (sample != null && isUsableForPlanning(sample)) {
                waitingSavedRoute = null
                rideRoute(ws.ref, ws.joinsNearest, ws.overrideContext, ws.preserveBlockedRoads)
            } else {
                _ui.value = _ui.value.copy(
                    waitingForLocationPermission = false,
                    routeError = "Waiting for a GPS position to calculate the route."
                )
            }
        } else if (granted && _ui.value.waitingForLocationPermission) {
            _ui.value = _ui.value.copy(waitingForLocationPermission = false)
        }
        _ui.value.snapshot?.let { snap ->
            _ui.value = _ui.value.copy(health = evaluateHealth(snap, estimating = _ui.value.estimate != null))
        }
    }

    private fun isUsableForPlanning(sample: LocationSample): Boolean =
        sample.horizontalAccuracy.isFinite() &&
            sample.horizontalAccuracy in 0.0..150.0 &&
            kotlin.math.abs(clock.wallNowMs - sample.timestampMs) <= PLANNING_FIX_MAX_AGE_MS

    private fun freshAdmittedFix(): AdmittedFix? =
        (lastAdmittedFix ?: location.latestFix.value)?.takeIf { isUsableForPlanning(it.sample) }

    private fun clearWaitingPlan() {
        waitingPlan = null
        waitingSavedRoute = null
        location.release(LocationOwner.PLANNING)
    }

    private fun handleSample(sample: LocationSample) {
        _ui.value = _ui.value.copy(
            riderSample = sample,
            altitudeMetres = sample.cleanAltitude ?: _ui.value.altitudeMetres
        )
        if (_ui.value.phase == OwnRidePhase.FREE_RIDE) {
            val fr = _ui.value.freeRide
            if (fr != null) {
                freeRideLastSampleMs = clock.wallNowMs
                _ui.value = _ui.value.copy(
                    freeRide = fr.copy(
                        speedMps = sample.cleanSpeed,
                        altitudeMetres = sample.cleanAltitude ?: fr.altitudeMetres,
                        elapsedSeconds = ((clock.wallNowMs - fr.startedAtMs) / 1000.0).coerceAtLeast(0.0),
                        hasGpsFix = true
                    ),
                    speedMps = sample.cleanSpeed
                )
            }
        }
        onRideLocationSample?.invoke(sample)
        val wp = waitingPlan
        if (wp != null && location.hasFinePermission() && isUsableForPlanning(sample)) {
            waitingPlan = null
            planTo(wp.destination, wp.stops, wp.savedRouteRef, wp.savedLine, wp.overrideContext, wp.preserveBlockedRoads, wp.inboxItemId)
        }
        val ws = waitingSavedRoute
        if (ws != null && location.hasFinePermission() && isUsableForPlanning(sample)) {
            waitingSavedRoute = null
            rideRoute(ws.ref, ws.joinsNearest, ws.overrideContext, ws.preserveBlockedRoads)
        }
    }

    override fun start() {
        location.acquire(LocationOwner.NAVIGATION)
        startTicker()
    }

    override fun stop() {
        val currentPhase = _ui.value.phase
        if (currentPhase != OwnRidePhase.IDLE) {
            endRide(userEnded = true, openHistory = false)
        } else {
            cancelPendingRoute()
            retireOperation()
            weatherCoordinator?.end()
            _ui.value = _ui.value.copy(
                isCalculating = false,
                activeContext = null,
                waitingForLocationPermission = false,
                outsideOfflineMap = false,
                isSimulating = false,
                recoveryOffer = recoveryStore.pendingOffer(clock.wallNowMs)
            )
        }
        waitingPlan = null
        waitingSavedRoute = null
        location.release(LocationOwner.RIDE_TAB)
        location.release(LocationOwner.PLANNING)
        location.release(LocationOwner.NAVIGATION)
        location.release(LocationOwner.FREE_RIDE)
        tickerJob?.cancel()
        tickerJob = null
    }

    private fun isRidePhaseActive(): Boolean = _ui.value.phase in setOf(
        OwnRidePhase.NAVIGATING,
        OwnRidePhase.AT_STOP,
        OwnRidePhase.ARRIVED,
        OwnRidePhase.FREE_RIDE
    )

    fun propose(
        coordinate: Coordinate,
        label: String,
        provenance: DestinationProvenance = DestinationProvenance.MANUAL,
        stops: List<RideDestination> = emptyList(),
        inboxItemId: String? = null
    ) {
        if (isRidePhaseActive() || isOtherModeActive()) {
            inboxItemId?.let { incomingInbox?.setStatus(it, IncomingStatus.PENDING) }
            return
        }
        val prevPendingId = _ui.value.pendingDestination?.inboxItemId
        if (prevPendingId != null && prevPendingId != inboxItemId) {
            incomingInbox?.setStatus(prevPendingId, IncomingStatus.PENDING)
        }
        if (previewInboxItem != null && previewInboxItem?.second != inboxItemId) {
            restorePreviewInboxItem()
        }
        cancelPendingRoute()
        clearWaitingPlan()
        retireOperation()
        recoveryStore.clearPendingStart(clock.wallNowMs)
        _ui.value = _ui.value.copy(
            phase = OwnRidePhase.CONFIRMING,
            pendingDestination = PendingDestination(
                coordinate = coordinate,
                label = label.trim(),
                provenance = provenance,
                stops = stops.take(Itinerary.MAX_STOPS),
                inboxItemId = inboxItemId
            ),
            isCalculating = false,
            activeContext = null,
            waitingForLocationPermission = false,
            outsideOfflineMap = false,
            routeError = null,
            isSimulating = false
        )
    }

    fun updatePendingLabel(label: String) {
        val pending = _ui.value.pendingDestination ?: return
        _ui.value = _ui.value.copy(pendingDestination = pending.copy(label = label))
    }

    fun confirmDestination(
        label: String,
        saveAsFavourite: Boolean = false,
        shortcut: com.clusternav.android.ui.ride.ShortcutTarget? = null,
        stops: List<RideDestination> = _ui.value.pendingDestination?.stops.orEmpty(),
        savedPlacesStore: SavedPlacesStore? = null
    ) {
        val pending = _ui.value.pendingDestination ?: return
        val cleanLabel = label.trim().ifBlank { pending.label.ifBlank { "Destination" } }
        if (savedPlacesStore != null) {
            if (saveAsFavourite) {
                savedPlacesStore.addFavourite(cleanLabel, pending.coordinate)
            } else {
                savedPlacesStore.deleteFavouriteAt(pending.coordinate)
            }
            when (shortcut) {
                com.clusternav.android.ui.ride.ShortcutTarget.HOME ->
                    savedPlacesStore.setHome(cleanLabel, pending.coordinate)
                com.clusternav.android.ui.ride.ShortcutTarget.WORK ->
                    savedPlacesStore.setWork(cleanLabel, pending.coordinate)
                null -> Unit
            }
        }
        val dest = RideDestination(
            coordinate = pending.coordinate,
            label = cleanLabel,
            provenance = pending.provenance
        )
        val pendingInboxId = pending.inboxItemId
        _ui.value = _ui.value.copy(pendingDestination = null)
        planTo(dest, stops = stops.take(Itinerary.MAX_STOPS), inboxItemId = pendingInboxId)
    }

    fun cancelDestination() {
        cancelPendingRoute()
        retireOperation()
        clearWaitingPlan()
        weatherCoordinator?.pause()
        _ui.value.pendingDestination?.inboxItemId?.let {
            incomingInbox?.setStatus(it, IncomingStatus.PENDING)
        }
        restorePreviewInboxItem()
        recoveryStore.clearPendingStart(clock.wallNowMs)
        resumingRideId = null
        resumingStartedAtMs = 0L
        previewFollow = null
        previewJoinAlong = 0.0
        previewApproach = null
        savedRouteFollow = null
        lastApproachRerouteAt = null
        _ui.value = _ui.value.copy(
            phase = OwnRidePhase.IDLE,
            pendingDestination = null,
            destination = null,
            stops = emptyList(),
            candidates = emptyList(),
            isCalculating = false,
            activeContext = null,
            waitingForLocationPermission = false,
            outsideOfflineMap = false,
            routeError = null,
            routeApproach = null,
            nearestSkips = null,
            joinsNearest = false,
            activeElevation = null,
            activeWaypoints = emptyList(),
            savedRoutesLeadingToDestination = emptyList(),
            twistySearch = TwistySearchState.IDLE,
            isSimulating = false
        )
    }

    fun clearRouteMessage() {
        _ui.value = _ui.value.copy(routeMessage = null)
    }

    fun importGpxBytes(bytes: ByteArray, fallbackName: String): String {
        val library = routeLibrary ?: run {
            val msg = "Saved routes aren't available."
            _ui.value = _ui.value.copy(routeMessage = msg)
            return msg
        }
        val result = RouteLibrary.read(bytes)
        val msg = result.fold(
            onSuccess = { contents ->
                when (contents) {
                    is RouteLibrary.Contents.Plan -> {
                        val added = ridePlanStore?.addImported(contents.plan)
                        if (added == null) {
                            "You already have ${RidePlanList.MAX_PLANS} ride plans. Delete one first."
                        } else {
                            "Saved $added in your ride plans."
                        }
                    }
                    is RouteLibrary.Contents.Route -> {
                        library.add(contents.file, fallbackName, clock.wallNowMs)
                            ?: "Saved ${contents.file.name ?: fallbackName}. Tap it to see it on the map."
                    }
                }
            },
            onFailure = { err ->
                if (err is com.clusternav.core.routing.GPXFile.Problem) {
                    RouteLibrary.problemMessage(err)
                } else {
                    "That file couldn't be read as GPX."
                }
            }
        )
        _ui.value = _ui.value.copy(routeMessage = msg)
        return msg
    }

    fun setRouteMessage(message: String?) {
        _ui.value = _ui.value.copy(routeMessage = message)
    }

    fun rideRoute(
        ref: SavedRouteRef,
        joinsNearest: Boolean = false,
        overrideContext: RideContext? = null,
        preserveBlockedRoads: Boolean = false,
        simulated: Boolean = settingsStore.settings.value.simulationMode
    ) {
        if (isRidePhaseActive() || isOtherModeActive()) return
        val s = settingsStore.settings.value
        if (simulated) {
            _ui.value = _ui.value.copy(routeMessage = "Turn off Simulation mode to ride a saved route.")
            return
        }
        val library = routeLibrary ?: run {
            _ui.value = _ui.value.copy(routeMessage = "That route couldn't be opened.")
            return
        }
        val follow = library.followed(ref)?.copy(joinsNearest = joinsNearest) ?: run {
            _ui.value = _ui.value.copy(routeMessage = "That route couldn't be opened.")
            return
        }
        val end = follow.line.points.lastOrNull() ?: run {
            _ui.value = _ui.value.copy(routeMessage = "That route couldn't be opened.")
            return
        }
        val displayName = library.name(ref).ifBlank { follow.name }
        val dest = RideDestination(
            coordinate = end,
            label = displayName,
            provenance = DestinationProvenance.SAVED
        )
        val ctx = overrideContext ?: RideContext.of(
            id = RideId(),
            itinerary = Itinerary(final = dest),
            preferences = RoutePreferences(s.avoidTolls, s.avoidHighways, s.routeCurviness, s.prefersPaved),
            savedRoute = ref
        ) ?: return
        cancelPendingRoute()
        clearWaitingPlan()
        retireOperation()
        _ui.value.pendingDestination?.inboxItemId?.let {
            incomingInbox?.setStatus(it, IncomingStatus.PENDING)
        }
        restorePreviewInboxItem()
        if (overrideContext == null) {
            recoveryStore.clearPendingStart(clock.wallNowMs)
        }
        if (!preserveBlockedRoads) blockedRoads.clear()
        val origin = location.latestSample.value?.takeIf(::isUsableForPlanning)?.coordinate
        val side = s.drivingSide.resolved()
        val elev = library.elevation(ref)
        val pins = follow.waypoints

        if (origin == null && (blockedRoads.isNotEmpty() || overrideContext != null)) {
            val hasPermission = location.hasFinePermission()
            waitingSavedRoute = WaitingSavedRoute(ref, joinsNearest, overrideContext, preserveBlockedRoads)
            if (!rideTabHidden) location.acquire(LocationOwner.PLANNING)
            previewFollow = follow
            previewJoinAlong = 0.0
            previewApproach = null
            weatherCoordinator?.pause()
            _ui.value = _ui.value.copy(
                phase = OwnRidePhase.PREVIEW,
                destination = dest,
                stops = emptyList(),
                candidates = emptyList(),
                isCalculating = false,
                waitingForLocationPermission = !hasPermission,
                routeError = if (hasPermission) {
                    "Waiting for a GPS position to calculate the route."
                } else {
                    "Location permission is needed to find a route from here."
                },
                outsideOfflineMap = !packs.hasAnyMap(),
                activeContext = ctx,
                blockedRoadsCount = blockedRoads.size,
                isSimulating = false,
                routeApproach = null,
                nearestSkips = null,
                joinsNearest = joinsNearest,
                activeElevation = elev,
                activeWaypoints = pins,
                savedRoutesLeadingToDestination = emptyList()
            )
            return
        }

        val skips = if (!joinsNearest && origin != null) {
            val baseJoin = follow.line.join(origin, progress = null, resuming = false)
            if (baseJoin is RouteLine.Join.Reach && baseJoin.along == 0.0) {
                val near = follow.line.join(origin, progress = null, resuming = true)
                val along = when (near) {
                    is RouteLine.Join.OnLine -> near.along
                    is RouteLine.Join.Reach -> near.along
                }
                if (along >= 500.0 && follow.line.length - along >= 500.0) along else null
            } else {
                null
            }
        } else {
            null
        }

        val (join, _) = origin?.let {
            joinFollowedLine(follow, it, knownAlong = null, resuming = joinsNearest)
        } ?: (null to false)
        val joinAlong = when (join) {
            is RouteLine.Join.OnLine -> join.along
            is RouteLine.Join.Reach -> join.along
            null -> 0.0
        }
        val reachCoord = (join as? RouteLine.Join.Reach)?.coordinate
        previewFollow = follow
        previewJoinAlong = joinAlong

        fun applyCandidate(leadIn: PlannedCandidate?, approach: RouteApproach?) {
            val planned = follow.line.route(joinAlong, leadIn = leadIn?.route, drivingSide = side)
            val metres = maxOf(follow.line.length - joinAlong, 0.0) + (leadIn?.option?.distanceMetres ?: 0.0)
            val candidate = PlannedCandidate(
                route = planned,
                line = planned.steps.flatMap { it.points }.ifEmpty { follow.line.points },
                option = com.clusternav.core.routing.RouteOption(
                    id = 0,
                    name = follow.name,
                    distanceMetres = metres,
                    expectedSeconds = planned.expectedTravelSeconds,
                    hasTolls = leadIn?.option?.hasTolls ?: false,
                    hasHighways = leadIn?.option?.hasHighways ?: false,
                    twistiness = Twistiness.score(planned),
                    source = leadIn?.option?.source ?: com.clusternav.core.routing.RouteSource.SAVED
                )
            )
            previewApproach = approach
            _ui.value = _ui.value.copy(
                phase = OwnRidePhase.PREVIEW,
                destination = dest,
                stops = emptyList(),
                candidates = listOf(candidate),
                selectedCandidateIndex = 0,
                isCalculating = false,
                routeError = null,
                routeMessage = null,
                outsideOfflineMap = false,
                activeContext = ctx,
                blockedRoadsCount = blockedRoads.size,
                isSimulating = false,
                routeApproach = approach,
                nearestSkips = skips,
                joinsNearest = joinsNearest,
                activeElevation = elev,
                activeWaypoints = pins,
                savedRoutesLeadingToDestination = emptyList()
            )
            refreshWeather()
        }

        if (reachCoord != null && origin != null && router.canRoute(origin, reachCoord)) {
            if (!canDispatchOrQueue(isExplicit = true) { rideRoute(ref, joinsNearest, overrideContext, preserveBlockedRoads) }) {
                if (!routeGatePolicyAllows()) {
                    if (blockedRoads.isNotEmpty()) {
                        weatherCoordinator?.pause()
                        _ui.value = _ui.value.copy(
                            phase = OwnRidePhase.PREVIEW,
                            destination = dest,
                            stops = emptyList(),
                            candidates = emptyList(),
                            isCalculating = false,
                            routeError = RouteRequestFailure.Blocked.userMessage,
                            activeContext = ctx,
                            blockedRoadsCount = blockedRoads.size,
                            isSimulating = false,
                            activeElevation = elev,
                            activeWaypoints = pins
                        )
                    } else {
                        applyCandidate(leadIn = null, approach = RouteApproach.between(origin, reachCoord))
                    }
                }
                return
            }
            val auth = routeGate.authorize(destinationCount = 1)
            val ticket = (auth as? RouteAuthorization.Authorized)?.ticket
            if (ticket != null) {
                val opId = UUID.randomUUID()
                val op = ActiveRouteOperation(opId, ticket, dest, ctx, null, null, isPreview = true)
                activeOperation = op
                _ui.value = _ui.value.copy(
                    phase = OwnRidePhase.PREVIEW,
                    destination = dest,
                    stops = emptyList(),
                    candidates = emptyList(),
                    isCalculating = true,
                    routeError = null,
                    routeMessage = null,
                    activeContext = ctx,
                    blockedRoadsCount = blockedRoads.size,
                    isSimulating = false,
                    routeApproach = null,
                    nearestSkips = skips,
                    joinsNearest = joinsNearest,
                    activeElevation = elev,
                    activeWaypoints = pins,
                    savedRoutesLeadingToDestination = emptyList()
                )
                router.route(
                    DirectionsQuery(
                        origin = origin,
                        destination = reachCoord,
                        avoidTolls = s.avoidTolls,
                        avoidHighways = s.avoidHighways,
                        alternatives = blockedRoads.isNotEmpty(),
                        avoiding = blockedRoads.toList(),
                        curviness = s.routeCurviness,
                        prefersPaved = s.prefersPaved
                    )
                ) { result ->
                    val currentOp = activeOperation
                    if (currentOp == null || currentOp.id != opId) return@route
                    activeOperation = null
                    routeGate.finish(ticket)
                    if (result is RouteResult.Success && result.value.isNotEmpty()) {
                        val allowed = if (blockedRoads.isNotEmpty()) {
                            result.value.filter { cand -> blockedRoads.none { it.isUsedBy(cand.line) } }
                        } else {
                            result.value
                        }
                        if (allowed.isNotEmpty()) {
                            applyCandidate(allowed.first(), approach = null)
                        } else {
                            _ui.value = _ui.value.copy(
                                isCalculating = false,
                                candidates = emptyList(),
                                routeError = RouteRequestFailure.Blocked.userMessage
                            )
                        }
                    } else if (blockedRoads.isNotEmpty()) {
                        val err = (result as? RouteResult.Failure)?.error ?: RouteRequestFailure.Blocked
                        _ui.value = _ui.value.copy(
                            isCalculating = false,
                            candidates = emptyList(),
                            routeError = err.userMessage
                        )
                    } else {
                        applyCandidate(leadIn = null, approach = RouteApproach.between(origin, reachCoord))
                    }
                }
                return
            }
        }

        if (reachCoord != null && blockedRoads.isNotEmpty()) {
            weatherCoordinator?.pause()
            _ui.value = _ui.value.copy(
                phase = OwnRidePhase.PREVIEW,
                destination = dest,
                stops = emptyList(),
                candidates = emptyList(),
                isCalculating = false,
                routeError = RouteRequestFailure.Blocked.userMessage,
                activeContext = ctx,
                blockedRoadsCount = blockedRoads.size,
                isSimulating = false,
                nearestSkips = skips,
                joinsNearest = joinsNearest,
                activeElevation = elev,
                activeWaypoints = pins,
                savedRoutesLeadingToDestination = emptyList()
            )
            return
        }
        val approach = if (reachCoord != null && origin != null) RouteApproach.between(origin, reachCoord) else null
        applyCandidate(leadIn = null, approach = approach)
    }

    fun joinRouteAtNearest(nearest: Boolean) {
        val current = _ui.value
        val ref = current.activeContext?.savedRoute ?: return
        if (current.phase != OwnRidePhase.PREVIEW || nearest == current.joinsNearest) return
        rideRoute(ref, joinsNearest = nearest, simulated = current.isSimulating)
    }

    fun rideBack() {
        val back = _ui.value.routeBack ?: return
        endRide(userEnded = true, keepingGroup = true)
        rideRoute(back, joinsNearest = false)
    }

    fun savePlan(name: String): String? {
        val current = _ui.value
        val ctx = current.activeContext ?: return "Open a route preview first."
        if (current.phase != OwnRidePhase.PREVIEW) return "Open a route preview first."
        if (ctx.savedRoute != null) return "This route is already saved."
        val store = ridePlanStore ?: return "Ride plans aren't available."
        fun toFav(d: RideDestination) = Favourite(
            label = FavouritesList.normalised(d.label, d.coordinate),
            coordinate = d.coordinate
        )
        val plan = RidePlan(
            name = name,
            destination = toFav(ctx.itinerary.final),
            stops = ctx.itinerary.stops.map(::toFav),
            preferences = ctx.preferences
        )
        return if (store.save(plan)) null else "You already have ${RidePlanList.MAX_PLANS} ride plans. Delete one first."
    }

    fun deletePlan(id: String) {
        ridePlanStore?.remove(id)
    }

    fun usePlan(plan: RidePlan) {
        settingsStore.update {
            it.copy(
                avoidTolls = plan.preferences.avoidTolls,
                avoidHighways = plan.preferences.avoidHighways,
                routeCurviness = plan.preferences.curviness,
                prefersPaved = plan.preferences.prefersPaved
            )
        }
        val finalDest = RideDestination(
            coordinate = plan.destination.coordinate,
            label = plan.destination.label,
            provenance = DestinationProvenance.SAVED
        )
        val planStops = plan.stops.map {
            RideDestination(coordinate = it.coordinate, label = it.label, provenance = DestinationProvenance.SAVED)
        }
        planTo(finalDest, stops = planStops)
    }

    fun canOfferRoundTrip(): Boolean =
        _ui.value.phase == OwnRidePhase.IDLE &&
            !_ui.value.isSimulating &&
            !settingsStore.settings.value.simulationMode &&
            !isOtherModeActive() &&
            packs.routingTiles != null &&
            routeGatePolicyAllows()

    fun findRoundTrips(kilometres: Int, direction: com.clusternav.core.routing.LoopDirection) {
        if (!canOfferRoundTrip()) {
            loopCoordinator.unavailable("Round trips are not available right now.")
            return
        }
        if (!location.hasFinePermission()) {
            loopCoordinator.unavailable("Location access is off. Allow location access, then try again.")
            return
        }
        val fix = location.latestFix.value
        val sample = fix?.sample?.takeIf {
            clock.now < fix.expiresAt && it.horizontalAccuracy.isFinite() && it.horizontalAccuracy <= 50.0
        }
        if (sample == null) {
            loopCoordinator.unavailable("No current GPS fix. Move to open sky and try again.")
            return
        }
        val here = sample.coordinate
        if (!router.canRoute(here, here)) {
            loopCoordinator.unavailable(
                "Round trips are worked out on the phone and need the offline map of this area. Get it in Ride settings, Offline maps."
            )
            return
        }
        val s = settingsStore.settings.value
        val prefs = RoutePreferences(s.avoidTolls, s.avoidHighways, s.routeCurviness, s.prefersPaved)
        loopCoordinator.start(
            from = here,
            distanceMetres = kilometres.coerceIn(10, 300) * 1_000.0,
            direction = direction,
            preferences = prefs,
            routeLeg = { query, cb -> router.route(query, cb) },
            eligible = { canOfferRoundTrip() }
        )
    }

    fun rideRoundTrip(id: Int, keep: Boolean): Boolean {
        if (!canOfferRoundTrip() || loopCoordinator.ui.value.isSearching) return false
        val cand = loopCoordinator.ui.value.candidates.firstOrNull { it.id == id } ?: return false
        val library = routeLibrary ?: run {
            loopCoordinator.unavailable("That round trip could not be saved.")
            return false
        }
        val file = try {
            com.clusternav.core.routing.GPXFile.generated(
                points = cand.points,
                name = "Round trip",
                seconds = cand.route.expectedTravelSeconds
            )
        } catch (_: Exception) {
            loopCoordinator.unavailable("That round trip could not be saved.")
            return false
        }
        val (savedId, err) = library.addGenerated(file, keep = keep, nowMs = clock.wallNowMs)
        if (savedId == null) {
            loopCoordinator.unavailable(err ?: "That round trip could not be saved.")
            return false
        }
        rideRoute(SavedRouteRef(id = savedId))
        return true
    }

    fun savedRoutesLeadingTo(coordinate: Coordinate): List<SavedRouteRef> =
        routeLibrary?.leading(coordinate).orEmpty()

    fun freeRideBlocker(): String? {
        if (isRidePhaseActive()) return "End your current ride first."
        if (isOtherModeActive()) return "Stop Google Maps mode first."
        if (settingsStore.settings.value.simulationMode) return "Turn off Simulation mode first."
        if (_ui.value.recoveryOffer != null) return "Resume or discard your unfinished ride first."
        if (!location.hasFinePermission()) return "Location access is off. Allow location access, then try again."
        return null
    }

    fun askAboutFreeRide() {
        val blocker = freeRideBlocker()
        _ui.value = _ui.value.copy(
            freeRideMessage = blocker,
            asksAboutFreeRide = blocker == null
        )
    }

    fun dismissFreeRideQuestion() {
        _ui.value = _ui.value.copy(asksAboutFreeRide = false)
    }

    fun startFreeRide(recording: Boolean = false) {
        val blocker = freeRideBlocker()
        if (blocker != null) {
            _ui.value = _ui.value.copy(freeRideMessage = blocker, asksAboutFreeRide = false)
            return
        }
        coordinator.phoneStatus = coordinator.phoneStatus.copy(rawOverrides = emptyMap())
        if (recording) {
            settingsStore.update { it.copy(recordGpsTracks = true) }
        }
        val s = settingsStore.settings.value
        val activeRecording = recording || s.recordRideHistory || s.recordGpsTracks
        cancelPendingRoute()
        retireOperation()
        clearWaitingPlan()
        weatherCoordinator?.end()
        _ui.value.pendingDestination?.inboxItemId?.let {
            incomingInbox?.setStatus(it, IncomingStatus.PENDING)
        }
        restorePreviewInboxItem()
        recoveryStore.clearPendingStart(clock.wallNowMs)
        val rideId = RideId()
        val nowMs = clock.wallNowMs
        freeRideAccumulator = com.clusternav.core.history.RideAccumulator()
        freeRideLastSampleMs = 0L
        location.resetAdmission()
        location.acquire(LocationOwner.FREE_RIDE)
        _ui.value = _ui.value.copy(
            phase = OwnRidePhase.FREE_RIDE,
            asksAboutFreeRide = false,
            freeRideMessage = null,
            isCalculating = false,
            activeContext = null,
            waitingForLocationPermission = false,
            outsideOfflineMap = false,
            isSimulating = false,
            freeRide = FreeRideState(
                rideId = rideId,
                startedAtMs = nowMs,
                elapsedSeconds = 0.0,
                distanceMetres = 0.0,
                speedMps = null,
                altitudeMetres = null,
                recording = activeRecording,
                hasGpsFix = location.latestFix.value != null
            )
        )
        onFreeRideStarted?.invoke(rideId, nowMs, activeRecording)
        try {
            if (!com.clusternav.android.service.RideForegroundService.startFreeRide(context, nowMs, activeRecording)) {
                _ui.value = _ui.value.copy(
                    freeRideMessage = com.clusternav.android.service.RideForegroundService.refusalReason.value
                )
            }
        } catch (_: Exception) {
        }
        refreshWeather()
        startTicker()
    }

    fun endFreeRide() = endRide(userEnded = true)

    fun ensureForegroundServiceIfNeeded() {
        if (com.clusternav.android.service.RideForegroundService.isRunning) return
        val current = _ui.value
        if (current.isSimulating) return
        when (current.phase) {
            OwnRidePhase.FREE_RIDE -> {
                val fr = current.freeRide ?: return
                val started = com.clusternav.android.service.RideForegroundService.startFreeRide(
                    context,
                    fr.startedAtMs,
                    fr.recording
                )
                val refusal = com.clusternav.android.service.RideForegroundService.refusalReason.value
                if (started) {
                    if (current.freeRideMessage != null && current.freeRideMessage.contains("background ride service")) {
                        _ui.value = current.copy(freeRideMessage = null)
                    }
                } else if (refusal != null) {
                    _ui.value = current.copy(freeRideMessage = refusal)
                }
            }
            OwnRidePhase.NAVIGATING, OwnRidePhase.AT_STOP -> {
                val title = current.destination?.label?.ifBlank { "ClusterNav ride" } ?: "ClusterNav ride"
                val detail = if (current.phase == OwnRidePhase.AT_STOP) "Paused at stop" else "Turn-by-turn navigation active"
                val started = com.clusternav.android.service.RideForegroundService.start(context, title, detail)
                val refusal = com.clusternav.android.service.RideForegroundService.refusalReason.value
                if (started) {
                    if (current.routeMessage != null && current.routeMessage.contains("background ride service")) {
                        _ui.value = current.copy(routeMessage = null)
                    }
                } else if (refusal != null) {
                    _ui.value = current.copy(routeMessage = refusal)
                }
            }
            else -> Unit
        }
    }

    fun changeStops(stops: List<RideDestination>) {
        val current = _ui.value
        val dest = current.destination ?: return
        val saved = current.activeContext?.savedRoute
        val cleanStops = stops.take(Itinerary.MAX_STOPS)
        if (cleanStops.isEmpty() && saved != null) {
            rideRoute(saved, joinsNearest = current.joinsNearest, simulated = current.isSimulating)
            return
        }
        val keptContext = current.activeContext?.let { ctx ->
            RideContext.of(
                id = ctx.id,
                itinerary = Itinerary(final = dest, stops = cleanStops),
                preferences = ctx.preferences,
                savedRoute = saved
            )
        }
        previewApproach = null
        previewJoinAlong = 0.0
        planTo(
            dest,
            stops = cleanStops,
            savedRouteRef = saved,
            overrideContext = keptContext,
            inboxItemId = currentPreviewInboxItemId(),
            simulated = current.isSimulating
        )
    }

    fun updateRoutePreferences(avoidTolls: Boolean, avoidHighways: Boolean) {
        val prev = settingsStore.settings.value
        if (prev.avoidTolls == avoidTolls && prev.avoidHighways == avoidHighways) return
        routeStyle.cancel()
        settingsStore.update { it.copy(avoidTolls = avoidTolls, avoidHighways = avoidHighways) }
        _ui.value = _ui.value.copy(twistySearch = TwistySearchState.IDLE)
        val current = _ui.value
        val dest = current.destination
        if (current.phase == OwnRidePhase.PREVIEW &&
            dest != null &&
            current.activeContext?.savedRoute == null &&
            !current.isSimulating
        ) {
            val s = settingsStore.settings.value
            val keptContext = current.activeContext?.let { ctx ->
                RideContext.of(
                    id = ctx.id,
                    itinerary = Itinerary(final = dest, stops = current.stops),
                    preferences = RoutePreferences(avoidTolls, avoidHighways, s.routeCurviness, s.prefersPaved),
                    savedRoute = null
                )
            }
            planTo(
                dest,
                stops = current.stops,
                overrideContext = keptContext,
                inboxItemId = currentPreviewInboxItemId(),
                simulated = current.isSimulating
            )
        }
    }

    fun updateRouteStyle(
        curviness: com.clusternav.core.routing.RouteCurviness,
        prefersPaved: Boolean
    ) {
        val prev = settingsStore.settings.value
        if (prev.routeCurviness == curviness && prev.prefersPaved == prefersPaved) return
        routeStyle.cancel()
        settingsStore.update { it.copy(routeCurviness = curviness, prefersPaved = prefersPaved) }
        _ui.value = _ui.value.copy(twistySearch = TwistySearchState.IDLE)
        val current = _ui.value
        val dest = current.destination
        if (current.phase == OwnRidePhase.PREVIEW &&
            dest != null &&
            current.activeContext?.savedRoute == null &&
            !current.isSimulating
        ) {
            val s = settingsStore.settings.value
            val keptContext = current.activeContext?.let { ctx ->
                RideContext.of(
                    id = ctx.id,
                    itinerary = Itinerary(final = dest, stops = current.stops),
                    preferences = RoutePreferences(s.avoidTolls, s.avoidHighways, curviness, prefersPaved),
                    savedRoute = null
                )
            }
            planTo(
                dest,
                stops = current.stops,
                overrideContext = keptContext,
                inboxItemId = currentPreviewInboxItemId(),
                simulated = current.isSimulating
            )
        }
    }

    fun lookForTwistierRoute() {
        val current = _ui.value
        if (current.phase != OwnRidePhase.PREVIEW ||
            current.activeContext?.savedRoute != null ||
            current.twistiestIndex != null ||
            settingsStore.settings.value.avoidHighways ||
            current.twistySearch == TwistySearchState.SEARCHING
        ) {
            return
        }
        searchTwistierRoute(automatically = false)
    }

    private fun searchTwistierRoute(automatically: Boolean) {
        val current = _ui.value
        val ctx = current.activeContext ?: return
        if (current.phase != OwnRidePhase.PREVIEW ||
            ctx.savedRoute != null ||
            current.isSimulating ||
            ctx.preferences.avoidHighways ||
            !routeGatePolicyAllows()
        ) {
            return
        }
        if (!automatically && current.twistiestIndex != null) return
        val origin = current.riderSample?.takeIf(::isUsableForPlanning)?.coordinate ?: return
        val target = ctx.activeTarget
        val selectedAtStart = current.selectedCandidateIndex
        val s = settingsStore.settings.value
        val query = DirectionsQuery(
            origin = origin,
            destination = target.coordinate,
            avoidTolls = s.avoidTolls,
            avoidHighways = true,
            alternatives = true,
            avoiding = blockedRoads.toList(),
            curviness = com.clusternav.core.routing.RouteCurviness.TWISTY,
            prefersPaved = s.prefersPaved
        )
        _ui.value = _ui.value.copy(twistySearch = TwistySearchState.SEARCHING)
        routeStyle.search(
            known = current.candidates,
            runQuery = { onDone ->
                router.route(query) { res ->
                    onDone((res as? RouteResult.Success)?.value)
                }
            },
            onComplete = { found ->
                val stateNow = _ui.value
                if (stateNow.phase != OwnRidePhase.PREVIEW ||
                    stateNow.activeContext?.id != ctx.id ||
                    stateNow.activeContext?.preferences != ctx.preferences
                ) {
                    _ui.value = stateNow.copy(twistySearch = TwistySearchState.IDLE)
                    return@search
                }
                if (found == null) {
                    _ui.value = stateNow.copy(twistySearch = TwistySearchState.NOTHING)
                    return@search
                }
                val exists = stateNow.candidates.any { it.line == found.line }
                val updated = if (exists) stateNow.candidates else stateNow.candidates + found
                val nextSelected = if (!exists && stateNow.selectedCandidateIndex == selectedAtStart) {
                    updated.lastIndex
                } else {
                    stateNow.selectedCandidateIndex
                }
                _ui.value = stateNow.copy(
                    candidates = updated,
                    selectedCandidateIndex = nextSelected,
                    twistySearch = TwistySearchState.IDLE
                )
                refreshWeather()
            }
        )
    }

    fun shorterOrder(
        stops: List<RideDestination>,
        destination: Coordinate,
        start: Coordinate? = location.latestSample.value?.takeIf(::isUsableForPlanning)?.coordinate
    ): List<RideDestination>? {
        val origin = start ?: return null
        if (stops.size <= 1) return null
        val order = com.clusternav.core.routing.StopPlanner.bestOrder(
            stops.map { it.coordinate },
            origin,
            destination
        )
        val reordered = order.map { stops[it] }
        if (reordered.map { it.id } == stops.map { it.id }) return null
        return reordered
    }

    fun planTo(
        destination: RideDestination,
        stops: List<RideDestination> = emptyList(),
        savedRouteRef: SavedRouteRef? = null,
        savedLine: RouteLine? = null,
        overrideContext: RideContext? = null,
        preserveBlockedRoads: Boolean = false,
        inboxItemId: String? = null,
        simulated: Boolean = settingsStore.settings.value.simulationMode
    ) {
        if (isRidePhaseActive() || isOtherModeActive()) {
            inboxItemId?.let { incomingInbox?.setStatus(it, IncomingStatus.PENDING) }
            return
        }
        val s = settingsStore.settings.value
        val ctx = overrideContext ?: RideContext.of(
            id = RideId(),
            itinerary = Itinerary(final = destination, stops = stops),
            preferences = RoutePreferences(s.avoidTolls, s.avoidHighways, s.routeCurviness, s.prefersPaved),
            savedRoute = savedRouteRef
        ) ?: run {
            inboxItemId?.let { incomingInbox?.setStatus(it, IncomingStatus.PENDING) }
            return
        }

        val prevPendingId = _ui.value.pendingDestination?.inboxItemId
        if (prevPendingId != null && prevPendingId != inboxItemId) {
            incomingInbox?.setStatus(prevPendingId, IncomingStatus.PENDING)
        }
        if (previewInboxItem != null && (previewInboxItem?.first != ctx.id || previewInboxItem?.second != inboxItemId)) {
            restorePreviewInboxItem()
        }
        if (inboxItemId != null) {
            previewInboxItem = ctx.id to inboxItemId
        }

        if (!preserveBlockedRoads) blockedRoads.clear()
        previewApproach = null
        previewJoinAlong = 0.0
        if (savedRouteRef == null) {
            previewFollow = null
        } else if (previewFollow == null) {
            val recoveredFollow = routeLibrary?.followed(savedRouteRef)
            if (recoveredFollow != null) {
                previewFollow = recoveredFollow
                val recoveredElev = routeLibrary?.elevation(savedRouteRef)
                val recoveredPins = recoveredFollow.waypoints
                _ui.value = _ui.value.copy(
                    activeElevation = _ui.value.activeElevation ?: recoveredElev,
                    activeWaypoints = _ui.value.activeWaypoints.ifEmpty { recoveredPins }
                )
            }
        }
        if (simulated && savedLine == null) {
            clearWaitingPlan()
            startSimulationPreview(ctx)
            return
        }
        recoveryStore.recordPendingStart(ctx, reason = "initial", nowMs = clock.wallNowMs)

        if (savedLine != null && stops.isEmpty()) {
            cancelPendingRoute()
            retireOperation()
            clearWaitingPlan()
            val side = s.drivingSide.resolved()
            val planned = savedLine.route(0.0, drivingSide = side)
            val candidate = PlannedCandidate(
                route = planned,
                line = savedLine.points,
                option = com.clusternav.core.routing.RouteOption(
                    id = 0,
                    name = destination.label,
                    distanceMetres = savedLine.length,
                    expectedSeconds = savedLine.seconds,
                    hasTolls = false,
                    hasHighways = false,
                    twistiness = Twistiness.score(planned),
                    source = com.clusternav.core.routing.RouteSource.SAVED
                )
            )
            _ui.value = _ui.value.copy(
                phase = OwnRidePhase.PREVIEW,
                destination = destination,
                stops = stops,
                candidates = listOf(candidate),
                selectedCandidateIndex = 0,
                isCalculating = false,
                routeError = null,
                outsideOfflineMap = false,
                activeContext = ctx,
                blockedRoadsCount = blockedRoads.size,
                isSimulating = false,
                routeApproach = null,
                joinsNearest = false,
                nearestSkips = null,
                activeElevation = if (savedRouteRef == null) null else _ui.value.activeElevation,
                activeWaypoints = if (savedRouteRef == null) emptyList() else _ui.value.activeWaypoints
            )
            refreshWeather()
            return
        }

        if (!location.hasFinePermission()) {
            cancelPendingRoute()
            retireOperation()
            waitingPlan = WaitingPlan(destination, stops, savedRouteRef, savedLine, overrideContext, preserveBlockedRoads, inboxItemId)
            if (!rideTabHidden) location.acquire(LocationOwner.PLANNING)
            _ui.value = _ui.value.copy(
                phase = OwnRidePhase.PREVIEW,
                destination = destination,
                stops = stops,
                candidates = emptyList(),
                isCalculating = false,
                waitingForLocationPermission = true,
                routeError = "Location permission is needed to find a route from here.",
                outsideOfflineMap = !packs.hasAnyMap(),
                activeContext = ctx,
                isSimulating = false,
                routeApproach = null,
                joinsNearest = false,
                nearestSkips = null,
                activeElevation = if (savedRouteRef == null) null else _ui.value.activeElevation,
                activeWaypoints = if (savedRouteRef == null) emptyList() else _ui.value.activeWaypoints
            )
            return
        }

        val origin = location.latestSample.value?.takeIf(::isUsableForPlanning)?.coordinate
        if (origin == null) {
            cancelPendingRoute()
            retireOperation()
            waitingPlan = WaitingPlan(destination, stops, savedRouteRef, savedLine, overrideContext, preserveBlockedRoads, inboxItemId)
            if (!rideTabHidden) location.acquire(LocationOwner.PLANNING)
            _ui.value = _ui.value.copy(
                phase = OwnRidePhase.PREVIEW,
                destination = destination,
                stops = stops,
                candidates = emptyList(),
                isCalculating = false,
                waitingForLocationPermission = false,
                routeError = "Waiting for a GPS position to calculate the route.",
                outsideOfflineMap = !packs.hasAnyMap(),
                activeContext = ctx,
                isSimulating = false,
                routeApproach = null,
                joinsNearest = false,
                nearestSkips = null,
                activeElevation = if (savedRouteRef == null) null else _ui.value.activeElevation,
                activeWaypoints = if (savedRouteRef == null) emptyList() else _ui.value.activeWaypoints
            )
            return
        }
        clearWaitingPlan()
        val target = ctx.activeTarget

        if (!router.canRoute(origin, target.coordinate)) {
            cancelPendingRoute()
            retireOperation()
            restorePreviewInboxItem()
            _ui.value = _ui.value.copy(
                phase = OwnRidePhase.PREVIEW,
                destination = destination,
                stops = stops,
                candidates = emptyList(),
                isCalculating = false,
                routeError = RouteRequestFailure.NoOfflineMap.userMessage,
                outsideOfflineMap = true,
                activeContext = ctx,
                isSimulating = false,
                routeApproach = null,
                joinsNearest = false,
                nearestSkips = null,
                activeElevation = if (savedRouteRef == null) null else _ui.value.activeElevation,
                activeWaypoints = if (savedRouteRef == null) emptyList() else _ui.value.activeWaypoints,
                savedRoutesLeadingToDestination = if (savedRouteRef == null) savedRoutesLeadingTo(target.coordinate) else emptyList()
            )
            return
        }

        if (!canDispatchOrQueue(
                isExplicit = true,
                onCancel = {
                    recoveryStore.clearPendingStart(clock.wallNowMs, rideId = ctx.id)
                    if (inboxItemId != null && _ui.value.activeContext?.id != ctx.id) {
                        restorePreviewInboxItem(ctx.id, inboxItemId)
                    }
                }
            ) {
                planTo(destination, stops, savedRouteRef, savedLine, ctx, preserveBlockedRoads, inboxItemId, simulated)
            }
        ) {
            if (!routeGatePolicyAllows()) {
                recoveryStore.clearPendingStart(clock.wallNowMs, rideId = ctx.id)
            }
            return
        }
        retireOperation()
        val auth = routeGate.authorize(destinationCount = 1)
        val ticket = when (auth) {
            is RouteAuthorization.Authorized -> {
                onDiagnosticsEvent?.invoke(DiagnosticsLog.Event.RouteRequest(DiagnosticsLog.RouteRequestSummary.AUTHORIZED))
                auth.ticket
            }
            is RouteAuthorization.Denied -> {
                val denial = when (auth.reason) {
                    is com.clusternav.core.routing.RouteRequestDenial.ProviderDisabled -> DiagnosticsLog.RouteRequestSummary.DENIED_DISABLED
                    com.clusternav.core.routing.RouteRequestDenial.RequestInFlight -> DiagnosticsLog.RouteRequestSummary.DENIED_IN_FLIGHT
                    com.clusternav.core.routing.RouteRequestDenial.TooSoon -> DiagnosticsLog.RouteRequestSummary.DENIED_TOO_SOON
                    is com.clusternav.core.routing.RouteRequestDenial.DailyLimitReached,
                    is com.clusternav.core.routing.RouteRequestDenial.MonthlyLimitReached -> DiagnosticsLog.RouteRequestSummary.DENIED_LIMIT
                    com.clusternav.core.routing.RouteRequestDenial.InvalidDestinationCount -> DiagnosticsLog.RouteRequestSummary.DENIED_INVALID
                }
                onDiagnosticsEvent?.invoke(DiagnosticsLog.Event.RouteRequest(denial))
                recoveryStore.clearPendingStart(clock.wallNowMs, rideId = ctx.id)
                restorePreviewInboxItem()
                _ui.value = _ui.value.copy(isCalculating = false, isSimulating = false)
                return
            }
        }
        val opId = UUID.randomUUID()
        val op = ActiveRouteOperation(
            id = opId,
            ticket = ticket,
            target = target,
            context = ctx,
            session = null,
            sourceGeneration = null,
            isPreview = true
        )
        activeOperation = op
        _ui.value = _ui.value.copy(
            phase = OwnRidePhase.PREVIEW,
            destination = destination,
            stops = stops,
            candidates = emptyList(),
            isCalculating = true,
            routeError = null,
            outsideOfflineMap = false,
            activeContext = ctx,
            blockedRoadsCount = blockedRoads.size,
            isSimulating = false,
            routeApproach = null,
            joinsNearest = false,
            nearestSkips = null,
            activeElevation = if (savedRouteRef == null) null else _ui.value.activeElevation,
            activeWaypoints = if (savedRouteRef == null) emptyList() else _ui.value.activeWaypoints
        )
        val query = DirectionsQuery(
            origin = origin,
            destination = target.coordinate,
            avoidTolls = s.avoidTolls,
            avoidHighways = s.avoidHighways,
            alternatives = true,
            avoiding = blockedRoads.toList(),
            curviness = s.routeCurviness,
            prefersPaved = s.prefersPaved
        )
        routeStyle.cancel()
        router.route(query) { result ->
            val currentOp = activeOperation
            if (currentOp == null || currentOp.id != opId) return@route
            activeOperation = null
            routeGate.finish(ticket)
            val stateNow = _ui.value
            if (stateNow.phase != OwnRidePhase.PREVIEW ||
                stateNow.activeContext?.id != op.context.id ||
                stateNow.destination != op.context.itinerary.final
            ) {
                return@route
            }
            when (result) {
                is RouteResult.Success -> {
                    onDiagnosticsEvent?.invoke(DiagnosticsLog.Event.RouteRequest(DiagnosticsLog.RouteRequestSummary.SUCCEEDED))
                    val style = op.context.preferences.curviness
                    val initialSelected = if (style != com.clusternav.core.routing.RouteCurviness.FAST && op.context.savedRoute == null) {
                        Twistiness.flowing(result.value.map { it.option.twistiness to it.option.expectedSeconds }) ?: 0
                    } else {
                        0
                    }
                    _ui.value = _ui.value.copy(
                        isCalculating = false,
                        candidates = result.value,
                        selectedCandidateIndex = initialSelected,
                        routeError = null,
                        outsideOfflineMap = false,
                        twistySearch = TwistySearchState.IDLE
                    )
                    if (style == com.clusternav.core.routing.RouteCurviness.TWISTY && !op.context.preferences.avoidHighways) {
                        searchTwistierRoute(automatically = true)
                    }
                    refreshWeather()
                }
                is RouteResult.Failure -> {
                    onDiagnosticsEvent?.invoke(DiagnosticsLog.Event.RouteRequest(routeFailureSummary(result.error)))
                    restorePreviewInboxItem()
                    _ui.value = _ui.value.copy(
                        isCalculating = false,
                        candidates = emptyList(),
                        routeError = result.error.userMessage,
                        outsideOfflineMap = result.error is RouteRequestFailure.NoOfflineMap,
                        savedRoutesLeadingToDestination = if (op.context.savedRoute == null) {
                            savedRoutesLeadingTo(op.target.coordinate)
                        } else {
                            emptyList()
                        }
                    )
                }
            }
        }
    }

    fun selectCandidate(index: Int) {
        if (index in _ui.value.candidates.indices) {
            _ui.value = _ui.value.copy(selectedCandidateIndex = index)
            refreshWeather()
        }
    }

    fun startSelectedRoute() {
        if (isOtherModeActive()) return
        val current = _ui.value
        val ctx = current.activeContext ?: return
        coordinator.phoneStatus = coordinator.phoneStatus.copy(rawOverrides = emptyMap())
        if (current.isSimulating) {
            beginSimulationNavigation(ctx)
            return
        }
        val candidate = current.selectedCandidate ?: return
        val follow = if (ctx.savedRoute != null) previewFollow else null
        val legFollow = follow?.takeIf { ctx.isFinalLeg }
        val joinAlong = if (legFollow != null) previewJoinAlong else 0.0
        val approach = if (legFollow != null) previewApproach else null
        beginNavigationWithRoute(ctx, candidate.route, isNewRide = true, follow = follow, joinAlong = joinAlong, approach = approach)
    }

    fun startSimulationRide() {
        if (isOtherModeActive()) return
        coordinator.phoneStatus = coordinator.phoneStatus.copy(rawOverrides = emptyMap())
        if (_ui.value.phase != OwnRidePhase.IDLE) {
            endRide(userEnded = true, openHistory = false)
        }
        val dest = RideDestination(
            coordinate = Coordinate.of(28.6139, 77.2090)!!,
            label = "Demo destination",
            provenance = DestinationProvenance.MANUAL
        )
        val ctx = RideContext.of(itinerary = Itinerary(final = dest)) ?: return
        startSimulationPreview(ctx)
        beginSimulationNavigation(ctx)
    }

    private fun startSimulationPreview(ctx: RideContext) {
        cancelPendingRoute()
        retireOperation()
        fixture?.stop()
        fixture = null
        clearWaitingPlan()
        _ui.value.pendingDestination?.inboxItemId?.let {
            incomingInbox?.setStatus(it, IncomingStatus.PENDING)
        }
        restorePreviewInboxItem()
        recoveryStore.clearPendingStart(clock.wallNowMs)
        previewApproach = null
        previewJoinAlong = 0.0
        previewFollow = null
        _ui.value = _ui.value.copy(
            phase = OwnRidePhase.PREVIEW,
            destination = ctx.itinerary.final,
            stops = ctx.itinerary.stops,
            candidates = emptyList(),
            isCalculating = false,
            routeError = null,
            outsideOfflineMap = false,
            activeContext = ctx,
            isSimulating = true,
            routeApproach = null,
            joinsNearest = false,
            nearestSkips = null,
            activeElevation = null,
            activeWaypoints = emptyList()
        )
    }

    private fun beginSimulationNavigation(ctx: RideContext) {
        cancelPendingRoute()
        retireOperation()
        fixture?.stop()
        fixture = null
        clearWaitingPlan()
        val sid = SessionId()
        sessionId = sid
        generation = RouteGeneration(0)
        rideStartedAtMs = clock.wallNowMs
        val demo = FixtureRoute.demo(settingsStore.settings.value.drivingSide.resolved())
        val source = FixtureNavigationSource(demo, clock)
        source.onSnapshot = { snap -> handleSnapshot(snap, estimate = null, bend = null) }
        fixture = source
        engine = null
        routeLine = null
        coordinator.beginSession(sid)
        source.preview(sid, generation)
        source.start()
        val simLine = listOfNotNull(
            Coordinate.of(28.6315, 77.2167),
            Coordinate.of(28.6330, 77.2195),
            Coordinate.of(28.6305, 77.2225),
            Coordinate.of(28.6265, 77.2205),
            Coordinate.of(28.6230, 77.2180),
            Coordinate.of(28.6185, 77.2140),
            Coordinate.of(28.6139, 77.2090)
        )
        _ui.value = _ui.value.copy(
            phase = OwnRidePhase.NAVIGATING,
            activeContext = ctx,
            candidates = emptyList(),
            activeRouteLine = simLine,
            snapshot = null,
            estimate = null,
            sharpBend = null,
            followRider = true,
            isSimulating = true
        )
        startTicker()
    }

    private fun beginNavigationWithRoute(
        ctx: RideContext,
        route: PlannedRoute,
        isNewRide: Boolean,
        follow: FollowedRoute? = activeFollow,
        joinAlong: Double = activeJoinAlong,
        approach: RouteApproach? = null,
        takeOverFrom: Pair<GuidanceEngine, Coordinate>? = null,
        newSession: Boolean = isNewRide,
        ensureForegroundService: Boolean = isNewRide
    ) {
        cancelPendingRoute()
        retireOperation()
        val side = settingsStore.settings.value.drivingSide.resolved()
        val needsNewSession = isNewRide || newSession || sessionId == null || coordinator.session != sessionId
        val sid = if (needsNewSession) SessionId() else sessionId!!
        val gen = if (needsNewSession) RouteGeneration(0) else coordinator.replaceRoute()
        sessionId = sid
        generation = gen
        fixture?.stop()
        fixture = null
        val createdEngine = GuidanceEngine.create(
            route = route,
            session = sid,
            generation = gen,
            configuration = GuidanceEngineConfiguration(drivingSide = side)
        ) ?: return
        if (takeOverFrom != null) {
            createdEngine.takeOver(takeOverFrom.first, takeOverFrom.second)
        }
        engine = createdEngine
        val guidedPoints = route.steps.flatMap { it.points }
        routeLine = RouteLine.of(route)
        savedRouteFollow = if (ctx.savedRoute != null) (follow ?: savedRouteFollow) else null
        val legFollow = savedRouteFollow?.takeIf { ctx.isFinalLeg && ctx.savedRoute != null }
        activeFollow = legFollow
        if (legFollow == null) {
            activeApproaching = false
            lastApproachRerouteAt = null
            activeJoinAlong = 0.0
            lineProgressAlong = null
        } else {
            activeJoinAlong = joinAlong
            activeApproaching = approach != null
            if (approach == null) lastApproachRerouteAt = null
            if (isNewRide) {
                lineProgressAlong = if (approach != null) null else joinAlong
            }
        }
        lastEstimateSpokeForSeq = null
        lastSpeedOnRoute = null
        lastEstimateOn = false
        inGpsGap = false
        coordinator.bend = null
        voice.newRoute()
        if (isNewRide) {
            _ui.value = _ui.value.copy(isSimulating = false)
            if (previewInboxItem?.first == ctx.id) {
                consumePreviewInboxItem()
            } else {
                restorePreviewInboxItem()
            }
            lastAdmittedFix = location.latestFix.value
            val isResuming = resumingRideId == ctx.id
            if (isResuming) {
                rideStartedAtMs = resumingStartedAtMs
                resumingRideId = null
                resumingStartedAtMs = 0L
            } else {
                rideStartedAtMs = clock.wallNowMs
            }
            coordinator.beginSession(sid)
            recoveryStore.recordCommitted(ctx, rideStartedAtMs, clock.wallNowMs)
            heldRoutes?.holdActive(ctx.id, guidedPoints, blockedRoads.toList(), clock.wallNowMs)
            if (isResuming) {
                onRideResumed?.invoke(ctx, rideStartedAtMs)
            } else {
                onRideStarted?.invoke(ctx)
            }
        } else {
            if (needsNewSession) {
                coordinator.beginSession(sid)
            }
            heldRoutes?.holdActive(ctx.id, guidedPoints, blockedRoads.toList(), clock.wallNowMs)
        }
        val clearedHealth = evaluateHealth(
            snapshot = null,
            estimating = false,
            phaseOverride = OwnRidePhase.NAVIGATING,
            routeErrorOverride = null,
            isCalculatingOverride = false
        )
        val currentSavedFollow = savedRouteFollow
        _ui.value = _ui.value.copy(
            phase = OwnRidePhase.NAVIGATING,
            activeContext = ctx,
            destination = ctx.itinerary.final,
            stops = ctx.itinerary.stops,
            candidates = emptyList(),
            isCalculating = false,
            activeRouteLine = guidedPoints,
            snapshot = null,
            estimate = null,
            sharpBend = null,
            health = clearedHealth,
            routeError = null,
            followRider = true,
            blockedRoadsCount = blockedRoads.size,
            isSimulating = false,
            routeApproach = if (legFollow == null) null else approach,
            nearestSkips = if (legFollow == null) null else _ui.value.nearestSkips,
            joinsNearest = if (legFollow == null) false else _ui.value.joinsNearest,
            activeElevation = if (currentSavedFollow == null) {
                null
            } else {
                _ui.value.activeElevation ?: ctx.savedRoute?.let { routeLibrary?.elevation(it) }
            },
            activeWaypoints = if (currentSavedFollow == null) {
                emptyList()
            } else {
                _ui.value.activeWaypoints.ifEmpty { currentSavedFollow.waypoints }
            },
            routeBack = null
        )
        _state.value = NavigationSourceState(mode, NavigationState.Idle, null, clearedHealth.primary.message)
        if (isNewRide) {
            location.resetAdmission()
        }
        waitingPlan = null
        location.release(LocationOwner.PLANNING)
        location.acquire(LocationOwner.NAVIGATION)
        try {
            if (ensureForegroundService) {
                if (!com.clusternav.android.service.RideForegroundService.start(
                        context,
                        ctx.itinerary.final.label,
                        "Turn-by-turn directions active"
                    )
                ) {
                    _ui.value = _ui.value.copy(
                        routeMessage = com.clusternav.android.service.RideForegroundService.refusalReason.value
                    )
                }
            } else {
                com.clusternav.android.service.RideForegroundService.updateRideNotification(context)
            }
        } catch (_: Exception) {
        }
        refreshWeather()
        startTicker()
    }

    fun endRide(userEnded: Boolean = true, keepingGroup: Boolean = false, openHistory: Boolean = userEnded) {
        val freeRide = _ui.value.freeRide
        if (_ui.value.phase == OwnRidePhase.FREE_RIDE || freeRide != null) {
            val elapsedSec = freeRide?.let {
                ((clock.wallNowMs - it.startedAtMs) / 1000.0).coerceAtLeast(it.elapsedSeconds)
            } ?: 0.0
            val metres = freeRideAccumulator?.estimatedMetres ?: freeRide?.distanceMetres ?: 0.0
            freeRideAccumulator = null
            freeRideLastSampleMs = 0L
            savedRouteFollow = null
            lastApproachRerouteAt = null
            tickerJob?.cancel()
            tickerJob = null
            cancelPendingRoute()
            retireOperation()
            location.release(LocationOwner.FREE_RIDE)
            onRoadAlertsStop?.invoke()
            try {
                com.clusternav.android.service.RideForegroundService.stop(context)
            } catch (_: Exception) {
            }
            val saved = if (freeRide != null) {
                onFreeRideEnded?.invoke(freeRide.rideId, freeRide.startedAtMs, elapsedSec, metres, freeRide.recording) ?: false
            } else {
                false
            }
            voice.stopSpeaking()
            _ui.value = OwnRideUiState(
                riderSample = _ui.value.riderSample,
                recoveryOffer = recoveryStore.pendingOffer(clock.wallNowMs),
                isPhoneHot = _ui.value.isPhoneHot,
                voiceEnabled = settingsStore.settings.value.voiceEnabled
            )
            _state.value = NavigationSourceState(mode, NavigationState.Idle, null)
            if (saved && openHistory) {
                onFreeRideSaved?.invoke()
            }
            return
        }
        val prevPhase = _ui.value.phase
        val wasRiding = prevPhase in setOf(OwnRidePhase.NAVIGATING, OwnRidePhase.AT_STOP, OwnRidePhase.ARRIVED)
        if (prevPhase in setOf(OwnRidePhase.PREVIEW, OwnRidePhase.CONFIRMING)) {
            recoveryStore.clearPendingStart(clock.wallNowMs)
        }
        val ctx = _ui.value.activeContext
        val ownedSession = sessionId
        val dist = engine?.progressMetres ?: 0.0
        tickerJob?.cancel()
        tickerJob = null
        fixture?.stop()
        fixture = null
        engine = null
        routeLine = null
        activeFollow = null
        savedRouteFollow = null
        activeApproaching = false
        lastApproachRerouteAt = null
        activeJoinAlong = 0.0
        lineProgressAlong = null
        previewFollow = null
        previewJoinAlong = 0.0
        previewApproach = null
        _ui.value.pendingDestination?.inboxItemId?.let {
            incomingInbox?.setStatus(it, IncomingStatus.PENDING)
        }
        restorePreviewInboxItem()
        cancelPendingRoute()
        retireOperation()
        if (ownedSession != null && coordinator.session == ownedSession) {
            coordinator.bend = null
            coordinator.endSession()
        }
        sessionId = null
        voice.newRoute()
        weatherCoordinator?.end()
        onRoadAlertsStop?.invoke()
        if (userEnded && ctx != null && !_ui.value.isSimulating &&
            prevPhase in setOf(OwnRidePhase.NAVIGATING, OwnRidePhase.AT_STOP)
        ) {
            recoveryStore.clearRide(ctx.id, clock.wallNowMs)
            heldRoutes?.clearRide(ctx.id)
            onRideCompleted?.invoke(ctx, rideStartedAtMs, dist)
        }
        rideStartedAtMs = 0L
        resumingRideId = null
        resumingStartedAtMs = 0L
        if (wasRiding) {
            if (keepingGroup && onRideEndedKeepingGroup != null) {
                onRideEndedKeepingGroup?.invoke()
            } else {
                onRideEnded?.invoke()
            }
        }
        try {
            com.clusternav.android.service.RideForegroundService.stop(context)
        } catch (_: Exception) {
        }
        blockedRoads.clear()
        waitingPlan = null
        location.release(LocationOwner.NAVIGATION)
        location.release(LocationOwner.PLANNING)
        lastAdmittedFix = null
        lastSpeedOnRoute = null
        _ui.value = OwnRideUiState(
            riderSample = _ui.value.riderSample,
            recoveryOffer = recoveryStore.pendingOffer(clock.wallNowMs),
            isPhoneHot = _ui.value.isPhoneHot,
            voiceEnabled = settingsStore.settings.value.voiceEnabled
        )
        _state.value = NavigationSourceState(mode, NavigationState.Idle, null)
    }

    fun blockRoadAhead(metres: Double) {
        if (_ui.value.phase != OwnRidePhase.NAVIGATING) return
        val line = routeLine ?: return
        val eng = engine ?: return
        val blocked = BlockedRoad.on(line, eng.progressMetres, metres, lastSpeedOnRoute?.first ?: 0.0) ?: return
        blockedRoads.add(blocked)
        _ui.value.activeContext?.let { ctx ->
            heldRoutes?.holdActive(ctx.id, routeLine?.points.orEmpty(), blockedRoads.toList(), clock.wallNowMs)
        }
        _ui.value = _ui.value.copy(blockedRoadsCount = blockedRoads.size)
        voice.speakLine("Avoiding road ahead. Finding a new route.", "Evitando la vía adelante. Buscando nueva ruta.", interrupt = true)
        requestReroute(isExplicit = true)
    }

    fun reopenBlockedRoads() {
        if (_ui.value.phase != OwnRidePhase.NAVIGATING) return
        blockedRoads.clear()
        _ui.value.activeContext?.let { ctx ->
            heldRoutes?.holdActive(ctx.id, routeLine?.points.orEmpty(), emptyList(), clock.wallNowMs)
        }
        _ui.value = _ui.value.copy(blockedRoadsCount = 0)
        requestReroute(isExplicit = true)
    }

    fun skipStop(): Boolean {
        if (_ui.value.phase != OwnRidePhase.NAVIGATING) return false
        val ctx = _ui.value.activeContext ?: return false
        val outcome = ItineraryPolicy.skipStop(ctx)
        return if (outcome is ItineraryPolicy.Outcome.Success) {
            val places = outcome.context.itinerary.stops.map { it.coordinate } + outcome.context.itinerary.final.coordinate
            heldRoutes?.keepLegs(places, outcome.context.id, clock.wallNowMs)
            requestReplacementRoute(outcome.context, expectedPhase = OwnRidePhase.NAVIGATING)
            true
        } else {
            false
        }
    }

    fun continueFromStop() {
        if (isOtherModeActive()) return
        val ctx = _ui.value.activeContext ?: return
        val outcome = ItineraryPolicy.continueJourney(ctx)
        if (outcome is ItineraryPolicy.Outcome.Success) {
            if (_ui.value.isSimulating) {
                beginSimulationNavigation(outcome.context)
            } else {
                requestReplacementRoute(outcome.context, expectedPhase = OwnRidePhase.AT_STOP)
            }
        }
    }

    fun addStopWhileRiding(stop: RideDestination, inboxItemId: String? = null): String? {
        val ctx = _ui.value.activeContext ?: run {
            inboxItemId?.let { incomingInbox?.setStatus(it, IncomingStatus.PENDING) }
            return "No active ride."
        }
        return when (val outcome = ItineraryPolicy.addStop(stop, ctx)) {
            is ItineraryPolicy.Outcome.Success -> {
                requestReplacementRoute(outcome.context, expectedPhase = OwnRidePhase.NAVIGATING, inboxItemId = inboxItemId)
                null
            }
            is ItineraryPolicy.Outcome.Failure -> {
                inboxItemId?.let { incomingInbox?.setStatus(it, IncomingStatus.PENDING) }
                when (outcome.refusal) {
                    ItineraryPolicy.Refusal.TOO_MANY_STOPS -> "Up to 8 stops can be added."
                    ItineraryPolicy.Refusal.WRONG_PHASE -> "Finish or continue from your current stop first."
                }
            }
        }
    }

    fun replaceDestinationWhileRiding(destination: RideDestination, inboxItemId: String? = null): String? {
        if (_ui.value.phase != OwnRidePhase.NAVIGATING) {
            inboxItemId?.let { incomingInbox?.setStatus(it, IncomingStatus.PENDING) }
            return "No active ride."
        }
        val ctx = _ui.value.activeContext ?: run {
            inboxItemId?.let { incomingInbox?.setStatus(it, IncomingStatus.PENDING) }
            return "No active ride."
        }
        val next = RideContext.of(
            id = ctx.id,
            itinerary = Itinerary(final = destination, stops = emptyList()),
            preferences = ctx.preferences,
            savedRoute = null
        ) ?: run {
            inboxItemId?.let { incomingInbox?.setStatus(it, IncomingStatus.PENDING) }
            return "Invalid destination."
        }
        requestReplacementRoute(next, expectedPhase = OwnRidePhase.NAVIGATING, inboxItemId = inboxItemId)
        return null
    }

    fun resumeRecoveryOffer() {
        if (isOtherModeActive()) return
        val offer = _ui.value.recoveryOffer ?: return
        if (settingsStore.settings.value.simulationMode) return
        val ctx = when (offer) {
            is RecoveryOffer.Resume -> offer.intent.context
            is RecoveryOffer.UnfinishedStart -> offer.pending.context
        }
        val origStartMs = when (offer) {
            is RecoveryOffer.Resume -> offer.intent.startedAtMs
            is RecoveryOffer.UnfinishedStart -> offer.pending.recordedAtMs
        }
        settingsStore.update {
            it.copy(
                avoidTolls = ctx.preferences.avoidTolls,
                avoidHighways = ctx.preferences.avoidHighways,
                routeCurviness = ctx.preferences.curviness,
                prefersPaved = ctx.preferences.prefersPaved
            )
        }
        blockedRoads.clear()
        heldRoutes?.blockedFor(ctx.id, clock.wallNowMs)?.let { blockedRoads.addAll(it) }
        rideStartedAtMs = origStartMs
        _ui.value = _ui.value.copy(recoveryOffer = null, blockedRoadsCount = blockedRoads.size, isSimulating = false)

        _ui.value.pendingDestination?.inboxItemId?.let {
            incomingInbox?.setStatus(it, IncomingStatus.PENDING)
        }
        restorePreviewInboxItem()
        if (ctx.phase == LegPhase.AT_STOP) {
            cancelPendingRoute()
            retireOperation()
            clearWaitingPlan()
            resumingRideId = null
            resumingStartedAtMs = 0L
            val savedRef = ctx.savedRoute
            val recoveredFollow = savedRef?.let { routeLibrary?.followed(it) }
            val recoveredElev = savedRef?.let { routeLibrary?.elevation(it) }
            val recoveredWaypoints = recoveredFollow?.waypoints.orEmpty()
            savedRouteFollow = recoveredFollow
            activeFollow = recoveredFollow?.takeIf { ctx.isFinalLeg }
            location.acquire(LocationOwner.NAVIGATION)
            _ui.value = _ui.value.copy(
                phase = OwnRidePhase.AT_STOP,
                activeContext = ctx,
                destination = ctx.itinerary.final,
                stops = ctx.itinerary.stops,
                blockedRoadsCount = blockedRoads.size,
                activeElevation = recoveredElev,
                activeWaypoints = recoveredWaypoints,
                routeError = null,
                isSimulating = false
            )
            onRideResumed?.invoke(ctx, origStartMs)
            return
        }

        resumingRideId = ctx.id
        resumingStartedAtMs = origStartMs
        val savedRef = ctx.savedRoute
        if (savedRef != null && ctx.itinerary.stops.isEmpty()) {
            rideRoute(savedRef, joinsNearest = true, overrideContext = ctx, preserveBlockedRoads = true)
        } else {
            planTo(
                destination = ctx.itinerary.final,
                stops = ctx.itinerary.stops,
                savedRouteRef = savedRef,
                overrideContext = ctx,
                preserveBlockedRoads = true
            )
        }
    }

    fun discardRecoveryOffer() {
        val offer = _ui.value.recoveryOffer ?: return
        recoveryStore.clearRide(offer.rideId, clock.wallNowMs)
        heldRoutes?.clearRide(offer.rideId)
        _ui.value = _ui.value.copy(recoveryOffer = null)
    }

    fun recenter() {
        _ui.value = _ui.value.copy(followRider = true)
    }

    fun onUserMovedMap() {
        if (_ui.value.followRider) {
            _ui.value = _ui.value.copy(followRider = false)
        }
    }

    fun nudgeZoom(steps: Int) {
        followCamera.nudge(steps)
        settingsStore.update { it.copy(followZoomBias = followCamera.bias) }
        _ui.value = _ui.value.copy(
            cameraDistanceMetres = followCamera.distance,
            cameraPitch = followCamera.pitch
        )
    }

    fun setCockpitMode(enabled: Boolean) {
        _ui.value = _ui.value.copy(cockpitMode = enabled)
    }

    fun repeatInstruction(): Boolean {
        val current = _ui.value
        if (!current.voiceEnabled || !current.directionEligible) return false
        val snap = current.eligibleSnapshot ?: return false
        return voice.repeat(snap, eligible = true)
    }

    fun currentRouteProgress(): Pair<RouteLine, Double>? {
        val line = routeLine ?: return null
        val eng = engine ?: return null
        return if (_ui.value.phase == OwnRidePhase.NAVIGATING) line to eng.progressMetres else null
    }

    fun rehearsalSteps(): List<com.clusternav.core.domain.GuidanceStep> {
        val current = _ui.value
        if (current.isSimulating) {
            return RouteRehearsal.steps(FixtureRoute.demo(settingsStore.settings.value.drivingSide.resolved()))
        }
        val route = current.selectedCandidate?.route ?: return emptyList()
        return RouteRehearsal.steps(
            route,
            GuidanceEngineConfiguration(drivingSide = settingsStore.settings.value.drivingSide.resolved())
        )
    }

    private fun onFix(admitted: AdmittedFix) {
        val fix = admitted.fix
        val sample = admitted.sample
        lastAdmittedFix = admitted
        if (!_ui.value.isSimulating) {
            onRideAdmittedFix?.invoke(admitted)
        }
        if (_ui.value.phase == OwnRidePhase.FREE_RIDE) {
            val fr = _ui.value.freeRide ?: return
            val acc = freeRideAccumulator ?: return
            acc.add(fix)
            freeRideLastSampleMs = clock.wallNowMs
            _ui.value = _ui.value.copy(
                freeRide = fr.copy(
                    elapsedSeconds = ((clock.wallNowMs - fr.startedAtMs) / 1000.0).coerceAtLeast(0.0),
                    distanceMetres = acc.estimatedMetres,
                    speedMps = sample.cleanSpeed,
                    altitudeMetres = sample.cleanAltitude ?: fr.altitudeMetres,
                    hasGpsFix = true
                ),
                speedMps = sample.cleanSpeed,
                altitudeMetres = sample.cleanAltitude ?: _ui.value.altitudeMetres
            )
            return
        }
        val eng = engine ?: return
        if (_ui.value.phase != OwnRidePhase.NAVIGATING) return
        val follow = activeFollow
        val ctxForApproach = _ui.value.activeContext
        if (activeApproaching && follow != null && ctxForApproach?.isFinalLeg == true && ctxForApproach.savedRoute != null) {
            val side = settingsStore.settings.value.drivingSide.resolved()
            followCamera.update(fix.speed ?: 0.0, null)
            _ui.value = _ui.value.copy(
                cameraDistanceMetres = followCamera.distance,
                cameraPitch = followCamera.pitch,
                speedMps = sample.cleanSpeed,
                altitudeMetres = sample.cleanAltitude ?: _ui.value.altitudeMetres
            )
            val (joined, avoidedBlock) = joinFollowedLine(follow, sample.coordinate, lineProgressAlong, resuming = true)
            when (joined) {
                is RouteLine.Join.OnLine -> if (!avoidedBlock) {
                    val onLineRoute = follow.line.route(joined.along, leadIn = null, drivingSide = side)
                    activeApproaching = false
                    lastApproachRerouteAt = null
                    activeJoinAlong = joined.along
                    lineProgressAlong = joined.along
                    beginNavigationWithRoute(ctxForApproach, onLineRoute, isNewRide = false, follow = follow, joinAlong = joined.along, approach = null)
                    val joinedUpdate = engine?.update(fix)
                    if (joinedUpdate != null) {
                        handleSnapshot(joinedUpdate.snapshot, estimate = null, bend = null)
                    }
                    return
                }
                is RouteLine.Join.Reach -> {
                    _ui.value = _ui.value.copy(
                        routeApproach = RouteApproach.between(sample.coordinate, joined.coordinate)
                    )
                    val lastAttempt = lastApproachRerouteAt
                    val dueForRetry = lastAttempt == null || (clock.now - lastAttempt) >= 20.seconds
                    if (dueForRetry && router.canRoute(sample.coordinate, joined.coordinate)) {
                        lastApproachRerouteAt = clock.now
                        rerouteToTarget(ctxForApproach, isExplicit = false)
                    }
                    return
                }
            }
        }
        val update = eng.update(fix)
        if (follow != null && (update.snapshot.state == NavigationState.Active || update.snapshot.state == NavigationState.Arrived)) {
            val remaining = (routeLine?.length ?: eng.progressMetres) - eng.progressMetres
            val along = follow.line.length - remaining
            if (along >= activeJoinAlong) lineProgressAlong = along
        }
        if (update.snapshot.state == NavigationState.Active || update.snapshot.state == NavigationState.Arrived) {
            val speed = sample.cleanSpeed
            if (speed != null) {
                lastSpeedOnRoute = speed to admitted.measuredAt
            } else {
                val prev = lastSpeedOnRoute
                if (prev != null && (admitted.measuredAt - prev.second) > SPEED_LIFETIME) {
                    lastSpeedOnRoute = null
                }
            }
        }
        val bend = if (settingsStore.settings.value.sharpBendWarnings) {
            eng.sharpBend(fix.speed ?: 0.0)
        } else {
            null
        }
        val metresToTurn = update.snapshot.step?.distanceMetres?.toDouble()
        followCamera.update(fix.speed ?: 0.0, metresToTurn)
        _ui.value = _ui.value.copy(
            cameraDistanceMetres = followCamera.distance,
            cameraPitch = followCamera.pitch,
            speedMps = sample.cleanSpeed,
            altitudeMetres = sample.cleanAltitude ?: _ui.value.altitudeMetres
        )
        handleSnapshot(update.snapshot, estimate = null, bend = bend)
        if (update.requestReroute) {
            requestReroute()
        }
    }

    private fun handleSnapshot(
        snapshot: NavigationSnapshot,
        estimate: GuidanceEstimate?,
        bend: SharpBend?
    ) {
        val hadEstimate = _ui.value.estimate != null
        val ctx = _ui.value.activeContext
        var phase = _ui.value.phase
        if (snapshot.state == NavigationState.Arrived && ctx != null) {
            when (val arrival = ItineraryPolicy.arrival(ctx)) {
                is ItineraryPolicy.Arrival.ReachedStop -> {
                    phase = OwnRidePhase.AT_STOP
                    cancelPendingRoute()
                    retireOperation()
                    fixture?.stop()
                    fixture = null
                    weatherCoordinator?.pause()
                    engine = null
                    routeLine = null
                    sessionId = null
                    coordinator.endSession()
                    _ui.value = _ui.value.copy(activeContext = arrival.context, stops = arrival.context.itinerary.stops)
                    if (!_ui.value.isSimulating) {
                        recoveryStore.recordCommitted(arrival.context, rideStartedAtMs, clock.wallNowMs)
                    }
                }
                ItineraryPolicy.Arrival.Completed -> {
                    phase = OwnRidePhase.ARRIVED
                    cancelPendingRoute()
                    retireOperation()
                    weatherCoordinator?.pause()
                    location.release(LocationOwner.NAVIGATION)
                    if (!_ui.value.isSimulating) {
                        recoveryStore.clearRide(ctx.id, clock.wallNowMs)
                        heldRoutes?.clearRide(ctx.id)
                        onRideArrived?.invoke(ctx)
                        onRideCompleted?.invoke(ctx, rideStartedAtMs, engine?.progressMetres ?: 0.0)
                    }
                    ctx.savedRoute?.let { ref ->
                        _ui.value = _ui.value.copy(routeBack = SavedRouteRef(ref.id, reversed = !ref.reversed))
                    }
                }
                ItineraryPolicy.Arrival.Ignored -> Unit
            }
        }

        // Never send GPS-gap estimates to the motorcycle dashboard or Lock Screen.
        if (phase != OwnRidePhase.AT_STOP) {
            if (estimate == null) {
                coordinator.receive(snapshot)
            } else {
                coordinator.tick()
            }
        }

        val healthWithoutEstimate = evaluateHealth(snapshot, estimating = false, phaseOverride = phase)
        val allowEstimate = phase == OwnRidePhase.NAVIGATING &&
            !_ui.value.isSimulating &&
            healthWithoutEstimate.items.any { it.kind == RideHealth.Kind.POSITION }
        val activeEstimate = estimate?.takeIf { allowEstimate }
        val health = if (activeEstimate != null) {
            evaluateHealth(snapshot, estimating = true, phaseOverride = phase)
        } else {
            healthWithoutEstimate
        }
        val finalEstimate = activeEstimate?.takeIf { health.estimating }
        val estimateOn = finalEstimate != null
        if (estimateOn != lastEstimateOn) {
            lastEstimateOn = estimateOn
            onDiagnosticsEvent?.invoke(DiagnosticsLog.Event.Estimate(estimateOn))
        }
        if (snapshot.state != lastNavStateLogged) {
            lastNavStateLogged = snapshot.state
            onDiagnosticsEvent?.invoke(DiagnosticsLog.Event.NavState(snapshot.state))
        }
        val eligible = phase == OwnRidePhase.NAVIGATING && health.directionEligible
        val shownBend = bend?.takeIf { eligible && snapshot.state == NavigationState.Active }

        coordinator.bend = shownBend?.let {
            ClusterGuidance.Bend(isLeft = it.isLeft, isHairpin = it.isHairpin)
        }
        voice.setEligible(eligible)
        if (settingsStore.settings.value.voiceEnabled) {
            voice.handleSnapshot(snapshot, eligible = eligible)
            if (shownBend != null) voice.handleSharpBend(shownBend)
            voice.checkCallEnded(snapshot, eligible = eligible)
        }

        if (finalEstimate != null &&
            settingsStore.settings.value.voiceEnabled &&
            (finalEstimate.isNear || finalEstimate.step.distanceMetres <= 500) &&
            lastEstimateSpokeForSeq != finalEstimate.step.sequence
        ) {
            lastEstimateSpokeForSeq = finalEstimate.step.sequence
            val line = finalEstimate.spokenWarning
            voice.speakLine(line.english, line.spanish, interrupt = false)
        }

        if (hadEstimate && finalEstimate == null && !health.directionEligible && healthWithoutEstimate.items.any { it.kind == RideHealth.Kind.POSITION } && phase == OwnRidePhase.NAVIGATING) {
            lastEstimateSpokeForSeq = null
            voice.speakLine(
                "Directions are paused until GPS is back.",
                "Indicaciones en pausa hasta que vuelva el GPS.",
                interrupt = false
            )
        }

        _ui.value = _ui.value.copy(
            phase = phase,
            snapshot = snapshot,
            estimate = finalEstimate,
            sharpBend = shownBend,
            health = health,
            voiceEnabled = settingsStore.settings.value.voiceEnabled
        )
        _state.value = NavigationSourceState(mode, snapshot.state, snapshot, health.primary.message)
        try {
            com.clusternav.android.service.RideForegroundService.updateRideNotification(context)
        } catch (_: Exception) {
        }
    }

    private fun joinFollowedLine(
        follow: FollowedRoute,
        origin: Coordinate,
        knownAlong: Double?,
        resuming: Boolean
    ): Pair<RouteLine.Join, Boolean> {
        val rawJoin = follow.line.join(origin, progress = knownAlong, resuming = resuming)
        if (blockedRoads.isEmpty()) return rawJoin to false
        val rawAlong = when (rawJoin) {
            is RouteLine.Join.OnLine -> rawJoin.along
            is RouteLine.Join.Reach -> rawJoin.along
        }
        val baseAlong = knownAlong ?: 0.0
        val clearAlong = blockedRoads
            .mapNotNull { it.endOn(follow.line, baseAlong) }
            .filter { it > rawAlong }
            .maxOrNull()
        return if (clearAlong != null) {
            val destAlong = minOf(clearAlong, follow.line.length)
            val destCoord = if (destAlong < follow.line.length - 5.0) {
                follow.line.pointAt(destAlong)
            } else {
                follow.line.points.last()
            }
            RouteLine.Join.Reach(destCoord, destAlong) to true
        } else {
            rawJoin to false
        }
    }

    fun retryRoute() {
        requestReroute(isExplicit = true)
    }

    private fun requestReroute(isExplicit: Boolean = false) {
        val ctx = _ui.value.activeContext ?: return
        rerouteToTarget(ctx, isExplicit = isExplicit)
    }

    private fun rerouteToTarget(ctx: RideContext, isExplicit: Boolean = false) {
        val admitted = freshAdmittedFix() ?: return
        val origin = admitted.sample.coordinate
        val follow = activeFollow?.takeIf { ctx.isFinalLeg && ctx.savedRoute != null }
        val side = settingsStore.settings.value.drivingSide.resolved()
        var spliceJoinAlong: Double? = null
        var reachJoinCoord: Coordinate? = null
        var routeDestination = ctx.activeTarget.coordinate
        if (follow != null) {
            val (join, avoidedBlock) = joinFollowedLine(follow, origin, lineProgressAlong, resuming = false)
            when (join) {
                is RouteLine.Join.OnLine -> {
                    val onLineRoute = follow.line.route(join.along, leadIn = null, drivingSide = side)
                    activeApproaching = false
                    activeJoinAlong = join.along
                    lineProgressAlong = join.along
                    beginNavigationWithRoute(ctx, onLineRoute, isNewRide = false, follow = follow, joinAlong = join.along, approach = null)
                    return
                }
                is RouteLine.Join.Reach -> {
                    if (!router.canRoute(origin, join.coordinate)) {
                        if (!avoidedBlock && blockedRoads.isEmpty()) {
                            activeApproaching = true
                            _ui.value = _ui.value.copy(
                                routeApproach = RouteApproach.between(origin, join.coordinate)
                            )
                        } else {
                            reportRouteFailure(RouteRequestFailure.Blocked)
                        }
                        return
                    }
                    spliceJoinAlong = join.along
                    routeDestination = join.coordinate
                    reachJoinCoord = join.coordinate
                }
            }
        }
        val sid = sessionId ?: return
        val expectedGen = generation
        if (!canDispatchOrQueue(isExplicit = isExplicit) {
                if (_ui.value.phase == OwnRidePhase.NAVIGATING && _ui.value.activeContext?.id == ctx.id) {
                    rerouteToTarget(ctx, isExplicit = true)
                }
            }
        ) {
            return
        }
        retireOperation()
        val auth = routeGate.authorize(destinationCount = 1)
        val ticket = (auth as? RouteAuthorization.Authorized)?.ticket ?: return
        val rid = UUID.randomUUID()
        val target = ctx.activeTarget
        val op = ActiveRouteOperation(
            id = rid,
            ticket = ticket,
            target = target,
            context = ctx,
            session = sid,
            sourceGeneration = expectedGen,
            isPreview = false
        )
        activeOperation = op
        coordinator.beginReroute(rid, sid)
        val s = settingsStore.settings.value
        val query = DirectionsQuery(
            origin = origin,
            destination = routeDestination,
            avoidTolls = s.avoidTolls,
            avoidHighways = s.avoidHighways,
            heading = if (blockedRoads.isNotEmpty()) null else admitted.sample.travelCourse,
            alternatives = blockedRoads.isNotEmpty(),
            avoiding = blockedRoads.toList(),
            curviness = s.routeCurviness,
            prefersPaved = s.prefersPaved
        )
        val oldEngine = engine
        router.route(query) { result ->
            val currentOp = activeOperation
            if (currentOp == null || currentOp.id != rid) return@route
            activeOperation = null
            routeGate.finish(ticket)
            coordinator.endReroute(rid)
            val stateNow = _ui.value
            if (stateNow.phase != OwnRidePhase.NAVIGATING ||
                sessionId != op.session ||
                coordinator.session != op.session ||
                generation != op.sourceGeneration ||
                stateNow.activeContext?.activeTarget != op.target
            ) {
                return@route
            }
            when (result) {
                is RouteResult.Success -> {
                    val allowed = if (blockedRoads.isNotEmpty()) {
                        result.value.filter { cand -> blockedRoads.none { it.isUsedBy(cand.line) } }
                    } else {
                        result.value
                    }
                    if (allowed.isEmpty()) {
                        reportRouteFailure(RouteRequestFailure.Blocked)
                        return@route
                    }
                    val course = (lastAdmittedFix ?: location.latestFix.value)?.sample?.travelCourse
                    val speed = lastSpeedOnRoute?.first ?: 0.0
                    val idx = if (course != null && speed >= ForwardRoute.LEAST_SPEED) {
                        ForwardRoute.best(allowed.map { it.route }, course) ?: 0
                    } else {
                        0
                    }
                    val chosen = allowed[idx]
                    val finalRoute = if (follow != null && spliceJoinAlong != null) {
                        follow.line.route(spliceJoinAlong, leadIn = chosen.route, drivingSide = side)
                    } else {
                        chosen.route
                    }
                    val nextFollow = follow ?: activeFollow
                    val nextJoinAlong = when {
                        nextFollow != null && spliceJoinAlong != null -> spliceJoinAlong
                        nextFollow != null -> activeJoinAlong
                        else -> 0.0
                    }
                    beginNavigationWithRoute(
                        ctx = ctx,
                        route = finalRoute,
                        isNewRide = false,
                        follow = nextFollow,
                        joinAlong = nextJoinAlong,
                        approach = null,
                        takeOverFrom = oldEngine?.let { it to origin }
                    )
                }
                is RouteResult.Failure -> {
                    val joinCoord = reachJoinCoord
                    if (follow != null && joinCoord != null && blockedRoads.isEmpty()) {
                        activeApproaching = true
                        _ui.value = _ui.value.copy(
                            routeApproach = RouteApproach.between(origin, joinCoord)
                        )
                    }
                    reportRouteFailure(result.error)
                }
            }
        }
    }

    private fun requestReplacementRoute(
        nextContext: RideContext,
        expectedPhase: OwnRidePhase,
        inboxItemId: String? = null
    ) {
        if (inboxItemId != null) {
            incomingInbox?.setStatus(inboxItemId, IncomingStatus.RESERVED)
        }
        if (_ui.value.phase != expectedPhase) {
            inboxItemId?.let { incomingInbox?.setStatus(it, IncomingStatus.PENDING) }
            return
        }
        val admitted = freshAdmittedFix()
        val origin = admitted?.sample?.coordinate
        if (origin == null) {
            inboxItemId?.let { incomingInbox?.setStatus(it, IncomingStatus.PENDING) }
            reportRouteFailure(RouteRequestFailure.Other("Waiting for a fresh GPS position"))
            return
        }
        val currentSession = sessionId
        val expectedGen = generation
        if (!canDispatchOrQueue(
                isExplicit = true,
                onCancel = { inboxItemId?.let { incomingInbox?.setStatus(it, IncomingStatus.PENDING) } }
            ) {
                requestReplacementRoute(nextContext, expectedPhase, inboxItemId)
            }
        ) {
            if (!routeGatePolicyAllows()) {
                inboxItemId?.let { incomingInbox?.setStatus(it, IncomingStatus.PENDING) }
            }
            return
        }
        retireOperation()
        val auth = routeGate.authorize(destinationCount = 1)
        val ticket = (auth as? RouteAuthorization.Authorized)?.ticket ?: run {
            inboxItemId?.let { incomingInbox?.setStatus(it, IncomingStatus.PENDING) }
            return
        }
        val rid = UUID.randomUUID()
        val target = nextContext.activeTarget
        val op = ActiveRouteOperation(
            id = rid,
            ticket = ticket,
            target = target,
            context = nextContext,
            session = currentSession,
            sourceGeneration = expectedGen,
            isPreview = expectedPhase == OwnRidePhase.AT_STOP,
            inboxItemId = inboxItemId
        )
        activeOperation = op
        if (expectedPhase == OwnRidePhase.NAVIGATING && currentSession != null) {
            coordinator.beginReroute(rid, currentSession)
        }
        val s = settingsStore.settings.value
        val finalChanged = nextContext.itinerary.final != _ui.value.activeContext?.itinerary?.final
        val activeAvoid = if (finalChanged) emptyList() else blockedRoads.toList()
        val rideFollow = if (nextContext.savedRoute != null && !finalChanged) {
            savedRouteFollow ?: activeFollow ?: routeLibrary?.followed(nextContext.savedRoute!!)
        } else {
            null
        }
        val keepFollow = rideFollow?.takeIf { nextContext.isFinalLeg }
        val side = s.drivingSide.resolved()
        var spliceJoinAlong: Double? = null
        var routeDestination = target.coordinate
        if (keepFollow != null) {
            val (join, avoidedBlock) = joinFollowedLine(keepFollow, origin, lineProgressAlong, resuming = true)
            when (join) {
                is RouteLine.Join.OnLine -> if (!avoidedBlock) {
                    activeOperation = null
                    routeGate.finish(ticket)
                    if (expectedPhase == OwnRidePhase.NAVIGATING && currentSession != null) {
                        coordinator.endReroute(rid)
                    }
                    inboxItemId?.let { incomingInbox?.consume(it) }
                    recoveryStore.recordCommitted(nextContext, rideStartedAtMs, clock.wallNowMs)
                    val onLineRoute = keepFollow.line.route(join.along, leadIn = null, drivingSide = side)
                    beginNavigationWithRoute(
                        ctx = nextContext,
                        route = onLineRoute,
                        isNewRide = false,
                        follow = rideFollow,
                        joinAlong = join.along,
                        approach = null,
                        newSession = true,
                        ensureForegroundService = expectedPhase == OwnRidePhase.AT_STOP
                    )
                    return
                }
                is RouteLine.Join.Reach -> {
                    spliceJoinAlong = join.along
                    routeDestination = join.coordinate
                }
            }
        }
        val query = DirectionsQuery(
            origin = origin,
            destination = routeDestination,
            avoidTolls = s.avoidTolls,
            avoidHighways = s.avoidHighways,
            heading = if (activeAvoid.isNotEmpty()) null else admitted.sample.travelCourse,
            alternatives = activeAvoid.isNotEmpty(),
            avoiding = activeAvoid,
            curviness = s.routeCurviness,
            prefersPaved = s.prefersPaved
        )
        router.route(query) { result ->
            val currentOp = activeOperation
            if (currentOp == null || currentOp.id != rid) return@route
            activeOperation = null
            routeGate.finish(ticket)
            if (expectedPhase == OwnRidePhase.NAVIGATING && currentSession != null) {
                coordinator.endReroute(rid)
            }
            val stateNow = _ui.value
            val stillValid = stateNow.phase == expectedPhase && (
                expectedPhase == OwnRidePhase.AT_STOP ||
                    (sessionId == op.session && coordinator.session == op.session && generation == op.sourceGeneration)
                )
            if (!stillValid) {
                op.inboxItemId?.let { incomingInbox?.setStatus(it, IncomingStatus.PENDING) }
                return@route
            }
            when (result) {
                is RouteResult.Success -> {
                    val allowed = if (activeAvoid.isNotEmpty()) {
                        result.value.filter { cand -> activeAvoid.none { it.isUsedBy(cand.line) } }
                    } else {
                        result.value
                    }
                    val chosen = allowed.firstOrNull() ?: run {
                        op.inboxItemId?.let { incomingInbox?.setStatus(it, IncomingStatus.PENDING) }
                        reportRouteFailure(if (activeAvoid.isNotEmpty()) RouteRequestFailure.Blocked else RouteRequestFailure.NoRoute)
                        return@route
                    }
                    op.inboxItemId?.let { incomingInbox?.consume(it) }
                    if (finalChanged) {
                        blockedRoads.clear()
                    }
                    val finalRoute = if (keepFollow != null && spliceJoinAlong != null) {
                        keepFollow.line.route(spliceJoinAlong, leadIn = chosen.route, drivingSide = side)
                    } else {
                        chosen.route
                    }
                    recoveryStore.recordCommitted(nextContext, rideStartedAtMs, clock.wallNowMs)
                    beginNavigationWithRoute(
                        ctx = nextContext,
                        route = finalRoute,
                        isNewRide = false,
                        follow = rideFollow,
                        joinAlong = spliceJoinAlong ?: if (keepFollow != null) activeJoinAlong else 0.0,
                        approach = null,
                        newSession = true,
                        ensureForegroundService = expectedPhase == OwnRidePhase.AT_STOP
                    )
                }
                is RouteResult.Failure -> {
                    op.inboxItemId?.let { incomingInbox?.setStatus(it, IncomingStatus.PENDING) }
                    reportRouteFailure(result.error)
                }
            }
        }
    }

    private fun reportRouteFailure(error: RouteRequestFailure) {
        val current = _ui.value
        val updated = current.copy(routeError = error.userMessage)
        _ui.value = updated
        updated.snapshot?.let { snap ->
            _ui.value = _ui.value.copy(health = evaluateHealth(snap, estimating = updated.estimate != null))
        }
        if (error is RouteRequestFailure.Blocked) {
            voice.speakLine(
                "No way round the blocked road was found.",
                "No se encontró un desvío para la vía cortada.",
                interrupt = true
            )
        }
    }

    private fun cancelPendingRoute() {
        routeStyle.cancel()
        loopCoordinator.cancel()
        if (_ui.value.twistySearch == TwistySearchState.SEARCHING) {
            _ui.value = _ui.value.copy(twistySearch = TwistySearchState.IDLE)
        }
        val job = pendingRouteJob
        val cancel = pendingRouteCancel
        pendingRouteJob = null
        pendingRouteAction = null
        pendingRouteCancel = null
        job?.cancel()
        cancel?.invoke()
    }

    private fun routeGatePolicyAllows(): Boolean {
        val p = routeGate.policy
        if (p is RouteRequestPolicy.Disabled) return false
        if (p is RouteRequestPolicy.Metered) {
            val u = routeGate.usage
            if (u.dayCount >= p.limits.perDay || u.monthCount >= p.limits.perMonth) return false
        }
        return true
    }

    private fun canDispatchOrQueue(
        isExplicit: Boolean,
        onCancel: (() -> Unit)? = null,
        retry: () -> Unit
    ): Boolean {
        if (!routeGatePolicyAllows()) {
            return false
        }
        val remaining = routeGate.cooldown
        if (remaining > kotlin.time.Duration.ZERO) {
            if (!isExplicit) return false
            val previousCancel = pendingRouteCancel
            pendingRouteJob?.cancel()
            pendingRouteCancel = null
            previousCancel?.invoke()
            val expectedPhase = _ui.value.phase
            val expectedRideId = _ui.value.activeContext?.id
            pendingRouteAction = retry
            pendingRouteCancel = onCancel
            val waitMs = remaining.inWholeMilliseconds.coerceAtLeast(1L)
            pendingRouteJob = scope.launch {
                delay(waitMs)
                val next = pendingRouteAction ?: return@launch
                val cancel = pendingRouteCancel
                pendingRouteAction = null
                pendingRouteCancel = null
                pendingRouteJob = null
                val stillSameRide = _ui.value.phase == expectedPhase &&
                    _ui.value.activeContext?.id == expectedRideId
                if (!stillSameRide) {
                    cancel?.invoke()
                    return@launch
                }
                val stillLeft = routeGate.cooldown
                if (stillLeft <= kotlin.time.Duration.ZERO || stillLeft < remaining) {
                    next()
                } else {
                    cancel?.invoke()
                }
            }
            return false
        }
        if (!isExplicit && activeOperation != null) {
            return false
        }
        if (isExplicit) {
            cancelPendingRoute()
        }
        return true
    }

    private fun currentPreviewInboxItemId(): String? {
        val currentId = _ui.value.activeContext?.id ?: return null
        return previewInboxItem?.takeIf { it.first == currentId }?.second
    }

    private fun restorePreviewInboxItem(expectedRideId: RideId? = null, expectedItemId: String? = null) {
        val current = previewInboxItem ?: return
        if (expectedRideId != null && current.first != expectedRideId) return
        if (expectedItemId != null && current.second != expectedItemId) return
        previewInboxItem = null
        incomingInbox?.setStatus(current.second, IncomingStatus.PENDING)
    }

    private fun consumePreviewInboxItem() {
        val id = previewInboxItem?.second ?: return
        previewInboxItem = null
        incomingInbox?.consume(id)
    }

    private fun retireOperation() {
        val op = activeOperation ?: return
        activeOperation = null
        op.inboxItemId?.let { incomingInbox?.setStatus(it, IncomingStatus.PENDING) }
        routeGate.finish(op.ticket)
        onDiagnosticsEvent?.invoke(DiagnosticsLog.Event.RouteRequest(DiagnosticsLog.RouteRequestSummary.CANCELLED))
        if (!op.isPreview) {
            coordinator.endReroute(op.id)
        }
    }

    private fun routeFailureSummary(error: RouteRequestFailure): DiagnosticsLog.RouteRequestSummary = when (error) {
        RouteRequestFailure.NoRoute, RouteRequestFailure.NoOfflineMap, RouteRequestFailure.Blocked, is RouteRequestFailure.Unreachable ->
            DiagnosticsLog.RouteRequestSummary.FAILED_NO_ROUTE
        RouteRequestFailure.Network -> DiagnosticsLog.RouteRequestSummary.FAILED_NETWORK
        is RouteRequestFailure.Other -> DiagnosticsLog.RouteRequestSummary.FAILED_OTHER
    }

    private fun evaluateHealth(
        snapshot: NavigationSnapshot?,
        estimating: Boolean,
        phaseOverride: OwnRidePhase = _ui.value.phase,
        routeErrorOverride: String? = _ui.value.routeError,
        isCalculatingOverride: Boolean = _ui.value.isCalculating
    ): RideHealth {
        val fix = lastAdmittedFix ?: location.latestFix.value
        val position = when {
            !location.hasFinePermission() && !_ui.value.isSimulating -> RideHealthInput.Position.PermissionDenied
            _ui.value.isSimulating -> snapshot?.measurementAt?.let {
                RideHealthInput.Position.Measured(clock.now - it, 5.0)
            } ?: RideHealthInput.Position.None
            fix == null -> RideHealthInput.Position.None
            else -> {
                val used = if (phaseOverride == OwnRidePhase.NAVIGATING && snapshot?.state == NavigationState.Active) {
                    snapshot.measurementAt
                } else {
                    null
                }
                val measured = minOf(used ?: fix.measuredAt, fix.measuredAt)
                RideHealthInput.Position.Measured(clock.now - measured, fix.sample.horizontalAccuracy)
            }
        }
        val link = when (bikeLink.state.value) {
            is BikeLinkState.Ready -> RideHealthInput.Link.READY
            is BikeLinkState.Connecting, is BikeLinkState.Discovering, BikeLinkState.Scanning -> RideHealthInput.Link.CONNECTING
            else -> if (bikeLink.rememberedBikeId.value != null) RideHealthInput.Link.DOWN else RideHealthInput.Link.NOT_PAIRED
        }
        val held = voice.heldReason.value
        val voiceState = when {
            !settingsStore.settings.value.voiceEnabled -> RideHealthInput.Voice.Off
            held != null -> RideHealthInput.Voice.Held(held.first, held.second)
            else -> RideHealthInput.Voice.Ok
        }
        val phase = when (phaseOverride) {
            OwnRidePhase.IDLE, OwnRidePhase.CONFIRMING -> RideHealthInput.Phase.IDLE
            OwnRidePhase.PREVIEW -> if (isCalculatingOverride) RideHealthInput.Phase.PREPARING else RideHealthInput.Phase.PREVIEW
            OwnRidePhase.NAVIGATING -> RideHealthInput.Phase.NAVIGATING
            OwnRidePhase.AT_STOP -> RideHealthInput.Phase.AT_STOP
            OwnRidePhase.ARRIVED, OwnRidePhase.FREE_RIDE -> RideHealthInput.Phase.NAVIGATING
        }
        val routeStatus = when {
            isCalculatingOverride -> RideHealthInput.RouteStatus.Calculating
            routeErrorOverride != null -> RideHealthInput.RouteStatus.Failed(routeErrorOverride)
            else -> RideHealthInput.RouteStatus.Ok
        }
        return RideHealthEvaluator.evaluate(
            RideHealthInput(
                phase = phase,
                position = position,
                navigationState = snapshot?.state ?: coordinator.navigationState,
                intent = coordinator.intent,
                route = routeStatus,
                link = link,
                delivery = coordinator.delivery,
                voice = voiceState,
                approaching = activeApproaching,
                estimating = estimating,
                isHot = _ui.value.isPhoneHot
            )
        )
    }

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = scope.launch {
            while (true) {
                delay(1_000L)
                val currentPhase = _ui.value.phase
                if (currentPhase == OwnRidePhase.FREE_RIDE) {
                    val fr = _ui.value.freeRide
                    if (fr != null) {
                        val stale = freeRideLastSampleMs == 0L || (clock.wallNowMs - freeRideLastSampleMs) >= 10_000L
                        _ui.value = _ui.value.copy(
                            freeRide = fr.copy(
                                elapsedSeconds = ((clock.wallNowMs - fr.startedAtMs) / 1000.0).coerceAtLeast(0.0),
                                speedMps = if (stale) null else fr.speedMps,
                                hasGpsFix = !stale
                            )
                        )
                    }
                    continue
                }
                if (currentPhase != OwnRidePhase.NAVIGATING) continue
                fixture?.tick()
                val eng = engine
                if (eng != null) {
                    val fix = lastAdmittedFix ?: location.latestFix.value
                    val snap = _ui.value.snapshot
                    val used = if (snap?.state == NavigationState.Active) snap.measurementAt else null
                    val measured = fix?.let { minOf(used ?: it.measuredAt, it.measuredAt) }
                    val ageSec = measured?.let { (clock.now - it).secondsDouble } ?: Double.POSITIVE_INFINITY
                    if (fix == null || clock.now >= fix.expiresAt) {
                        _ui.value = _ui.value.copy(speedMps = null)
                    }
                    if (ageSec >= GuidanceEstimate.STARTS_AFTER) {
                        if (!inGpsGap && ageSec.isFinite()) {
                            inGpsGap = true
                            onDiagnosticsEvent?.invoke(DiagnosticsLog.Event.GpsGap(ageSec.toInt()))
                        }
                        val knownSpeed = lastSpeedOnRoute?.first
                        val est = if (location.hasFinePermission() && knownSpeed != null) {
                            eng.estimate(clock.now, knownSpeed)
                        } else {
                            null
                        }
                        if (est != null) {
                            _ui.value.snapshot?.let { snap ->
                                handleSnapshot(snap.copy(observedAt = clock.now), estimate = est, bend = null)
                            }
                        } else {
                            eng.refresh(clock.now)?.let { refreshed ->
                                handleSnapshot(refreshed, estimate = null, bend = null)
                            }
                        }
                    } else {
                        inGpsGap = false
                        eng.refresh(clock.now)?.let { refreshed ->
                            handleSnapshot(refreshed, estimate = null, bend = null)
                        }
                    }
                    coordinator.tick()
                }
            }
        }
    }

    fun shutdown() {
        cancelPendingRoute()
        retireOperation()
        fixture?.stop()
        fixture = null
        weatherCollectJob?.cancel()
        weatherCollectJob = null
        weatherCoordinator?.end()
        tickerJob?.cancel()
        tickerJob = null
        sampleListenerId?.let { location.removeSampleListener(it) }
        fixListenerId?.let { location.removeAdmittedFixListener(it) }
        location.release(LocationOwner.RIDE_TAB)
        location.release(LocationOwner.PLANNING)
        location.release(LocationOwner.NAVIGATION)
        location.release(LocationOwner.FREE_RIDE)
        voice.shutdown()
        router.close()
        val pm = powerManager
        val listener = thermalListener as? PowerManager.OnThermalStatusChangedListener
        if (pm != null && listener != null) {
            try {
                pm.removeThermalStatusListener(listener)
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        val SPEED_LIFETIME = 10.seconds
        const val PLANNING_FIX_MAX_AGE_MS = 30_000L
    }
}
