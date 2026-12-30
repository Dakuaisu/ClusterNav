package com.clusternav.android

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.TwoWheeler
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.clusternav.android.persistence.IncomingItem
import com.clusternav.android.persistence.SavedRoute
import com.clusternav.android.ui.bike.BikeScreen
import com.clusternav.android.ui.bike.BikeSetupScreen
import com.clusternav.android.ui.bike.DashboardReportScreen
import com.clusternav.android.ui.bike.ParkedBikeSection
import com.clusternav.android.ui.diagnostics.BluetoothConsoleScreen
import com.clusternav.android.ui.diagnostics.DiagnosticsScreen
import com.clusternav.android.ui.diagnostics.ManualChecklistScreen
import com.clusternav.android.ui.googlemaps.NotificationAccessConsentScreen
import com.clusternav.android.ui.group.GroupSheet
import com.clusternav.android.ui.history.HistoryScreen
import com.clusternav.android.ui.onboarding.OnboardingScreen
import com.clusternav.android.ui.ride.FreeRideScreen
import com.clusternav.android.ui.ride.RideScreen
import com.clusternav.android.ui.ride.RouteRehearsalScreen
import com.clusternav.android.ui.settings.HandlebarButtonsScreen
import com.clusternav.android.ui.settings.LicenceScreen
import com.clusternav.android.ui.settings.MapCreditsScreen
import com.clusternav.android.ui.settings.OfflineMapsScreen
import com.clusternav.android.ui.settings.RideSettingsScreen
import com.clusternav.android.ui.settings.VoicePickerScreen
import com.clusternav.android.ui.theme.RideTheme
import com.clusternav.core.destinations.MapLinkParser
import com.clusternav.core.destinations.MapLinkResult
import com.clusternav.core.group.GroupLink
import com.clusternav.core.history.RideAbout
import com.clusternav.core.history.RideSummary
import com.clusternav.core.routing.GPXExport
import com.clusternav.core.routing.GPXFile
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.RideDestination
import com.clusternav.core.session.RideId
import kotlinx.coroutines.launch

private enum class MainTab(val label: String) {
    RIDE("Ride"),
    HISTORY("History"),
    BIKE("Bike"),
    DIAGNOSTICS("Diagnostics")
}

private enum class SubScreen {
    NONE,
    BIKE_CHECK,
    UNSUPPORTED_REPORT,
    BT_CONSOLE,
    MANUAL_CHECKLIST,
    OFFLINE_MAPS,
    SETTINGS,
    VOICE_PICKER,
    LICENCES,
    MAP_CREDITS,
    REHEARSAL,
    FREE_RIDE,
    HANDLEBAR_BUTTONS,
    NOTIFICATION_CONSENT
}

class MainActivity : ComponentActivity() {
    private val container: AppContainer
        get() = (application as ClusterNavApplication).container

    private var requestedTab: MainTab? = null
    private var requestedSub: SubScreen? = null
    private var requestedGroupSheet = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingIntent(intent)
        setContent {
            RideTheme {
                AppShell(
                    container = container,
                    initialTab = requestedTab ?: MainTab.RIDE,
                    initialSub = requestedSub ?: SubScreen.NONE,
                    openGroupOnLaunch = requestedGroupSheet
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        container.isAppInForeground = true
        container.bikeLink.connectRemembered(automatically = true)
    }

    override fun onStop() {
        container.isAppInForeground = false
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (container.handlebarCoordinator.handleKeyEvent(event)) return true
        return super.dispatchKeyEvent(event)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        intent ?: return
        val action = intent.action ?: return
        when (action) {
            "com.clusternav.android.SHORTCUT_HOME" -> {
                container.savedPlacesStore.places.value.home?.let { home ->
                    container.ownNavigation.planTo(
                        RideDestination(coordinate = home.coordinate, label = home.label, provenance = DestinationProvenance.SAVED)
                    )
                }
                requestedTab = MainTab.RIDE
            }
            "com.clusternav.android.SHORTCUT_WORK" -> {
                container.savedPlacesStore.places.value.work?.let { work ->
                    container.ownNavigation.planTo(
                        RideDestination(coordinate = work.coordinate, label = work.label, provenance = DestinationProvenance.SAVED)
                    )
                }
                requestedTab = MainTab.RIDE
            }
            "com.clusternav.android.SHORTCUT_FREE_RIDE" -> requestedSub = SubScreen.FREE_RIDE
            "com.clusternav.android.SHORTCUT_PARKED_BIKE" -> requestedTab = MainTab.BIKE
            Intent.ACTION_SEND -> {
                val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
                consumeSharedText(text)
            }
            Intent.ACTION_VIEW -> {
                val data = intent.data ?: return
                if (intent.type == "application/gpx+xml" || data.toString().endsWith(".gpx", ignoreCase = true)) {
                    lifecycleScope.launch {
                        try {
                            val bytes = contentResolver.openInputStream(data)?.use { it.readBytes() } ?: return@launch
                            val plan = GPXExport.readPlan(bytes)
                            if (plan != null) {
                                container.ridePlanStore.addImported(plan)
                                return@launch
                            }
                            val gpx = GPXFile.parse(bytes)
                            container.routeLibrary.add(
                                SavedRoute(
                                    name = gpx.name ?: "Imported route",
                                    points = gpx.points,
                                    gaps = gpx.gaps,
                                    waypoints = gpx.waypoints,
                                    distanceMetres = gpx.distanceMetres,
                                    createdAtMs = container.clock.wallNowMs
                                )
                            )
                        } catch (_: Exception) {
                        }
                    }
                } else {
                    consumeSharedText(data.toString())
                }
            }
        }
    }

    private fun consumeSharedText(raw: String) {
        if (!container.settingsStore.settings.value.onboardingDone) return
        val bounded = MapLinkParser.boundedShareText(raw)
        val group = GroupLink.parse(bounded, BuildConfig.RELAY_HOST.takeIf { it.isNotBlank() })
        if (group != null && container.groupRide.isAvailable) {
            container.groupRide.openInvite(group)
            requestedGroupSheet = true
            return
        }
        when (val parsed = MapLinkParser.parse(bounded)) {
            is MapLinkResult.Place -> {
                val label = parsed.name ?: "%.5f, %.5f".format(parsed.coordinate.latitude, parsed.coordinate.longitude)
                val item = IncomingItem(
                    text = bounded,
                    receivedAtMs = container.clock.wallNowMs,
                    coordinate = parsed.coordinate,
                    label = label
                )
                container.incomingInbox.add(item, container.clock.wallNowMs)
                container.ownNavigation.planTo(
                    RideDestination(coordinate = parsed.coordinate, label = label, provenance = DestinationProvenance.SHARED)
                )
                requestedTab = MainTab.RIDE
            }
            is MapLinkResult.NeedsExpansion -> {
                lifecycleScope.launch {
                    val expanded = container.shortLinkExpander.expand(parsed.url) ?: return@launch
                    val res = MapLinkParser.parse(expanded)
                    if (res is MapLinkResult.Place) {
                        val label = res.name ?: "%.5f, %.5f".format(res.coordinate.latitude, res.coordinate.longitude)
                        container.ownNavigation.planTo(
                            RideDestination(coordinate = res.coordinate, label = label, provenance = DestinationProvenance.SHARED)
                        )
                    }
                }
            }
            null -> Unit
        }
    }
}

@Composable
private fun AppShell(
    container: AppContainer,
    initialTab: MainTab,
    initialSub: SubScreen,
    openGroupOnLaunch: Boolean
) {
    val settings by container.settingsStore.settings.collectAsState()
    val groupState by container.groupRide.ui.collectAsState()
    var tab by remember { mutableStateOf(initialTab) }
    var sub by remember { mutableStateOf(initialSub) }
    var showGroupSheet by remember { mutableStateOf(openGroupOnLaunch) }

    if (!settings.onboardingDone) {
        var finishOnboarding by remember { mutableStateOf<(() -> Unit)?>(null) }
        val onboardingLocationLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) {
            container.ownNavigation.onLocationPermissionChanged()
            finishOnboarding?.invoke()
            finishOnboarding = null
        }
        OnboardingScreen(
            onFinished = { container.settingsStore.update { it.copy(onboardingDone = true) } },
            onRequestLocationPermissions = { done ->
                if (container.locationSource.hasFinePermission()) {
                    done()
                } else {
                    finishOnboarding = done
                    onboardingLocationLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                        )
                    )
                }
            }
        )
        return
    }

    when (sub) {
        SubScreen.BIKE_CHECK -> {
            BikeSetupScreen(
                bikeLink = container.bikeLink,
                coordinator = container.coordinator,
                reportsStore = container.bikeReportsStore,
                onBack = { sub = SubScreen.NONE }
            )
            return
        }
        SubScreen.UNSUPPORTED_REPORT -> {
            DashboardReportScreen(onBack = { sub = SubScreen.NONE })
            return
        }
        SubScreen.BT_CONSOLE -> {
            BluetoothConsoleScreen(
                bikeLink = container.bikeLink,
                coordinator = container.coordinator,
                onBack = { sub = SubScreen.NONE }
            )
            return
        }
        SubScreen.MANUAL_CHECKLIST -> {
            ManualChecklistScreen(
                bikeLink = container.bikeLink,
                coordinator = container.coordinator,
                onBack = { sub = SubScreen.NONE }
            )
            return
        }
        SubScreen.OFFLINE_MAPS -> {
            OfflineMapsScreen(
                store = container.packStore,
                onBack = { sub = SubScreen.NONE }
            )
            return
        }
        SubScreen.SETTINGS -> {
            RideSettingsScreen(
                settingsStore = container.settingsStore,
                diagnosticsLog = container.diagnosticsLog,
                onSettingsChanged = { container.ownNavigation.syncVoiceConfig() },
                onOpenOfflineMaps = { sub = SubScreen.OFFLINE_MAPS },
                onOpenVoicePicker = { sub = SubScreen.VOICE_PICKER },
                onOpenCredits = { sub = SubScreen.MAP_CREDITS },
                onOpenLicences = { sub = SubScreen.LICENCES },
                onOpenHandlebarButtons = { sub = SubScreen.HANDLEBAR_BUTTONS },
                onSetRecoveryEnabled = { container.setRecoveryEnabled(it) },
                onSetRememberDestinations = { container.setRememberDestinations(it) },
                onBack = { sub = SubScreen.NONE }
            )
            return
        }
        SubScreen.VOICE_PICKER -> {
            VoicePickerScreen(
                voice = container.voiceGuide,
                settingsStore = container.settingsStore,
                onBack = { sub = SubScreen.SETTINGS }
            )
            return
        }
        SubScreen.LICENCES -> {
            LicenceScreen(onBack = { sub = SubScreen.SETTINGS })
            return
        }
        SubScreen.MAP_CREDITS -> {
            MapCreditsScreen(onBack = { sub = SubScreen.NONE })
            return
        }
        SubScreen.REHEARSAL -> {
            RouteRehearsalScreen(
                steps = container.ownNavigation.rehearsalSteps(),
                voiceStyle = settings.voiceStyle,
                language = container.voiceGuide.currentLanguage,
                onHearCue = { container.voiceGuide.preview(it) },
                onBack = { sub = SubScreen.NONE }
            )
            return
        }
        SubScreen.FREE_RIDE -> {
            FreeRideScreen(
                location = container.locationSource,
                clock = container.clock,
                recordByDefault = settings.recordRideHistory,
                onFinish = { record, startedAtMs, elapsedSec, metres ->
                    if (record && elapsedSec >= 60.0) {
                        container.historyStore.record(
                            RideSummary(
                                id = RideId(),
                                title = "Free ride",
                                startedAtMs = startedAtMs,
                                lastObservedAtMs = container.clock.wallNowMs,
                                activeSeconds = elapsedSec,
                                estimatedMetres = metres,
                                outcome = RideSummary.Outcome.ENDED_BY_RIDER,
                                revision = 1,
                                consentEpoch = "local",
                                about = RideAbout(isFree = true, inGroup = groupState.active)
                            ),
                            nowMs = container.clock.wallNowMs
                        )
                    }
                    container.groupRide.leaveGroup()
                    sub = SubScreen.NONE
                },
                onBack = { sub = SubScreen.NONE }
            )
            return
        }
        SubScreen.HANDLEBAR_BUTTONS -> {
            HandlebarButtonsScreen(
                coordinator = container.handlebarCoordinator,
                includeDashboardButtons = true,
                onBack = { sub = SubScreen.SETTINGS }
            )
            return
        }
        SubScreen.NOTIFICATION_CONSENT -> {
            NotificationAccessConsentScreen(
                onAgreeAndOpenSettings = {
                    container.settingsStore.update { it.copy(notificationConsentAccepted = true) }
                    sub = SubScreen.NONE
                    container.appContext.startActivity(
                        Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                },
                onDecline = { sub = SubScreen.NONE }
            )
            return
        }
        SubScreen.NONE -> Unit
    }

    if (tab == MainTab.DIAGNOSTICS && !settings.showDiagnosticsTab) {
        tab = MainTab.RIDE
    }

    val friendMarkers = remember(groupState.riders, groupState.meet) {
        buildList {
            groupState.riders.forEach { rider ->
                rider.position?.at?.let { coord ->
                    add(com.clusternav.android.map.MapPin("rider-${rider.id}", coord, rider.name, "friend"))
                }
            }
            groupState.meet?.at?.let { coord ->
                add(com.clusternav.android.map.MapPin("meet", coord, "Meet", "meet"))
            }
        }
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == MainTab.RIDE,
                    onClick = { tab = MainTab.RIDE },
                    icon = { Icon(Icons.Rounded.Navigation, contentDescription = null) },
                    label = { Text(MainTab.RIDE.label) }
                )
                NavigationBarItem(
                    selected = tab == MainTab.HISTORY,
                    onClick = { tab = MainTab.HISTORY },
                    icon = { Icon(Icons.Rounded.History, contentDescription = null) },
                    label = { Text(MainTab.HISTORY.label) }
                )
                NavigationBarItem(
                    selected = tab == MainTab.BIKE,
                    onClick = { tab = MainTab.BIKE },
                    icon = { Icon(Icons.Rounded.TwoWheeler, contentDescription = null) },
                    label = { Text(MainTab.BIKE.label) }
                )
                if (settings.showDiagnosticsTab) {
                    NavigationBarItem(
                        selected = tab == MainTab.DIAGNOSTICS,
                        onClick = { tab = MainTab.DIAGNOSTICS },
                        icon = { Icon(Icons.Rounded.Build, contentDescription = null) },
                        label = { Text(MainTab.DIAGNOSTICS.label) }
                    )
                }
            }
        }
    ) { padding ->
        Box(modifier = Modifier.padding(padding)) {
            when (tab) {
                MainTab.RIDE -> RideScreen(
                    settingsStore = container.settingsStore,
                    ownNav = container.ownNavigation,
                    googleMapsBridge = container.googleMapsBridge,
                    packStore = container.packStore,
                    placeLookup = container.placeLookup,
                    bikeLink = container.bikeLink,
                    onOpenOfflineMaps = { sub = SubScreen.OFFLINE_MAPS },
                    onOpenSettings = { sub = SubScreen.SETTINGS },
                    onOpenRehearsal = { sub = SubScreen.REHEARSAL },
                    onOpenCredits = { sub = SubScreen.MAP_CREDITS },
                    onOpenBikeTab = { tab = MainTab.BIKE },
                    onOpenNotificationConsent = { sub = SubScreen.NOTIFICATION_CONSENT },
                    onOpenFreeRide = { sub = SubScreen.FREE_RIDE },
                    onOpenGroupSheet = { showGroupSheet = true },
                    onSelectMode = { mode -> container.setNavigationMode(mode) },
                    savedPlacesStore = container.savedPlacesStore,
                    groupFriendMarkers = friendMarkers,
                    showGroupButton = container.groupRide.isAvailable
                )
                MainTab.HISTORY -> HistoryScreen(
                    historyStore = container.historyStore,
                    trackStore = container.trackStore,
                    routeLibrary = container.routeLibrary
                )
                MainTab.BIKE -> Column {
                    Box(modifier = Modifier.weight(1f)) {
                        BikeScreen(
                            bikeLink = container.bikeLink,
                            coordinator = container.coordinator,
                            onOpenBikeCheck = { sub = SubScreen.BIKE_CHECK },
                            onOpenUnsupportedReport = { sub = SubScreen.UNSUPPORTED_REPORT }
                        )
                    }
                    Box(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        ParkedBikeSection(
                            parkedStore = container.parkedBikeStore,
                            locationSource = container.locationSource,
                            settingsStore = container.settingsStore,
                            clock = container.clock,
                            coordinator = container.parkedBikeCoordinator
                        )
                    }
                }
                MainTab.DIAGNOSTICS -> DiagnosticsScreen(
                    bikeLink = container.bikeLink,
                    coordinator = container.coordinator,
                    diagnosticsLog = container.diagnosticsLog,
                    googleMapsBridge = container.googleMapsBridge,
                    onOpenConsole = { sub = SubScreen.BT_CONSOLE },
                    onOpenChecklist = { sub = SubScreen.MANUAL_CHECKLIST }
                )
            }
        }
    }

    if (showGroupSheet && container.groupRide.isAvailable) {
        GroupSheet(
            controller = container.groupRide,
            onDismiss = { showGroupSheet = false },
            onFollowSharedPlan = { plan ->
                val dest = plan.places.lastOrNull() ?: return@GroupSheet
                val stops = plan.places.dropLast(1).map {
                    RideDestination(coordinate = it.at, label = it.label, provenance = DestinationProvenance.SHARED)
                }
                container.ownNavigation.planTo(
                    destination = RideDestination(coordinate = dest.at, label = dest.label, provenance = DestinationProvenance.SHARED),
                    stops = stops
                )
                tab = MainTab.RIDE
            }
        )
    }
}
