package com.clusternav.android

import android.content.Context
import android.os.Build
import com.clusternav.android.ble.AndroidBleLink
import com.clusternav.android.ble.BikeLinkController
import com.clusternav.android.ble.HondaKeyStore
import com.clusternav.android.googlemaps.GoogleMapsBridge
import com.clusternav.android.group.GroupRideController
import com.clusternav.android.input.HandlebarCoordinator
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.navigation.OnDeviceRouter
import com.clusternav.android.navigation.OwnNavigationController
import com.clusternav.android.navigation.OwnRidePhase
import com.clusternav.android.navigation.ValhallaEngine
import com.clusternav.android.parked.AndroidParkingLocator
import com.clusternav.android.parked.ParkedBikeCoordinator
import com.clusternav.android.packs.OfflinePackStore
import com.clusternav.android.packs.OkHttpPackDownloader
import com.clusternav.android.persistence.HeldRoutes
import com.clusternav.android.persistence.IncomingInbox
import com.clusternav.android.persistence.ParkedBikeStore
import com.clusternav.android.persistence.RecoveryStore
import com.clusternav.android.persistence.RideHistoryStore
import com.clusternav.android.persistence.RidePlanStore
import com.clusternav.android.persistence.RideSettingsStore
import com.clusternav.android.persistence.RideTrackStore
import com.clusternav.android.persistence.RouteLibrary
import com.clusternav.android.persistence.SavedPlacesStore
import com.clusternav.android.places.AndroidPlaceLookup
import com.clusternav.android.places.IncomingLinkRouter
import com.clusternav.android.places.ShortLinkExpander
import com.clusternav.android.status.PhoneStatusProvider
import com.clusternav.android.ui.bike.BikeReportsStore
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.android.widgets.WidgetSnapshotStore
import com.clusternav.core.diagnostics.DiagnosticsLog
import com.clusternav.core.domain.RideClock
import com.clusternav.core.history.RideAbout
import com.clusternav.core.history.RideSummary
import com.clusternav.core.history.RideTrack
import com.clusternav.core.history.TrackPoint
import com.clusternav.core.input.RiderAction
import com.clusternav.core.protocol.GeneralStatusProfile
import com.clusternav.core.session.PhoneStatus
import com.clusternav.core.session.RideId
import com.clusternav.core.session.SessionConfiguration
import com.clusternav.core.session.SessionCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AppContainer(
    context: Context,
    val clock: RideClock = AndroidRideClock()
) {
    val appContext: Context = context.applicationContext
    val prefs = appContext.getSharedPreferences("clusternav_prefs", Context.MODE_PRIVATE)
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val diagnosticsLog = DiagnosticsLog(capacity = 500)
    val settingsStore = RideSettingsStore(appContext)
    val bikeReportsStore = BikeReportsStore(appContext.noBackupFilesDir)
    val hondaKeyStore = HondaKeyStore(appContext)
    val savedPlacesStore = SavedPlacesStore(appContext.filesDir)
    val ridePlanStore = RidePlanStore(appContext.filesDir)
    val routeLibrary = RouteLibrary(appContext.filesDir)
    val historyStore = RideHistoryStore(appContext.noBackupFilesDir)
    val trackStore = RideTrackStore(appContext.noBackupFilesDir)
    val parkedBikeStore = ParkedBikeStore(appContext.noBackupFilesDir)
    val incomingInbox = IncomingInbox(appContext.noBackupFilesDir)
    val heldRoutes = HeldRoutes(appContext.noBackupFilesDir)
    val shortLinkExpander = ShortLinkExpander()
    val handlebarCoordinator = HandlebarCoordinator(appContext, clock)

    val coordinator = SessionCoordinator(
        clock = clock,
        configuration = SessionConfiguration(
            statusProfile = if (prefs.getBoolean(AndroidBleLink.KEY_STATUS_DISABLED_BY_USER, false)) {
                null
            } else {
                GeneralStatusProfile.LEGACY_55
            }
        )
    ).apply {
        phoneStatus = PhoneStatus(phoneModel = Build.MODEL?.take(24) ?: "Android")
        onIntentChange = {
            diagnosticsLog.record(
                DiagnosticsLog.Event.Dashboard(DiagnosticsLog.DashboardSummary.from(it)),
                clock.now
            )
        }
    }
    val phoneStatusProvider = PhoneStatusProvider(appContext, clock, coordinator)
    val bikeLink: BikeLinkController = AndroidBleLink(
        context = appContext,
        scope = appScope,
        clock = clock,
        coordinator = coordinator,
        prefs = prefs,
        hondaKeyStore = hondaKeyStore,
        onRefreshPhoneStatus = { phoneStatusProvider.refresh() }
    )
    val locationSource = AndroidLocationSource(appContext, clock)
    val googleMapsBridge = GoogleMapsBridge(
        context = appContext,
        clock = clock,
        coordinator = coordinator,
        drivingSideProvider = { settingsStore.settings.value.drivingSide.resolved() },
        scope = appScope,
        locationSource = locationSource
    )
    val packDownloader = OkHttpPackDownloader(
        networkCheck = { OkHttpPackDownloader.currentNetwork(appContext) },
        context = appContext
    )
    val packStore = OfflinePackStore(
        storageDir = appContext.noBackupFilesDir,
        catalogueAddress = BuildConfig.PACK_CATALOGUE_URL.takeIf { it.isNotBlank() },
        transfers = packDownloader,
        prefsGetter = { prefs.getBoolean("packsUseMobileData", false) },
        prefsSetter = { prefs.edit().putBoolean("packsUseMobileData", it).apply() },
        networkProvider = { OkHttpPackDownloader.currentNetwork(appContext) },
        scope = appScope
    )
    val router = OnDeviceRouter(
        packs = packStore,
        engine = ValhallaEngine(appContext),
        scope = appScope
    )
    val placeLookup = AndroidPlaceLookup(appContext)
    val voiceGuide = AndroidVoiceGuide(appContext, clock)
    val parkedBikeCoordinator = ParkedBikeCoordinator(
        store = parkedBikeStore,
        locator = AndroidParkingLocator(appContext, locationSource, clock, appScope),
        clock = clock,
        autoSaveEnabled = { settingsStore.settings.value.parkedAutoSave },
        hasLocationPermission = { locationSource.hasFinePermission() },
        hasBackgroundPermission = { locationSource.hasBackgroundPermission() },
        isInBackground = { !isAppInForeground }
    )
    @Volatile
    var isAppInForeground: Boolean = true
    private var wasBikeReady = false
    val recoveryStore = RecoveryStore(
        storageDir = appContext.noBackupFilesDir,
        isEnabled = { settingsStore.settings.value.recoveryEnabled }
    )
    val groupRide = GroupRideController(appContext, clock, locationSource, voiceGuide, appScope)
    val ownNavigation = OwnNavigationController(
        context = appContext,
        clock = clock,
        location = locationSource,
        router = router,
        packs = packStore,
        coordinator = coordinator,
        bikeLink = bikeLink,
        settingsStore = settingsStore,
        recoveryStore = recoveryStore,
        voice = voiceGuide,
        scope = appScope,
        routeLibrary = routeLibrary,
        ridePlanStore = ridePlanStore
    )
    val incomingLinkRouter = IncomingLinkRouter(
        inbox = incomingInbox,
        ownNav = ownNavigation,
        expander = shortLinkExpander,
        clock = clock,
        scope = appScope
    )

    private var activeTrackPoints = mutableListOf<TrackPoint>()
    private var activeRideId: RideId? = null

    init {
        packStore.changeRoutingTiles = { change, done ->
            router.changeRoutingTiles(change, done)
        }
        packStore.start()
        savedPlacesStore.onChanged = { updateWidgetSnapshot() }
        parkedBikeStore.onChange = { updateWidgetSnapshot() }
        locationSource.addSampleListener { sample -> parkedBikeCoordinator.moved(sample) }
        appScope.launch {
            bikeLink.state.collect { linkState ->
                val ready = linkState.isReady
                if (!wasBikeReady && ready) {
                    parkedBikeCoordinator.bikeConnected()
                } else if (wasBikeReady && !ready) {
                    parkedBikeCoordinator.bikeLeft(
                        recent = locationSource.latestSample.value,
                        duringRide = ownNavigation.ui.value.phase == OwnRidePhase.NAVIGATING ||
                            ownNavigation.ui.value.phase == OwnRidePhase.FREE_RIDE
                    )
                }
                wasBikeReady = ready
            }
        }
        groupRide.onHelpChanged = { help -> coordinator.groupNeedsHelp = help }
        bikeLink.onDashboardButton = { event -> handlebarCoordinator.handleDashboardEvent(event) }
        handlebarCoordinator.onAction = { action -> performRiderAction(action) }

        ownNavigation.onRideStarted = { ctx ->
            activeRideId = ctx.id
            activeTrackPoints = mutableListOf()
            val s = settingsStore.settings.value
            if (s.rememberDestinations) {
                savedPlacesStore.recordRecent(ctx.itinerary.final.label, ctx.itinerary.final.coordinate, true)
            }
        }
        ownNavigation.onRideLocationSample = { sample ->
            if (activeRideId != null && settingsStore.settings.value.recordGpsTracks) {
                activeTrackPoints.add(
                    TrackPoint(
                        latitude = sample.coordinate.latitude,
                        longitude = sample.coordinate.longitude,
                        timestampMs = sample.timestampMs,
                        speedMps = sample.cleanSpeed,
                        altitudeMetres = sample.cleanAltitude
                    )
                )
            }
        }
        ownNavigation.onRideCompleted = { ctx, startedAtMs, metres ->
            val nowMs = clock.wallNowMs
            val elapsedSec = ((nowMs - startedAtMs) / 1000.0).coerceAtLeast(0.0)
            val s = settingsStore.settings.value
            if (s.recordRideHistory && elapsedSec >= 60.0) {
                historyStore.record(
                    RideSummary(
                        id = ctx.id,
                        title = if (s.rememberDestinations) ctx.itinerary.final.label else "Ride",
                        startedAtMs = startedAtMs,
                        lastObservedAtMs = nowMs,
                        activeSeconds = elapsedSec,
                        estimatedMetres = metres,
                        outcome = RideSummary.Outcome.COMPLETED,
                        revision = 1,
                        consentEpoch = "local",
                        about = RideAbout(
                            title = if (s.rememberDestinations) ctx.itinerary.final.label else null,
                            isFree = false,
                            inGroup = groupRide.ui.value.active
                        )
                    ),
                    nowMs = nowMs
                )
            }
            if (s.recordGpsTracks && activeTrackPoints.isNotEmpty()) {
                trackStore.save(RideTrack(ctx.id, activeTrackPoints.toList()))
            }
            activeRideId = null
            activeTrackPoints = mutableListOf()
        }
        ownNavigation.onRideEnded = {
            activeRideId = null
            activeTrackPoints = mutableListOf()
            parkedBikeCoordinator.rideEnds(locationSource.latestSample.value)
            groupRide.leaveGroup()
        }
        ownNavigation.onRideEndedKeepingGroup = {
            activeRideId = null
            activeTrackPoints = mutableListOf()
            parkedBikeCoordinator.rideEnds(locationSource.latestSample.value)
        }
        ownNavigation.onFreeRideStarted = { rideId, _, recording ->
            activeRideId = rideId
            activeTrackPoints = mutableListOf()
            if (!recording) activeRideId = null
        }
        ownNavigation.onFreeRideEnded = { rideId, startedAtMs, elapsedSec, metres, recording ->
            val nowMs = clock.wallNowMs
            val s = settingsStore.settings.value
            val savedSummary = if (recording && !s.simulationMode && s.recordRideHistory && elapsedSec >= 60.0) {
                historyStore.record(
                    RideSummary(
                        id = rideId,
                        title = "Free ride",
                        startedAtMs = startedAtMs,
                        lastObservedAtMs = nowMs,
                        activeSeconds = elapsedSec,
                        estimatedMetres = metres,
                        outcome = RideSummary.Outcome.COMPLETED,
                        revision = 1,
                        consentEpoch = "local",
                        about = RideAbout(isFree = true, inGroup = groupRide.ui.value.active)
                    ),
                    nowMs = nowMs
                )
                true
            } else {
                false
            }
            val savedTrack = if (recording && !s.simulationMode && s.recordGpsTracks && elapsedSec >= 60.0 && activeTrackPoints.isNotEmpty()) {
                trackStore.save(RideTrack(rideId, activeTrackPoints.toList()))
                true
            } else {
                false
            }
            activeRideId = null
            activeTrackPoints = mutableListOf()
            parkedBikeCoordinator.rideEnds(locationSource.latestSample.value)
            groupRide.leaveGroup()
            savedSummary || savedTrack
        }

        incomingInbox.prune(clock.wallNowMs)
        if (!settingsStore.settings.value.recoveryEnabled) {
            recoveryStore.clearAll()
            heldRoutes.clearAll()
        }
        updateWidgetSnapshot()
        diagnosticsLog.record(
            DiagnosticsLog.Event.AppLaunched(live = !settingsStore.settings.value.simulationMode),
            clock.now
        )
        bikeLink.connectRemembered(automatically = true)
    }

    fun setRecoveryEnabled(enabled: Boolean) {
        settingsStore.update { it.copy(recoveryEnabled = enabled) }
        if (!enabled) {
            recoveryStore.clearAll()
            heldRoutes.clearAll()
        }
        ownNavigation.refreshRecoveryOffer()
    }

    fun setRememberDestinations(enabled: Boolean) {
        settingsStore.update { it.copy(rememberDestinations = enabled) }
        if (!enabled) {
            savedPlacesStore.clearRecents()
            historyStore.forgetDestinationNames()
        }
    }

    fun setNavigationMode(mode: com.clusternav.core.navigation.NavigationMode) {
        when (mode) {
            com.clusternav.core.navigation.NavigationMode.GOOGLE_MAPS -> ownNavigation.stop()
            com.clusternav.core.navigation.NavigationMode.OWN_NAVIGATION -> googleMapsBridge.stop()
        }
        settingsStore.update { it.copy(navigationMode = mode) }
    }

    fun updateWidgetSnapshot() {
        val parked = parkedBikeStore.parked.value
        val places = savedPlacesStore.places.value
        WidgetSnapshotStore.write(
            context = appContext,
            parkedAtMs = parked?.savedAtMs,
            mayHaveMoved = parked?.connectedSince ?: false,
            hasHome = places.home != null,
            hasWork = places.work != null
        )
    }

    private fun performRiderAction(action: RiderAction) {
        when (action) {
            RiderAction.REPEAT_INSTRUCTION -> ownNavigation.repeatInstruction()
            RiderAction.SKIP_STOP -> ownNavigation.skipStop()
            RiderAction.ROAD_BLOCKED -> ownNavigation.blockRoadAhead(500.0)
            RiderAction.TOGGLE_VOICE -> {
                settingsStore.update { it.copy(voiceEnabled = !it.voiceEnabled) }
                ownNavigation.syncVoiceConfig()
            }
            RiderAction.RECENTRE_MAP -> ownNavigation.recenter()
            RiderAction.ZOOM_IN -> ownNavigation.nudgeZoom(-1)
            RiderAction.ZOOM_OUT -> ownNavigation.nudgeZoom(1)
            else -> action.note?.let { groupRide.sendQuickNote(it) }
        }
    }
}
