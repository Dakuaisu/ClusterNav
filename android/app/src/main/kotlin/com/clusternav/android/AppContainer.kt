package com.clusternav.android

import android.content.Context
import androidx.core.content.edit
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import com.clusternav.android.ble.AndroidBleLink
import com.clusternav.android.ble.BikeLinkController
import com.clusternav.android.ble.HondaKeyStore
import com.clusternav.android.companion.CompanionCoordinator
import com.clusternav.android.garage.GarageReminders
import com.clusternav.android.garage.GarageStore
import com.clusternav.android.garage.WorkManagerReminderScheduler
import com.clusternav.android.googlemaps.GoogleMapsBridge
import com.clusternav.android.group.GroupRideController
import com.clusternav.android.hazards.HazardPackStore
import com.clusternav.android.hazards.RoadAlertsCoordinator
import com.clusternav.android.input.HandlebarCoordinator
import com.clusternav.android.safety.CrashEmergencyStore
import com.clusternav.android.safety.CrashWatch
import com.clusternav.android.safety.SystemCrashAlarm
import com.clusternav.android.safety.SystemCrashMotion
import com.clusternav.android.safety.SystemCrashNotifications
import com.clusternav.android.vault.AndroidVaultKeyStore
import com.clusternav.android.vault.DocumentVault
import com.clusternav.android.vault.VaultExpiryReminders
import androidx.fragment.app.FragmentActivity
import java.lang.ref.WeakReference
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
import com.clusternav.android.watch.WatchCoordinator
import com.clusternav.android.watch.WatchLinkFactory
import com.clusternav.android.weather.OpenMeteoWeatherClient
import com.clusternav.android.weather.RouteWeatherCoordinator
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
    val clock: RideClock = AndroidRideClock(),
    relayHost: String = BuildConfig.RELAY_HOST
) {
    val appContext: Context = context.applicationContext
    val httpClient: okhttp3.OkHttpClient = okhttp3.OkHttpClient.Builder()
        .cookieJar(okhttp3.CookieJar.NO_COOKIES)
        .followSslRedirects(false)
        .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
        .build()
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
    val heldRoutes = HeldRoutes(
        appContext.noBackupFilesDir,
        isEnabled = { settingsStore.settings.value.recoveryEnabled }
    )
    val shortLinkExpander = ShortLinkExpander(
        client = httpClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .cookieJar(okhttp3.CookieJar.NO_COOKIES)
            .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    )
    val handlebarCoordinator = HandlebarCoordinator(appContext, clock, appScope)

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
        client = httpClient.newBuilder()
            .followRedirects(true)
            .followSslRedirects(false)
            .cookieJar(okhttp3.CookieJar.NO_COOKIES)
            .connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
            .build(),
        networkCheck = { OkHttpPackDownloader.currentNetwork(appContext) },
        context = appContext
    )
    val packStore = OfflinePackStore(
        storageDir = appContext.noBackupFilesDir,
        catalogueAddress = BuildConfig.PACK_CATALOGUE_URL.takeIf { it.isNotBlank() },
        transfers = packDownloader,
        prefsGetter = { prefs.getBoolean("packsUseMobileData", false) },
        prefsSetter = { prefs.edit { putBoolean("packsUseMobileData", it) } },
        fetchCatalogueBytes = { url -> OfflinePackStore.fetchHttpBytes(url, httpClient) },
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
    val hazardPackStore = HazardPackStore(appContext.noBackupFilesDir)
    val garageStore = GarageStore(appContext.noBackupFilesDir, prefs)
    val reminderScheduler = WorkManagerReminderScheduler(appContext, nowMs = { clock.wallNowMs })
    val garageReminders = GarageReminders(garageStore, reminderScheduler, prefs)
    var currentActivityRef: WeakReference<FragmentActivity>? = null
    val vaultExpiryReminders = VaultExpiryReminders(reminderScheduler, prefs, nowMs = { clock.wallNowMs })
    val documentVault = DocumentVault(
        storageDir = appContext.noBackupFilesDir,
        keys = AndroidVaultKeyStore(
            context = appContext,
            folder = java.io.File(appContext.noBackupFilesDir, "Vault"),
            activityProvider = { currentActivityRef?.get() }
        ),
        scope = appScope,
        reminders = vaultExpiryReminders
    )
    val roadAlerts = RoadAlertsCoordinator(
        context = appContext,
        store = hazardPackStore,
        prefs = prefs,
        clock = clock,
        scope = appScope,
        voice = voiceGuide
    )
    val routeWeather = RouteWeatherCoordinator(
        host = BuildConfig.WEATHER_HOST.takeIf { it.isNotBlank() },
        client = OpenMeteoWeatherClient.forContext(appContext, httpClient),
        clock = clock,
        scope = appScope,
        voice = voiceGuide
    )
    val companionCoordinator = CompanionCoordinator()
    val crashEmergencyStore = CrashEmergencyStore(appContext.noBackupFilesDir)
    val crashWatch = CrashWatch(
        clock = clock,
        scope = appScope,
        motion = SystemCrashMotion(appContext, clock),
        notifications = SystemCrashNotifications(
            context = appContext,
            scope = appScope,
            medicalLineProvider = {
                val d = crashEmergencyStore.details.value
                if (d.showMedicalOnLockScreen) d.medicalLine else null
            }
        ),
        alarm = SystemCrashAlarm(appContext),
        prefs = prefs,
        sendHelp = {
            val rider = groupRide.currentRiderId ?: return@CrashWatch null
            if (groupRide.say(com.clusternav.core.input.GroupQuickNote.HELP, forRider = rider)) rider else null
        },
        sendAllGood = { rider ->
            groupRide.say(com.clusternav.core.input.GroupQuickNote.ALL_GOOD, forRider = rider)
        },
        wakeLock = com.clusternav.android.safety.SystemCrashWakeLock(appContext)
    )
    val watchLink = WatchLinkFactory.create(appContext)
    val watchCoordinator = WatchCoordinator(
        companion = companionCoordinator,
        clock = clock,
        currentIncident = { crashWatch.incident.value },
        acknowledgeCrash = { crashWatch.okay(it) },
        link = watchLink
    )
    val parkedBikeCoordinator = ParkedBikeCoordinator(
        store = parkedBikeStore,
        locator = AndroidParkingLocator(appContext, locationSource, clock, appScope),
        clock = clock,
        autoSaveEnabled = { settingsStore.settings.value.parkedAutoSave },
        hasLocationPermission = { locationSource.hasFinePermission() },
        hasBackgroundPermission = { locationSource.hasBackgroundPermission() },
        isInBackground = { !isAppInForeground },
        backgroundSaveEnabled = { settingsStore.settings.value.parkedBackgroundSave }
    )
    private val _isAppInForeground = kotlinx.coroutines.flow.MutableStateFlow(false)
    val isAppInForegroundFlow: kotlinx.coroutines.flow.StateFlow<Boolean> = _isAppInForeground
    var isAppInForeground: Boolean
        get() = _isAppInForeground.value
        set(value) { _isAppInForeground.value = value }
    private var wasBikeReady = false
    val recoveryStore = RecoveryStore(
        storageDir = appContext.noBackupFilesDir,
        isEnabled = { settingsStore.settings.value.recoveryEnabled }
    )
    val groupRide = GroupRideController(
        appContext,
        clock,
        locationSource,
        voiceGuide,
        appScope,
        relayHost = relayHost,
        savesEnergy = { settingsStore.settings.value.energySaving },
        httpClient = httpClient
    )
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
        ridePlanStore = ridePlanStore,
        heldRoutes = heldRoutes,
        incomingInbox = incomingInbox
    )
    val incomingLinkRouter = IncomingLinkRouter(
        inbox = incomingInbox,
        ownNav = ownNavigation,
        expander = shortLinkExpander,
        clock = clock,
        scope = appScope,
        isOtherModeActive = { googleMapsBridge.isRunning.value }
    )

    private var activeRideId: RideId? = null
    private var activeRideArrived = false
    private var activeRideStartedAtMs = 0L
    private var activeRideSimulated = false

    init {
        ownNavigation.isOtherModeActive = { googleMapsBridge.isRunning.value }
        googleMapsBridge.isOtherModeActive = {
            ownNavigation.ui.value.phase in setOf(
                OwnRidePhase.NAVIGATING,
                OwnRidePhase.FREE_RIDE,
                OwnRidePhase.AT_STOP,
                OwnRidePhase.ARRIVED
            )
        }
        locationSource.parkedBackgroundAllowed = { settingsStore.settings.value.parkedBackgroundSave }
        trackStore.closeAbandonedDrafts()
        packStore.changeRoutingTiles = { change, done ->
            router.changeRoutingTiles(change, done)
        }
        packStore.onRoutingInstalled = {
            router.warmUp()
        }
        packStore.start()
        recoveryStore.onDiscard = { heldRoutes.clearAll() }
        garageStore.onChange = { garageReminders.refreshDates(clock.wallNowMs) }
        savedPlacesStore.onChanged = { updateWidgetSnapshot() }
        parkedBikeStore.onChange = { updateWidgetSnapshot() }
        bikeLink.onBikeForgotten = { bikeId ->
            bikeReportsStore.delete(bikeId)
            garageStore.forgetDashboard(bikeId)
        }
        bikeLink.onWriteEvent = { event ->
            diagnosticsLog.record(
                DiagnosticsLog.Event.Write(DiagnosticsLog.WriteSummary.from(event)),
                clock.now
            )
        }
        bikeLink.onWriteAnswered = { ms ->
            diagnosticsLog.recordWrite(ms, clock.now)
        }
        ownNavigation.onDiagnosticsEvent = { event ->
            diagnosticsLog.record(event, clock.now)
        }
        googleMapsBridge.onDiagnosticsEvent = { event ->
            diagnosticsLog.record(event, clock.now)
        }
        groupRide.onDiagnosticsEvent = { event ->
            diagnosticsLog.record(event, clock.now)
        }
        groupRide.ownStopsProvider = {
            val state = ownNavigation.ui.value
            val remaining = if (state.phase == OwnRidePhase.AT_STOP) state.stops.drop(1) else state.stops
            remaining.map {
                com.clusternav.core.group.GroupArrivalWatch.Place(
                    it.coordinate,
                    it.label.ifBlank { "a stop" }
                )
            }
        }
        groupRide.setAnnouncesArrivals(settingsStore.settings.value.groupAnnouncesArrivals)
        routeWeather.namePlace = { coord -> placeLookup.reverse(coord) }
        routeWeather.skipsSpokenHazards = {
            val s = settingsStore.settings.value
            !s.voiceEnabled || s.voiceStyle == com.clusternav.core.guidance.VoiceStyle.ESSENTIAL
        }
        ownNavigation.attachWeather(routeWeather)
        ownNavigation.onRoadAlertsStop = { roadAlerts.stop() }
        crashWatch.onChange = {
            syncCompanionFeed()
            try {
                com.clusternav.android.service.RideForegroundService.updateRideNotification(appContext)
            } catch (_: Exception) {
            }
        }
        appScope.launch {
            ownNavigation.ui.collect { state ->
                val live = !state.isSimulating &&
                    (state.phase == OwnRidePhase.NAVIGATING || state.phase == OwnRidePhase.FREE_RIDE)
                crashWatch.setRideActive(live)
                if (live) {
                    garageReminders.beginRide()
                } else {
                    garageStore.flush()
                    garageReminders.endRide(clock.wallNowMs)
                }
                syncCompanionFeed()
            }
        }
        appScope.launch {
            groupRide.ui.collect { syncCompanionFeed() }
        }
        appScope.launch {
            routeWeather.state.collect { syncCompanionFeed() }
        }
        locationSource.addAdmittedFixListener { fix ->
            val state = ownNavigation.ui.value
            val live = !state.isSimulating &&
                (state.phase == OwnRidePhase.NAVIGATING || state.phase == OwnRidePhase.FREE_RIDE)
            if (live) {
                val connectedDash = bikeLink.connectedBike.value?.id?.takeIf { bikeLink.state.value.isReady }
                garageStore.add(
                    com.clusternav.core.guidance.LocationFix(
                        coordinate = fix.sample.coordinate,
                        horizontalAccuracy = fix.sample.horizontalAccuracy,
                        observedAt = fix.measuredAt
                    ),
                    clock.wallNowMs,
                    connectedBikeId = connectedDash
                )
                crashWatch.receive(fix)
                roadAlerts.moved(
                    sample = fix.sample,
                    route = if (state.phase == OwnRidePhase.NAVIGATING) ownNavigation.currentRouteProgress() else null
                )
            } else {
                roadAlerts.stop()
            }
        }
        registerNetworkDiagnostics()
        locationSource.addSampleListener { sample -> parkedBikeCoordinator.moved(sample) }
        appScope.launch {
            bikeLink.state.collect { linkState ->
                diagnosticsLog.record(
                    DiagnosticsLog.Event.Link(DiagnosticsLog.LinkSummary.from(linkState)),
                    clock.now
                )
                if (linkState is com.clusternav.core.domain.BikeLinkState.Unavailable &&
                    linkState.reason == com.clusternav.core.domain.BluetoothUnavailableReason.UNAUTHORIZED
                ) {
                    diagnosticsLog.record(
                        DiagnosticsLog.Event.Permission(DiagnosticsLog.PermissionSummary.BLUETOOTH_DENIED),
                        clock.now
                    )
                }
                val ready = linkState.isReady
                if (!wasBikeReady && ready) {
                    parkedBikeCoordinator.bikeConnected()
                } else if (wasBikeReady && !ready) {
                    handlebarCoordinator.linkLost()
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
        groupRide.routeProgressProvider = { ownNavigation.currentRouteProgress() }
        bikeLink.onDashboardButton = { event -> handlebarCoordinator.handleDashboardEvent(event) }
        handlebarCoordinator.isOnRide = {
            ownNavigation.ui.value.phase == OwnRidePhase.NAVIGATING ||
                ownNavigation.ui.value.phase == OwnRidePhase.FREE_RIDE
        }
        handlebarCoordinator.onAction = { action -> performRiderAction(action) }

        ownNavigation.onRideStarted = { ctx ->
            val s = settingsStore.settings.value
            activeRideSimulated = ownNavigation.ui.value.isSimulating
            if (!activeRideSimulated) {
                val nowMs = clock.wallNowMs
                activeRideId = ctx.id
                activeRideArrived = false
                activeRideStartedAtMs = nowMs
                val title = if (s.rememberDestinations) ctx.itinerary.final.label else "Ride"
                val about = RideAbout(
                    title = if (s.rememberDestinations) ctx.itinerary.final.label else null,
                    isFree = false,
                    inGroup = groupRide.ui.value.active
                )
                if (s.rememberDestinations) {
                    savedPlacesStore.recordRecent(ctx.itinerary.final.label, ctx.itinerary.final.coordinate, true)
                }
                if (s.recordRideHistory) {
                    historyStore.begin(ctx.id, startedAtMs = nowMs, nowMs = nowMs, title = title, about = about)
                }
                if (s.recordGpsTracks) {
                    trackStore.begin(ctx.id, startedAtMs = nowMs, about = about)
                }
            } else {
                activeRideId = null
            }
        }
        ownNavigation.onRideAdmittedFix = { admitted ->
            val rideId = activeRideId
            if (rideId != null && !activeRideSimulated) {
                val nowMs = clock.wallNowMs
                if (settingsStore.settings.value.recordRideHistory) {
                    historyStore.add(rideId, admitted.fix, nowMs)
                }
            }
        }
        ownNavigation.onRideLocationSample = { sample ->
            val rideId = activeRideId
            if (rideId != null && !activeRideSimulated && settingsStore.settings.value.recordGpsTracks) {
                trackStore.add(
                    rideId,
                    TrackPoint(
                        latitude = sample.coordinate.latitude,
                        longitude = sample.coordinate.longitude,
                        timestampMs = sample.timestampMs,
                        speedMps = sample.cleanSpeed,
                        altitudeMetres = sample.cleanAltitude
                    ),
                    nowMs = clock.wallNowMs
                )
            }
        }
        ownNavigation.onRideArrived = { ctx ->
            if (activeRideId == ctx.id) activeRideArrived = true
        }
        ownNavigation.onRideResumed = { ctx, startedAtMs ->
            val s = settingsStore.settings.value
            activeRideSimulated = ownNavigation.ui.value.isSimulating
            if (!activeRideSimulated) {
                activeRideId = ctx.id
                activeRideArrived = false
                activeRideStartedAtMs = startedAtMs
                val title = if (s.rememberDestinations) ctx.itinerary.final.label else "Ride"
                val about = RideAbout(
                    title = if (s.rememberDestinations) ctx.itinerary.final.label else null,
                    isFree = false,
                    inGroup = groupRide.ui.value.active
                )
                if (s.recordRideHistory) {
                    historyStore.resume(ctx.id, startedAtMs, 0.0, 0.0, clock.wallNowMs, title = title, about = about)
                }
                if (s.recordGpsTracks) {
                    if (trackStore.load(ctx.id) != null) {
                        trackStore.resume(ctx.id)
                    } else {
                        trackStore.begin(ctx.id, startedAtMs = startedAtMs, about = about)
                    }
                }
            } else {
                activeRideId = null
            }
        }
        ownNavigation.onRideCompleted = { ctx, startedAtMs, _ ->
            if (!activeRideSimulated) {
                val nowMs = clock.wallNowMs
                val start = if (activeRideStartedAtMs > 0L) activeRideStartedAtMs else startedAtMs
                val elapsedSec = ((nowMs - start) / 1000.0).coerceAtLeast(0.0)
                val outcome = if (activeRideArrived) {
                    RideSummary.Outcome.COMPLETED
                } else {
                    RideSummary.Outcome.ENDED_BY_RIDER
                }
                if (elapsedSec >= 60.0) {
                    val s = settingsStore.settings.value
                    if (s.recordRideHistory) historyStore.finish(ctx.id, outcome, nowMs) else historyStore.discardActive(ctx.id)
                    if (s.recordGpsTracks) trackStore.finish(ctx.id, endedAtMs = nowMs, complete = true) else trackStore.delete(ctx.id)
                } else {
                    historyStore.discardActive(ctx.id)
                    trackStore.delete(ctx.id)
                }
            }
            activeRideId = null
            activeRideArrived = false
            activeRideStartedAtMs = 0L
            activeRideSimulated = false
        }
        ownNavigation.onRideEnded = {
            activeRideId?.let { id ->
                historyStore.discardActive(id)
                trackStore.finish(id, endedAtMs = clock.wallNowMs, complete = false)
            }
            activeRideId = null
            activeRideArrived = false
            activeRideStartedAtMs = 0L
            activeRideSimulated = false
            parkedBikeCoordinator.rideEnds(locationSource.latestSample.value)
            groupRide.leaveGroup()
        }
        ownNavigation.onRideEndedKeepingGroup = {
            activeRideId?.let { id ->
                historyStore.discardActive(id)
                trackStore.finish(id, endedAtMs = clock.wallNowMs, complete = false)
            }
            activeRideId = null
            activeRideArrived = false
            activeRideStartedAtMs = 0L
            activeRideSimulated = false
            parkedBikeCoordinator.rideEnds(locationSource.latestSample.value)
        }
        ownNavigation.onFreeRideStarted = { rideId, startedAtMs, recording ->
            val s = settingsStore.settings.value
            activeRideSimulated = ownNavigation.ui.value.isSimulating
            if (recording && !activeRideSimulated) {
                activeRideId = rideId
                activeRideArrived = false
                activeRideStartedAtMs = startedAtMs
                val about = RideAbout(isFree = true, inGroup = groupRide.ui.value.active)
                if (s.recordRideHistory) {
                    historyStore.begin(rideId, startedAtMs = startedAtMs, nowMs = startedAtMs, title = "Free ride", about = about)
                }
                if (s.recordGpsTracks) {
                    trackStore.begin(rideId, startedAtMs = startedAtMs, about = about)
                }
            } else {
                activeRideId = null
            }
        }
        ownNavigation.onFreeRideEnded = { rideId, startedAtMs, elapsedSec, _, recording ->
            val nowMs = clock.wallNowMs
            val s = settingsStore.settings.value
            var savedAny = false
            if (recording && !activeRideSimulated && elapsedSec >= 60.0) {
                if (s.recordRideHistory) {
                    val sum = historyStore.finish(rideId, RideSummary.Outcome.COMPLETED, nowMs)
                    if (sum != null) savedAny = true
                }
                if (s.recordGpsTracks) {
                    trackStore.finish(rideId, endedAtMs = nowMs, complete = true)
                    if (trackStore.tracks.value.any { it.rideId == rideId }) savedAny = true
                }
            } else {
                historyStore.discardActive(rideId)
                trackStore.delete(rideId)
            }
            activeRideId = null
            activeRideArrived = false
            activeRideStartedAtMs = 0L
            activeRideSimulated = false
            parkedBikeCoordinator.rideEnds(locationSource.latestSample.value)
            groupRide.leaveGroup()
            savedAny
        }

        incomingInbox.prune(clock.wallNowMs)
        if (!settingsStore.settings.value.recoveryEnabled) {
            recoveryStore.clearAll()
            heldRoutes.clearAll()
        }
        if (!settingsStore.settings.value.rememberDestinations) {
            savedPlacesStore.clearRecents()
            historyStore.forgetDestinationNames()
            trackStore.forgetDestinationNames()
        }
        updateWidgetSnapshot()
        diagnosticsLog.record(
            DiagnosticsLog.Event.AppLaunched(live = !settingsStore.settings.value.simulationMode),
            clock.now
        )
        watchLink.start()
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
            trackStore.forgetDestinationNames()
        }
    }

    fun setRecordRideHistory(enabled: Boolean) {
        settingsStore.update { it.copy(recordRideHistory = enabled) }
        if (!enabled) historyStore.discardCurrentRecording()
    }

    fun setRecordGpsTracks(enabled: Boolean) {
        settingsStore.update { it.copy(recordGpsTracks = enabled) }
        if (!enabled) trackStore.discardActive()
    }

    fun diagnosticsLockReason(): String? {
        val ownUi = ownNavigation.ui.value
        val gmRunning = googleMapsBridge.isRunning.value
        val gmState = googleMapsBridge.state.value.state
        return when {
            ownUi.isCalculating -> "Wait for route calculation to finish."
            ownUi.phase == OwnRidePhase.PREVIEW -> "Finish or cancel route preview to send bench commands."
            ownUi.phase == OwnRidePhase.NAVIGATING -> "End the active ride to send bench commands."
            ownUi.phase == OwnRidePhase.AT_STOP -> "End the active ride to send bench commands."
            ownUi.phase == OwnRidePhase.FREE_RIDE -> "End Just ride to send bench commands."
            gmRunning && gmState == com.clusternav.core.domain.NavigationState.Active -> "Stop Google Maps navigation to send bench commands."
            coordinator.session != null -> "End the active ride to send bench commands."
            else -> null
        }
    }

    private fun registerNetworkDiagnostics() {
        try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            val initiallyOnline = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            diagnosticsLog.record(DiagnosticsLog.Event.Network(initiallyOnline), clock.now)
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    diagnosticsLog.record(DiagnosticsLog.Event.Network(true), clock.now)
                }

                override fun onLost(network: Network) {
                    diagnosticsLog.record(DiagnosticsLog.Event.Network(false), clock.now)
                }
            })
        } catch (_: Exception) {
        }
    }

    fun setNavigationMode(mode: com.clusternav.core.navigation.NavigationMode) {
        when (mode) {
            com.clusternav.core.navigation.NavigationMode.GOOGLE_MAPS -> ownNavigation.stop()
            com.clusternav.core.navigation.NavigationMode.OWN_NAVIGATION -> {
                googleMapsBridge.stop()
                com.clusternav.android.service.RideForegroundService.stop(appContext)
            }
        }
        settingsStore.update { it.copy(navigationMode = mode) }
    }

    fun syncCompanionFeed() {
        val own = ownNavigation.ui.value
        val simulating = own.isSimulating
        val activeSession = if (simulating) null else coordinator.session
        val snap = if (simulating) null else own.snapshot
        val gen = if (simulating) com.clusternav.core.domain.RouteGeneration(0) else coordinator.generation
        val calls = groupRide.ui.value.riders
            .filter { it.needsHelp }
            .map { com.clusternav.core.companion.CompanionCall(it.id, "${it.name}: needs help") }
        val hazards = if (simulating) {
            emptyList()
        } else {
            val forecasts = routeWeather.state.value.forecasts
            val startTemp = forecasts.firstOrNull()?.conditions?.temperatureCelsius
            forecasts.flatMap {
                com.clusternav.core.weather.WeatherHazard.at(it.conditions, startTemp)
            }.distinct()
        }
        companionCoordinator.update(
            session = activeSession,
            generation = gen,
            snapshot = snap,
            now = clock.now,
            eligible = if (simulating) false else own.directionEligible,
            bend = if (simulating) null else own.sharpBend,
            calls = calls,
            weather = hazards,
            crash = crashWatch.companionAlert
        )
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
            RiderAction.SKIP_STOP -> {
                if (ownNavigation.skipStop()) {
                    voiceGuide.speakLine("Skipping stop.", "Saltando parada.")
                }
            }
            RiderAction.ROAD_BLOCKED -> ownNavigation.blockRoadAhead(500.0)
            RiderAction.TOGGLE_VOICE -> {
                val nowOn = !settingsStore.settings.value.voiceEnabled
                settingsStore.update { it.copy(voiceEnabled = nowOn) }
                ownNavigation.syncVoiceConfig()
                if (nowOn) voiceGuide.speakLine("Voice guidance on.", "Voz activada.")
            }
            RiderAction.RECENTRE_MAP -> {
                ownNavigation.recenter()
                voiceGuide.speakLine("Map centred.", "Mapa centrado.")
            }
            RiderAction.ZOOM_IN -> {
                ownNavigation.nudgeZoom(-1)
                voiceGuide.speakLine("Zoomed in.", "Acercado.")
            }
            RiderAction.ZOOM_OUT -> {
                ownNavigation.nudgeZoom(1)
                voiceGuide.speakLine("Zoomed out.", "Alejado.")
            }
            else -> action.note?.let { note ->
                if (groupRide.sendQuickNote(note)) {
                    voiceGuide.speakLine("Message sent to group.", "Mensaje enviado al grupo.")
                }
            }
        }
    }
}
