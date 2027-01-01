package com.clusternav.android.ui.ride

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Map
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.TwoWheeler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.clusternav.android.BuildConfig
import com.clusternav.android.ble.BikeLinkController
import com.clusternav.android.googlemaps.GoogleMapsBridge
import com.clusternav.android.hazards.RoadWarning
import com.clusternav.android.map.MapCameraPose
import com.clusternav.android.map.MapFraming
import com.clusternav.android.map.MapInsets
import com.clusternav.android.map.MapPin
import com.clusternav.android.map.MapRider
import com.clusternav.android.map.MapRouteLine
import com.clusternav.android.map.OfflineMapScene
import com.clusternav.android.map.OfflineMapView
import com.clusternav.android.navigation.OwnNavigationController
import com.clusternav.android.navigation.OwnRidePhase
import com.clusternav.android.navigation.OwnRideUiState
import com.clusternav.android.navigation.TwistySearchState
import com.clusternav.android.packs.OfflinePackStore
import com.clusternav.android.persistence.IncomingInbox
import com.clusternav.android.persistence.IncomingItem
import com.clusternav.android.persistence.IncomingStatus
import com.clusternav.android.persistence.RidePlanStore
import com.clusternav.android.persistence.RideSettings
import com.clusternav.android.persistence.RideSettingsStore
import com.clusternav.android.persistence.RouteLibrary
import com.clusternav.android.persistence.SavedPlacesStore
import com.clusternav.android.places.AndroidPlaceLookup
import com.clusternav.android.places.FoundPlace
import com.clusternav.android.places.IncomingLinkRouter
import com.clusternav.android.service.RideForegroundService
import com.clusternav.android.ui.googlemaps.GoogleMapsScreen
import com.clusternav.android.ui.theme.LocalRideSemanticColors
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.destinations.DestinationInputParser
import com.clusternav.core.destinations.DestinationParseResult
import com.clusternav.core.destinations.MapLinkParser
import com.clusternav.core.destinations.MapLinkResult
import com.clusternav.core.domain.BikeLinkState
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.group.GroupLink
import com.clusternav.core.group.GroupMessage
import com.clusternav.core.navigation.NavigationMode
import com.clusternav.core.session.DestinationProvenance
import com.clusternav.core.session.RideDestination
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

@Composable
fun RideScreen(
    settingsStore: RideSettingsStore,
    ownNav: OwnNavigationController,
    googleMapsBridge: GoogleMapsBridge,
    packStore: OfflinePackStore,
    placeLookup: AndroidPlaceLookup,
    bikeLink: BikeLinkController,
    onOpenOfflineMaps: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenRehearsal: () -> Unit,
    onOpenCredits: () -> Unit,
    onOpenBikeTab: () -> Unit,
    onOpenNotificationConsent: () -> Unit = {},
    onOpenGroupSheet: (() -> Unit)? = null,
    onSelectMode: (NavigationMode) -> Unit = { mode -> settingsStore.update { it.copy(navigationMode = mode) } },
    savedPlacesStore: SavedPlacesStore? = null,
    incomingInbox: IncomingInbox? = null,
    incomingLinkRouter: IncomingLinkRouter? = null,
    routeLibrary: RouteLibrary? = null,
    ridePlanStore: RidePlanStore? = null,
    groupFriendMarkers: List<MapPin> = emptyList(),
    groupHazardMarkers: List<MapPin> = emptyList(),
    showGroupButton: Boolean = false,
    onMarkHazard: ((GroupMessage.HazardKind) -> Unit)? = null,
    roadWarning: RoadWarning? = null,
    garageDueCount: Int = 0,
    onOpenGarage: (() -> Unit)? = null,
    relayHost: String? = BuildConfig.RELAY_HOST.takeIf { it.isNotBlank() },
    onOpenGroupInvite: ((GroupLink) -> Unit)? = null,
    isVisible: Boolean = true,
    suppressModals: Boolean = false
) {
    val settings by settingsStore.settings.collectAsStateWithLifecycle()
    val ownState by ownNav.ui.collectAsStateWithLifecycle()
    val locationGranted by ownNav.locationGrantedFlow.collectAsStateWithLifecycle()
    val locationEnabled by ownNav.locationEnabled.collectAsStateWithLifecycle()
    val bikeState by bikeLink.state.collectAsStateWithLifecycle()
    val packRevision by packStore.revision.collectAsStateWithLifecycle()
    val googleRunning by googleMapsBridge.isRunning.collectAsStateWithLifecycle()
    val googleState by googleMapsBridge.state.collectAsStateWithLifecycle()
    val fgsRefusal by RideForegroundService.refusalReason.collectAsStateWithLifecycle()
    val voiceHeld by ownNav.voice.heldReason.collectAsStateWithLifecycle()
    val inboxFlow = remember(incomingInbox) { incomingInbox?.items ?: MutableStateFlow(emptyList()) }
    val inboxItems by inboxFlow.collectAsStateWithLifecycle()
    val linkMsgFlow = remember(incomingLinkRouter) { incomingLinkRouter?.linkMessage ?: MutableStateFlow(null) }
    val linkBannerMessage by linkMsgFlow.collectAsStateWithLifecycle()

    val isDark = isSystemInDarkTheme()
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current

    var showNotificationRationale by remember { mutableStateOf(false) }
    var askedNotificationThisSession by remember { mutableStateOf(false) }
    var pendingModeSwitch by remember { mutableStateOf<NavigationMode?>(null) }
    var sheetExpanded by rememberSaveable { mutableStateOf(false) }
    var sheetDragAccum by remember { mutableFloatStateOf(0f) }

    var searchText by rememberSaveable { mutableStateOf("") }
    var searchResults by remember { mutableStateOf<List<FoundPlace>>(emptyList()) }
    var searchMessage by remember { mutableStateOf<String?>(null) }
    var searchJob by remember { mutableStateOf<Job?>(null) }
    var reverseJob by remember { mutableStateOf<Job?>(null) }
    var shortcutSetup by rememberSaveable { mutableStateOf<ShortcutTarget?>(null) }
    var showRoundTripSheet by rememberSaveable { mutableStateOf(false) }
    var editingPreviewStops by rememberSaveable { mutableStateOf(false) }
    var previewLongPressedPlace by remember { mutableStateOf<RideDestination?>(null) }
    var savingPlan by rememberSaveable { mutableStateOf(false) }
    var planNameInput by rememberSaveable { mutableStateOf("") }
    var planSaveMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(settings.navigationMode, ownState.phase) {
        val activeRide = ownState.phase in setOf(
            OwnRidePhase.NAVIGATING,
            OwnRidePhase.FREE_RIDE,
            OwnRidePhase.AT_STOP,
            OwnRidePhase.ARRIVED
        )
        if (settings.navigationMode != NavigationMode.OWN_NAVIGATION || activeRide || ownState.phase == OwnRidePhase.CONFIRMING) {
            if (showRoundTripSheet || activeRide) {
                ownNav.loopCoordinator.clear()
            }
            showRoundTripSheet = false
            editingPreviewStops = false
            shortcutSetup = null
            previewLongPressedPlace = null
            savingPlan = false
            planSaveMessage = null
        } else if (ownState.phase == OwnRidePhase.PREVIEW) {
            if (showRoundTripSheet) {
                ownNav.loopCoordinator.clear()
            }
            showRoundTripSheet = false
            shortcutSetup = null
        }
        if (ownState.phase != OwnRidePhase.PREVIEW) {
            previewLongPressedPlace = null
            savingPlan = false
            planSaveMessage = null
        }
        if (ownState.destination == null) {
            editingPreviewStops = false
        }
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        ownNav.onLocationPermissionChanged()
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        ownNav.startSelectedRoute()
    }

    DisposableEffect(ownNav, settings.navigationMode, isVisible) {
        val acquired = isVisible && settings.navigationMode == NavigationMode.OWN_NAVIGATION
        ownNav.setRideTabVisible(acquired)
        onDispose {
            if (acquired) ownNav.setRideTabVisible(false)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                ownNav.onLocationPermissionChanged()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun requestStartSelectedRoute() {
        if (!ownState.isSimulating &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !ownNav.hasNotificationPermission() &&
            !askedNotificationThisSession
        ) {
            askedNotificationThisSession = true
            showNotificationRationale = true
        } else {
            ownNav.startSelectedRoute()
        }
    }

    fun requestModeSwitch(target: NavigationMode) {
        if (target == settings.navigationMode) return
        val ownBusy = settings.navigationMode == NavigationMode.OWN_NAVIGATION &&
            ownState.phase in setOf(OwnRidePhase.NAVIGATING, OwnRidePhase.FREE_RIDE, OwnRidePhase.AT_STOP)
        val gmBusy = settings.navigationMode == NavigationMode.GOOGLE_MAPS &&
            googleRunning && googleState.state == NavigationState.Active
        if (ownBusy || gmBusy) {
            pendingModeSwitch = target
        } else {
            onSelectMode(target)
        }
    }

    val showConfirmSheet = settings.navigationMode == NavigationMode.OWN_NAVIGATION &&
        ownState.phase == OwnRidePhase.CONFIRMING &&
        ownState.pendingDestination != null
    val showStopsSheet = editingPreviewStops && ownState.destination != null
    val showShortcutSheet = shortcutSetup != null && savedPlacesStore != null
    val hasOverlay = showConfirmSheet || showRoundTripSheet || showStopsSheet || showShortcutSheet

    BackHandler(
        enabled = !hasOverlay &&
            settings.navigationMode == NavigationMode.OWN_NAVIGATION &&
            ownState.phase == OwnRidePhase.PREVIEW
    ) {
        ownNav.cancelDestination()
    }

    val riderCoord = ownState.riderSample?.coordinate
    val installedRegionMaps = remember(packRevision) {
        packStore.installed.mapNotNull { region ->
            region.map?.let { region to packStore.folder.map(it.file) }?.takeIf { (_, file) -> file.exists() }
        }
    }
    val otherPackFiles: List<File> = remember(installedRegionMaps) {
        installedRegionMaps.map { it.second }
    }
    val primaryPackFile: File? = remember(riderCoord, ownState.destination, installedRegionMaps) {
        val lookupCoord = riderCoord ?: ownState.destination?.coordinate ?: Coordinate.of(28.6139, 77.2090)
        lookupCoord?.let { coord ->
            installedRegionMaps.firstOrNull { (region, _) -> region.cells.contains(coord) }?.second
        }
    }
    val installedPackFiles: List<File> = remember(primaryPackFile, otherPackFiles) {
        (listOfNotNull(primaryPackFile) + otherPackFiles).distinctBy { it.absolutePath }
    }
    val activePackFile: File? = installedPackFiles.firstOrNull()

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = if (hasOverlay) {
                Modifier.fillMaxSize().clearAndSetSemantics {}
            } else {
                Modifier.fillMaxSize()
            }
        ) {
            RideModeHeader(
                mode = settings.navigationMode,
                hideSettings = ownState.phase == OwnRidePhase.FREE_RIDE,
                fgsRefusal = fgsRefusal,
                onSelectMode = ::requestModeSwitch,
                onOpenSettings = onOpenSettings
            )

            if (settings.navigationMode == NavigationMode.GOOGLE_MAPS) {
                GoogleMapsScreen(bridge = googleMapsBridge, onOpenConsent = onOpenNotificationConsent)
            } else {
                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val isWidePanel = maxWidth >= 600.dp
                    val density = LocalDensity.current
                    val panelWidthDp = 360.dp
                    val collapsedHeightDp = (maxHeight * 0.44f).coerceIn(260.dp, 420.dp)
                    val expandedHeightDp = (maxHeight * 0.78f).coerceAtLeast(collapsedHeightDp)
                    val sheetHeightDp = if (sheetExpanded) expandedHeightDp else collapsedHeightDp
                    val showPlanningPanel = ownState.phase != OwnRidePhase.FREE_RIDE &&
                        ownState.phase != OwnRidePhase.NAVIGATING &&
                        ownState.phase != OwnRidePhase.AT_STOP &&
                        ownState.phase != OwnRidePhase.ARRIVED
                    val mapInsets = if (showPlanningPanel) {
                        if (isWidePanel) {
                            MapInsets(leftPx = with(density) { (panelWidthDp + 12.dp).roundToPx() })
                        } else {
                            MapInsets(bottomPx = with(density) { sheetHeightDp.roundToPx() })
                        }
                    } else {
                        MapInsets()
                    }
                    val mapCreditBottom = when {
                        ownState.phase == OwnRidePhase.NAVIGATING || ownState.phase == OwnRidePhase.FREE_RIDE -> 182.dp
                        showPlanningPanel && !isWidePanel -> sheetHeightDp + 10.dp
                        else -> 10.dp
                    }

                    RideMapLayer(
                        activePackFile = activePackFile,
                        installedPackFiles = installedPackFiles,
                        ownState = ownState,
                        riderCoord = riderCoord,
                        mapInsets = mapInsets,
                        showPlanningPanel = showPlanningPanel,
                        isWidePanel = isWidePanel,
                        panelWidthDp = panelWidthDp,
                        mapCreditBottom = mapCreditBottom,
                        energySaving = settings.energySaving,
                        isDark = isDark,
                        groupFriendMarkers = groupFriendMarkers,
                        groupHazardMarkers = groupHazardMarkers,
                        onLongPress = { coord ->
                            if (ownState.phase == OwnRidePhase.IDLE || ownState.phase == OwnRidePhase.PREVIEW) {
                                reverseJob?.cancel()
                                reverseJob = scope.launch {
                                    val name = placeLookup.reverse(coord)
                                        ?: String.format(Locale.ROOT, "%.5f, %.5f", coord.latitude, coord.longitude)
                                    val picked = RideDestination(
                                        coordinate = coord,
                                        label = name,
                                        provenance = DestinationProvenance.MAP_SELECTION
                                    )
                                    when (ownNav.ui.value.phase) {
                                        OwnRidePhase.PREVIEW -> previewLongPressedPlace = picked
                                        OwnRidePhase.IDLE -> ownNav.propose(coord, name, DestinationProvenance.MAP_SELECTION)
                                        else -> Unit
                                    }
                                }
                            }
                        },
                        onUserMovedMap = { ownNav.onUserMovedMap() },
                        onCreditsClick = onOpenCredits,
                        onSelectAlternative = { idx -> ownNav.selectCandidate(idx) },
                        onOpenOfflineMaps = onOpenOfflineMaps,
                        onSwitchToGoogleMaps = { requestModeSwitch(NavigationMode.GOOGLE_MAPS) }
                    )

                    if (ownState.phase == OwnRidePhase.FREE_RIDE) {
                        FreeRideOverlay(
                            state = ownState,
                            showGroupButton = showGroupButton && onOpenGroupSheet != null,
                            onOpenGroup = { onOpenGroupSheet?.invoke() },
                            onOpenSettings = onOpenSettings,
                            onEndRide = { ownNav.endFreeRide() },
                            onRecenter = { ownNav.recenter() },
                            onMarkHazard = onMarkHazard,
                            roadWarning = roadWarning
                        )
                    } else if (ownState.phase == OwnRidePhase.NAVIGATING ||
                        ownState.phase == OwnRidePhase.AT_STOP ||
                        ownState.phase == OwnRidePhase.ARRIVED
                    ) {
                        val waitingItems = inboxItems
                            .filter { it.status != IncomingStatus.RESERVED && it.coordinate != null }
                        ActiveRideOverlay(
                            suppressModals = suppressModals,
                            state = ownState,
                            onRepeatVoice = { ownNav.repeatInstruction() },
                            onZoomStep = { ownNav.nudgeZoom(if (settings.followZoomBias <= -2) 2 else -1) },
                            onRecenter = { ownNav.recenter() },
                            onBlockRoad = { ownNav.blockRoadAhead(it) },
                            onReopenRoads = { ownNav.reopenBlockedRoads() },
                            onOpenCockpit = { ownNav.setCockpitMode(true) },
                            onSkipStop = { ownNav.skipStop() },
                            onContinueFromStop = { ownNav.continueFromStop() },
                            onEndRide = { ownNav.endRide() },
                            onOpenSettings = onOpenSettings,
                            onAllowSpeaker = { ownNav.voice.allowSpeakerNow(ownNav.ui.value.snapshot) },
                            onOpenBike = onOpenBikeTab,
                            waitingItems = waitingItems,
                            onAddWaitingAsStop = { item ->
                                item.coordinate?.let { c ->
                                    ownNav.addStopWhileRiding(
                                        RideDestination(coordinate = c, label = item.label ?: "Stop", provenance = item.provenance),
                                        inboxItemId = item.id
                                    )
                                }
                            },
                            onReplaceWithWaiting = { item ->
                                item.coordinate?.let { c ->
                                    ownNav.replaceDestinationWhileRiding(
                                        RideDestination(coordinate = c, label = item.label ?: "Destination", provenance = item.provenance),
                                        inboxItemId = item.id
                                    )
                                }
                            },
                            onDiscardWaiting = { item -> incomingInbox?.remove(item.id) },
                            onRideBack = { ownNav.rideBack() },
                            showGroupButton = showGroupButton && onOpenGroupSheet != null,
                            onOpenGroup = { onOpenGroupSheet?.invoke() },
                            onMarkHazard = onMarkHazard,
                            roadWarning = roadWarning,
                            onRetryRoute = { ownNav.retryRoute() }
                        )
                    } else {
                        val panelModifier = if (isWidePanel) {
                            Modifier
                                .align(Alignment.TopStart)
                                .padding(12.dp)
                                .imePadding()
                                .width(panelWidthDp)
                                .fillMaxHeight()
                        } else {
                            Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .imePadding()
                                .height(sheetHeightDp)
                        }
                        RidePlanningSheet(
                            modifier = panelModifier,
                            isWidePanel = isWidePanel,
                            sheetExpanded = sheetExpanded,
                            onToggleSheetExpanded = { sheetExpanded = !sheetExpanded },
                            onSheetDrag = { delta -> sheetDragAccum += delta },
                            onSheetDragStart = { sheetDragAccum = 0f },
                            onSheetDragEnd = {
                                if (sheetDragAccum < -40f) sheetExpanded = true
                                else if (sheetDragAccum > 40f) sheetExpanded = false
                            },
                            settings = settings,
                            ownNav = ownNav,
                            ownState = ownState,
                            packStore = packStore,
                            activePackFile = activePackFile,
                            locationGranted = locationGranted,
                            locationEnabled = locationEnabled,
                            bikeState = bikeState,
                            voiceHeld = voiceHeld?.first,
                            searchText = searchText,
                            onSearchTextChange = {
                                searchJob?.cancel()
                                searchJob = null
                                searchText = it
                                searchResults = emptyList()
                                searchMessage = null
                            },
                            searchResults = searchResults,
                            onSearchResultsChange = { searchResults = it },
                            searchMessage = searchMessage,
                            onSearchMessageChange = { searchMessage = it },
                            onSubmitSearch = { raw ->
                                val trimmed = raw.trim()
                                if (trimmed.isEmpty()) return@RidePlanningSheet
                                val group = GroupLink.parse(trimmed, relayHost)
                                if (group != null || GroupLink.looksLikeInvite(trimmed)) {
                                    searchJob?.cancel()
                                    searchResults = emptyList()
                                    if (group != null && onOpenGroupInvite != null && showGroupButton) {
                                        searchText = ""
                                        searchMessage = null
                                        onOpenGroupInvite(group)
                                    } else if (group != null && onOpenGroupSheet != null && showGroupButton) {
                                        searchMessage = "Open Group ride to use that invitation."
                                    } else {
                                        searchMessage = when {
                                            group == GroupLink.Incomplete ->
                                                "That invitation is incomplete. Ask for it to be sent again."
                                            group == null && GroupLink.hasUnsupportedPort(trimmed) ->
                                                GroupLink.problemForUnparsedInvite(trimmed)
                                            group == null && showGroupButton ->
                                                GroupLink.problemForUnparsedInvite(trimmed)
                                            else ->
                                                "Group rides aren't set up in this copy of the app."
                                        }
                                    }
                                    return@RidePlanningSheet
                                }
                                val link = MapLinkParser.parse(trimmed)
                                when (link) {
                                    is MapLinkResult.Place -> {
                                        searchJob?.cancel()
                                        searchResults = emptyList()
                                        ownNav.propose(
                                            coordinate = link.coordinate,
                                            label = link.name ?: String.format(Locale.ROOT, "%.5f, %.5f", link.coordinate.latitude, link.coordinate.longitude),
                                            provenance = DestinationProvenance.SHARED
                                        )
                                        return@RidePlanningSheet
                                    }
                                    is MapLinkResult.NeedsExpansion -> {
                                        if (incomingLinkRouter != null) {
                                            searchJob?.cancel()
                                            searchResults = emptyList()
                                            incomingLinkRouter.handleSharedText(trimmed)
                                            return@RidePlanningSheet
                                        }
                                    }
                                    null -> Unit
                                }
                                val parsed = DestinationInputParser.parse(trimmed)
                                if (parsed is DestinationParseResult.Success) {
                                    searchJob?.cancel()
                                    searchResults = emptyList()
                                    ownNav.propose(
                                        coordinate = parsed.coordinate,
                                        label = trimmed,
                                        provenance = DestinationProvenance.MANUAL
                                    )
                                } else {
                                    searchJob?.cancel()
                                    searchJob = scope.launch {
                                        placeLookup.search(trimmed)
                                            .onSuccess {
                                                searchResults = it
                                                if (it.isEmpty()) searchMessage = "No matching place found."
                                            }
                                            .onFailure { searchMessage = it.message }
                                    }
                                }
                            },
                            onRequestLocationPermissions = {
                                locationPermissionLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.ACCESS_FINE_LOCATION,
                                        Manifest.permission.ACCESS_COARSE_LOCATION
                                    )
                                )
                            },
                            onRequestStartSelectedRoute = ::requestStartSelectedRoute,
                            onOpenOfflineMaps = onOpenOfflineMaps,
                            onOpenSettings = onOpenSettings,
                            onOpenRehearsal = onOpenRehearsal,
                            onOpenBikeTab = onOpenBikeTab,
                            onOpenGroupSheet = onOpenGroupSheet,
                            showGroupButton = showGroupButton,
                            onSwitchToGoogleMaps = { requestModeSwitch(NavigationMode.GOOGLE_MAPS) },
                            savedPlacesStore = savedPlacesStore,
                            incomingInbox = incomingInbox,
                            inboxItems = inboxItems,
                            incomingLinkRouter = incomingLinkRouter,
                            linkBannerMessage = linkBannerMessage,
                            routeLibrary = routeLibrary,
                            ridePlanStore = ridePlanStore,
                            garageDueCount = garageDueCount,
                            onOpenGarage = onOpenGarage,
                            previewLongPressedPlace = previewLongPressedPlace,
                            onClearPreviewLongPress = { previewLongPressedPlace = null },
                            savingPlan = savingPlan,
                            onSavingPlanChange = { savingPlan = it },
                            planNameInput = planNameInput,
                            onPlanNameChange = { planNameInput = it },
                            planSaveMessage = planSaveMessage,
                            onPlanSaveMessageChange = { planSaveMessage = it },
                            onOpenStopsEditor = { editingPreviewStops = true },
                            onOpenRoundTrip = { showRoundTripSheet = true },
                            onOpenShortcutSetup = { shortcutSetup = it }
                        )
                    }
                }
            }
        }

        RideOverlaysAndDialogs(
            settings = settings,
            ownNav = ownNav,
            ownState = ownState,
            savedPlacesStore = savedPlacesStore,
            placeLookup = placeLookup,
            showConfirmSheet = showConfirmSheet,
            showRoundTripSheet = showRoundTripSheet,
            onDismissRoundTrip = {
                ownNav.loopCoordinator.clear()
                showRoundTripSheet = false
            },
            showStopsSheet = showStopsSheet,
            onDismissStops = { editingPreviewStops = false },
            shortcutSetup = shortcutSetup,
            onDismissShortcut = { shortcutSetup = null },
            pendingModeSwitch = pendingModeSwitch,
            onDismissModeSwitch = { pendingModeSwitch = null },
            onSelectMode = onSelectMode,
            showNotificationRationale = showNotificationRationale,
            onDismissNotificationRationale = { showNotificationRationale = false },
            onAllowNotifications = {
                showNotificationRationale = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
        )
    }
}

@Composable
private fun RideModeHeader(
    mode: NavigationMode,
    hideSettings: Boolean,
    fgsRefusal: String?,
    onSelectMode: (NavigationMode) -> Unit,
    onOpenSettings: () -> Unit
) {
    val semantic = LocalRideSemanticColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SingleChoiceSegmentedButtonRow(modifier = Modifier.weight(1f)) {
            SegmentedButton(
                selected = mode == NavigationMode.OWN_NAVIGATION,
                onClick = { onSelectMode(NavigationMode.OWN_NAVIGATION) },
                shape = SegmentedButtonDefaults.itemShape(0, 2)
            ) { Text("ClusterNav") }
            SegmentedButton(
                selected = mode == NavigationMode.GOOGLE_MAPS,
                onClick = { onSelectMode(NavigationMode.GOOGLE_MAPS) },
                shape = SegmentedButtonDefaults.itemShape(1, 2)
            ) { Text("Google Maps") }
        }
        if (!hideSettings) {
            IconButton(onClick = onOpenSettings) {
                Icon(Icons.Rounded.Settings, contentDescription = "Settings")
            }
        }
    }
    fgsRefusal?.let { reason ->
        Text(
            text = reason,
            style = MaterialTheme.typography.bodySmall,
            color = semantic.warning,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
        )
    }
}

@Composable
internal fun RideMapLayer(
    activePackFile: File?,
    installedPackFiles: List<File>,
    ownState: OwnRideUiState,
    riderCoord: Coordinate?,
    mapInsets: MapInsets,
    showPlanningPanel: Boolean,
    isWidePanel: Boolean,
    panelWidthDp: Dp,
    mapCreditBottom: Dp,
    energySaving: Boolean,
    isDark: Boolean,
    groupFriendMarkers: List<MapPin>,
    groupHazardMarkers: List<MapPin>,
    onLongPress: (Coordinate) -> Unit,
    onUserMovedMap: () -> Unit,
    onCreditsClick: () -> Unit,
    onSelectAlternative: (Int) -> Unit,
    onOpenOfflineMaps: () -> Unit,
    onSwitchToGoogleMaps: () -> Unit
) {
    if (activePackFile != null) {
        val framing = when {
            (ownState.phase == OwnRidePhase.NAVIGATING || ownState.phase == OwnRidePhase.FREE_RIDE) && ownState.followRider -> MapFraming.RIDER
            ownState.phase == OwnRidePhase.PREVIEW && (ownState.selectedCandidate?.line?.size ?: 0) >= 2 -> MapFraming.ROUTE
            ownState.followRider && riderCoord != null -> MapFraming.RIDER
            else -> MapFraming.FREE
        }
        val pins = buildList {
            ownState.stops.forEachIndexed { idx, stop ->
                add(MapPin("stop-$idx", stop.coordinate, stop.label, "stop"))
            }
            ownState.activeWaypoints.forEachIndexed { idx, wp ->
                add(MapPin("wp-$idx", wp.at, wp.name.ifBlank { wp.kind.name }, "waypoint"))
            }
            ownState.destination?.let {
                add(MapPin("dest", it.coordinate, it.label, "default"))
            }
        }
        val poseCentre = if (ownState.isSimulating) ownState.activeRouteLine.firstOrNull() else riderCoord
        val pose = if (ownState.phase == OwnRidePhase.NAVIGATING && poseCentre != null) {
            MapCameraPose(
                centre = poseCentre,
                distanceMetres = ownState.cameraDistanceMetres,
                pitch = ownState.cameraPitch,
                heading = if (ownState.isSimulating) 150.0 else (ownState.riderSample?.travelCourse ?: 0.0)
            )
        } else {
            null
        }
        val altLines = if (ownState.phase == OwnRidePhase.PREVIEW) {
            ownState.candidates.mapIndexedNotNull { idx, candidate ->
                if (idx != ownState.selectedCandidateIndex && candidate.line.size >= 2) {
                    MapRouteLine(index = idx, points = candidate.line)
                } else {
                    null
                }
            }
        } else {
            emptyList()
        }
        val shownLine = when (ownState.phase) {
            OwnRidePhase.NAVIGATING, OwnRidePhase.ARRIVED -> ownState.activeRouteLine
            OwnRidePhase.PREVIEW -> ownState.selectedCandidate?.line.orEmpty()
            else -> emptyList()
        }
        val scene = OfflineMapScene(
            line = shownLine,
            alternativeLines = altLines,
            pins = pins,
            rider = if (ownState.isSimulating) null else riderCoord?.let { MapRider(it, ownState.riderSample?.travelCourse) },
            framing = framing,
            focusPlace = ownState.destination?.coordinate,
            pose = pose,
            insets = mapInsets,
            animates = !energySaving && !ownState.isPhoneHot,
            dark = if (ownState.phase == OwnRidePhase.NAVIGATING || ownState.phase == OwnRidePhase.FREE_RIDE) true else isDark,
            friendMarkers = groupFriendMarkers,
            hazardMarkers = groupHazardMarkers
        )
        OfflineMapView(
            packFile = activePackFile,
            packFiles = installedPackFiles,
            scene = scene,
            modifier = Modifier.fillMaxSize(),
            creditStartPadding = if (showPlanningPanel && isWidePanel) panelWidthDp + 22.dp else 10.dp,
            creditBottomPadding = mapCreditBottom,
            onLongPress = onLongPress,
            onUserMovedMap = onUserMovedMap,
            onCreditsClick = onCreditsClick,
            onSelectAlternative = onSelectAlternative
        )
    } else if (showPlanningPanel) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            contentAlignment = Alignment.TopCenter
        ) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Map,
                            contentDescription = null,
                            modifier = Modifier.size(28.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "No offline map downloaded yet",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                "Download an offline region for on-device routing, or switch to Google Maps mode.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(onClick = onOpenOfflineMaps, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Offline maps")
                        }
                        OutlinedButton(
                            onClick = onSwitchToGoogleMaps,
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Google Maps")
                        }
                    }
                }
            }
        }
    } else {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(androidx.compose.ui.graphics.Color(0xFF0B1018))
        )
    }
}

@Composable
private fun RidePlanningSheet(
    modifier: Modifier,
    isWidePanel: Boolean,
    sheetExpanded: Boolean,
    onToggleSheetExpanded: () -> Unit,
    onSheetDragStart: () -> Unit,
    onSheetDrag: (Float) -> Unit,
    onSheetDragEnd: () -> Unit,
    settings: RideSettings,
    ownNav: OwnNavigationController,
    ownState: OwnRideUiState,
    packStore: OfflinePackStore,
    activePackFile: File?,
    locationGranted: Boolean,
    locationEnabled: Boolean,
    bikeState: BikeLinkState,
    voiceHeld: String?,
    searchText: String,
    onSearchTextChange: (String) -> Unit,
    searchResults: List<FoundPlace>,
    onSearchResultsChange: (List<FoundPlace>) -> Unit,
    searchMessage: String?,
    onSearchMessageChange: (String?) -> Unit,
    onSubmitSearch: (String) -> Unit,
    onRequestLocationPermissions: () -> Unit,
    onRequestStartSelectedRoute: () -> Unit,
    onOpenOfflineMaps: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenRehearsal: () -> Unit,
    onOpenBikeTab: () -> Unit,
    onOpenGroupSheet: (() -> Unit)?,
    showGroupButton: Boolean,
    onSwitchToGoogleMaps: () -> Unit,
    savedPlacesStore: SavedPlacesStore?,
    incomingInbox: IncomingInbox?,
    inboxItems: List<IncomingItem>,
    incomingLinkRouter: IncomingLinkRouter?,
    linkBannerMessage: String?,
    routeLibrary: RouteLibrary?,
    ridePlanStore: RidePlanStore?,
    garageDueCount: Int,
    onOpenGarage: (() -> Unit)?,
    previewLongPressedPlace: RideDestination?,
    onClearPreviewLongPress: () -> Unit,
    savingPlan: Boolean,
    onSavingPlanChange: (Boolean) -> Unit,
    planNameInput: String,
    onPlanNameChange: (String) -> Unit,
    planSaveMessage: String?,
    onPlanSaveMessageChange: (String?) -> Unit,
    onOpenStopsEditor: () -> Unit,
    onOpenRoundTrip: () -> Unit,
    onOpenShortcutSetup: (ShortcutTarget) -> Unit
) {
    val semantic = LocalRideSemanticColors.current
    val androidContext = LocalContext.current
    val panelShape = if (isWidePanel) RoundedCornerShape(20.dp) else RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)

    Surface(
        shape = panelShape,
        tonalElevation = 4.dp,
        modifier = modifier
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (!isWidePanel) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onToggleSheetExpanded() }
                        .pointerInput(sheetExpanded) {
                            detectVerticalDragGestures(
                                onDragStart = { onSheetDragStart() },
                                onVerticalDrag = { _, dragAmount -> onSheetDrag(dragAmount) },
                                onDragEnd = { onSheetDragEnd() }
                            )
                        }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .width(40.dp)
                            .height(4.dp)
                            .background(
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                                RoundedCornerShape(2.dp)
                            )
                    )
                }
            }
            if (ownState.candidates.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(onClick = onRequestStartSelectedRoute, modifier = Modifier.weight(1f)) {
                        Text("Start ride")
                    }
                    OutlinedButton(onClick = { ownNav.cancelDestination() }) {
                        Text("Cancel")
                    }
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                ownState.recoveryOffer?.let {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Resume interrupted ride?", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                            TextButton(onClick = { ownNav.discardRecoveryOffer() }) { Text("Discard") }
                            Button(onClick = { ownNav.resumeRecoveryOffer() }) { Text("Resume") }
                        }
                    }
                }

                if (!locationGranted || ownState.waitingForLocationPermission) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                "Location permission needed",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                "ClusterNav uses precise location to find routes from where you are and keep directions accurate while riding.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Button(onClick = onRequestLocationPermissions) {
                                Text("Allow location")
                            }
                        }
                    }
                }

                PreRideReadyCard(
                    routeReady = activePackFile != null,
                    routeLabel = if (activePackFile != null) {
                        val count = packStore.installed.size
                        "$count ${if (count == 1) "region" else "regions"}"
                    } else "Missing",
                    positionReady = locationGranted && locationEnabled && ownState.riderSample != null,
                    positionLabel = when {
                        !locationGranted -> "Permission off"
                        !locationEnabled -> "Location off"
                        ownState.riderSample != null -> "Ready"
                        else -> "Waiting"
                    },
                    bikeReady = bikeState is BikeLinkState.Ready,
                    bikeLabel = if (bikeState is BikeLinkState.Ready) "Ready" else "Not linked",
                    audioReady = settings.voiceEnabled && voiceHeld == null,
                    audioLabel = when {
                        !settings.voiceEnabled -> "Off"
                        voiceHeld != null -> "Paused"
                        else -> "Ready"
                    },
                    onRouteClick = onOpenOfflineMaps,
                    onPositionClick = {
                        if (!locationGranted) {
                            onRequestLocationPermissions()
                        } else if (!locationEnabled) {
                            try {
                                androidContext.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
                            } catch (_: Exception) {
                            }
                        }
                    },
                    onBikeClick = onOpenBikeTab,
                    onAudioClick = onOpenSettings
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedTextField(
                        value = searchText,
                        onValueChange = onSearchTextChange,
                        label = { Text("Search, coords or link") },
                        trailingIcon = {
                            IconButton(onClick = { onSubmitSearch(searchText) }) {
                                Icon(Icons.Rounded.Search, contentDescription = "Find destination")
                            }
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { onSubmitSearch(searchText) }),
                        modifier = Modifier.weight(1f)
                    )
                    AssistChip(
                        onClick = {
                            val cm = androidContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            val clip = cm?.primaryClip?.takeIf { it.itemCount > 0 }
                            val text = clip?.getItemAt(0)?.coerceToText(androidContext)?.toString()?.trim().orEmpty()
                            if (text.isNotEmpty()) {
                                onSearchTextChange(text)
                                onSubmitSearch(text)
                            }
                        },
                        label = { Text("Paste") }
                    )
                }

                savedPlacesStore?.let { store ->
                    SavedPlacesPillsRow(
                        store = store,
                        onSelectPlace = { place ->
                            ownNav.planTo(
                                RideDestination(
                                    coordinate = place.coordinate,
                                    label = place.label,
                                    provenance = DestinationProvenance.SAVED
                                )
                            )
                        },
                        onOpenShortcutSetup = onOpenShortcutSetup
                    )
                }

                searchMessage?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }

                if (searchResults.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        searchResults.forEach { place ->
                            Card(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onSearchResultsChange(emptyList())
                                        onSearchTextChange(place.title)
                                        ownNav.propose(
                                            coordinate = place.coordinate,
                                            label = place.title,
                                            provenance = DestinationProvenance.SEARCH_RESULT
                                        )
                                    }
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(place.title, fontWeight = FontWeight.SemiBold)
                                    if (place.subtitle.isNotBlank()) {
                                        Text(place.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }

                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    FilterChip(
                        selected = settings.avoidTolls,
                        onClick = { ownNav.updateRoutePreferences(!settings.avoidTolls, settings.avoidHighways) },
                        label = { Text("Avoid tolls") }
                    )
                    FilterChip(
                        selected = settings.avoidHighways,
                        onClick = { ownNav.updateRoutePreferences(settings.avoidTolls, !settings.avoidHighways) },
                        label = { Text("Avoid highways") }
                    )
                }

                if (ownState.isCalculating) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text("Finding route on this phone…")
                    }
                }

                ownState.routeError?.let { err ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(err, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                            if (routeLibrary != null && ownState.savedRoutesLeadingToDestination.isNotEmpty()) {
                                Text(
                                    "Your own routes there",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold
                                )
                                ownState.savedRoutesLeadingToDestination.forEach { ref ->
                                    OutlinedButton(
                                        onClick = { ownNav.rideRoute(ref) },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(routeLibrary.name(ref).ifBlank { "Saved route" })
                                    }
                                }
                            }
                            if (ownState.outsideOfflineMap) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(onClick = onSwitchToGoogleMaps) {
                                        Text("Google Maps mode")
                                    }
                                    OutlinedButton(onClick = onOpenOfflineMaps) {
                                        Text("Download maps")
                                    }
                                }
                            }
                        }
                    }
                }

                previewLongPressedPlace?.let { picked ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(picked.label, fontWeight = FontWeight.SemiBold)
                            androidx.compose.foundation.layout.FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Button(onClick = {
                                    onClearPreviewLongPress()
                                    ownNav.changeStops(ownState.stops + picked)
                                }) { Text("Add as a stop") }
                                OutlinedButton(onClick = {
                                    onClearPreviewLongPress()
                                    ownNav.propose(picked.coordinate, picked.label, picked.provenance)
                                }) { Text("Ride here instead") }
                                TextButton(onClick = onClearPreviewLongPress) { Text("Cancel") }
                            }
                        }
                    }
                }

                if (ownState.candidates.isNotEmpty()) {
                    RouteCandidatesCard(
                        settings = settings,
                        ownNav = ownNav,
                        ownState = ownState,
                        ridePlanStore = ridePlanStore,
                        savingPlan = savingPlan,
                        onSavingPlanChange = onSavingPlanChange,
                        planNameInput = planNameInput,
                        onPlanNameChange = onPlanNameChange,
                        planSaveMessage = planSaveMessage,
                        onPlanSaveMessageChange = onPlanSaveMessageChange,
                        onOpenStopsEditor = onOpenStopsEditor,
                        onOpenRehearsal = onOpenRehearsal
                    )
                } else if (ownState.isSimulating) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(onClick = { ownNav.startSelectedRoute() }, modifier = Modifier.weight(1f)) {
                            Text("Start simulation")
                        }
                        OutlinedButton(onClick = onOpenRehearsal) {
                            Text("Rehearse")
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            val recordsRides = settings.recordRideHistory || settings.recordGpsTracks
                            if (recordsRides) ownNav.startFreeRide() else ownNav.askAboutFreeRide()
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Rounded.TwoWheeler, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Just ride")
                    }
                    if (showGroupButton && onOpenGroupSheet != null) {
                        OutlinedButton(onClick = onOpenGroupSheet, modifier = Modifier.weight(1f)) {
                            Text("Group ride")
                        }
                    }
                }
                if (ownNav.canOfferRoundTrip()) {
                    OutlinedButton(
                        onClick = onOpenRoundTrip,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Round trip · Find a loop back here")
                    }
                }
                if (garageDueCount > 0 && onOpenGarage != null) {
                    OutlinedButton(
                        onClick = onOpenGarage,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Service is due or coming up ($garageDueCount)")
                    }
                }
                TextButton(onClick = { ownNav.startSimulationRide() }) {
                    Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("Run simulation demo")
                }
                ownState.freeRideMessage?.let { msg ->
                    Text(msg, style = MaterialTheme.typography.bodySmall, color = semantic.warning)
                }

                if (searchResults.isEmpty() && incomingInbox != null) {
                    WaitingPlacesSection(
                        inboxItems = inboxItems,
                        incomingInbox = incomingInbox,
                        incomingLinkRouter = incomingLinkRouter,
                        linkBannerMessage = linkBannerMessage,
                        ownNav = ownNav
                    )
                }

                if (searchResults.isEmpty() && ridePlanStore != null) {
                    RidePlansSection(
                        planStore = ridePlanStore,
                        onUsePlan = { ownNav.usePlan(it) },
                        onDeletePlan = { ownNav.deletePlan(it) }
                    )
                }

                if (searchResults.isEmpty() && routeLibrary != null) {
                    SavedRoutesSection(
                        routeLibrary = routeLibrary,
                        routeMessage = ownState.routeMessage,
                        onImportBytes = { bytes, name -> ownNav.importGpxBytes(bytes, name) },
                        onImportError = { msg -> ownNav.setRouteMessage(msg) },
                        onRideRoute = { ref -> ownNav.rideRoute(ref) },
                        onClearMessage = { ownNav.clearRouteMessage() }
                    )
                }

                if (searchResults.isEmpty() && savedPlacesStore != null) {
                    SavedPlacesSections(
                        store = savedPlacesStore,
                        onSelectPlace = { place ->
                            ownNav.planTo(
                                RideDestination(
                                    coordinate = place.coordinate,
                                    label = place.label,
                                    provenance = DestinationProvenance.SAVED
                                )
                            )
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun RouteCandidatesCard(
    settings: RideSettings,
    ownNav: OwnNavigationController,
    ownState: OwnRideUiState,
    ridePlanStore: RidePlanStore?,
    savingPlan: Boolean,
    onSavingPlanChange: (Boolean) -> Unit,
    planNameInput: String,
    onPlanNameChange: (String) -> Unit,
    planSaveMessage: String?,
    onPlanSaveMessageChange: (String?) -> Unit,
    onOpenStopsEditor: () -> Unit,
    onOpenRehearsal: () -> Unit
) {
    val semantic = LocalRideSemanticColors.current
    val twistiest = ownState.twistiestIndex
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ownState.candidates.forEachIndexed { idx, candidate ->
            val selected = idx == ownState.selectedCandidateIndex
            Card(
                border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { ownNav.selectCandidate(idx) }
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (selected) {
                                Icon(
                                    Icons.Rounded.CheckCircle,
                                    contentDescription = "Selected route",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Text(
                                "${formatDurationSeconds(candidate.option.expectedSeconds.safeRoundToInt())} · ${formatDistance(candidate.option.distanceMetres.safeRoundToInt())}",
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                            )
                        }
                        Text("On this phone", style = MaterialTheme.typography.labelSmall, color = semantic.success)
                    }
                    if (candidate.option.name.isNotBlank()) {
                        Text(candidate.option.name, style = MaterialTheme.typography.bodySmall)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (idx == 0) AssistChip(onClick = { ownNav.selectCandidate(idx) }, label = { Text("Fastest") })
                        if (twistiest == idx) AssistChip(onClick = { ownNav.selectCandidate(idx) }, label = { Text("Twistiest") })
                        if (candidate.option.hasTolls) AssistChip(onClick = { ownNav.selectCandidate(idx) }, label = { Text("Tolls") })
                        if (candidate.option.hasHighways) AssistChip(onClick = { ownNav.selectCandidate(idx) }, label = { Text("Highways") })
                    }
                }
            }
        }
        if (ownState.activeContext?.savedRoute == null &&
            ownState.twistiestIndex == null &&
            !settings.avoidHighways
        ) {
            when (ownState.twistySearch) {
                TwistySearchState.SEARCHING -> {
                    Text(
                        "Looking for a twistier route…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TwistySearchState.NOTHING -> {
                    Text(
                        "No clearly twistier route was found within the time limit.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TwistySearchState.IDLE -> {
                    TextButton(onClick = { ownNav.lookForTwistierRoute() }) {
                        Text("Look for a twistier route")
                    }
                }
            }
        }
        ownState.routeApproach?.let { approach ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Text(
                    "No directions to this route from here. It is ${formatDistance(approach.metres.safeRoundToInt())} to the ${approach.compass}. You can start now: turns begin when you reach it.",
                    color = semantic.warning,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }
        ownState.nearestSkips?.let { skips ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Join at the nearest point", fontWeight = FontWeight.SemiBold)
                        Text(
                            "Leaves out the first ${formatDistance(skips.safeRoundToInt())}. Off, the way to the beginning of the route is shown.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = ownState.joinsNearest,
                        onCheckedChange = { ownNav.joinRouteAtNearest(it) }
                    )
                }
            }
        }
        ownState.activeElevation?.let { ElevationProfileCard(it) }
        if (ownState.weather.isLoading) {
            Text(
                "Checking weather along the route…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else if (ownState.weather.isUnavailable) {
            Text(
                "Weather unavailable right now.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else if (ownState.weather.forecasts.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                WeatherForecastChips(forecasts = ownState.weather.forecasts)
                WeatherAttribution()
            }
        }
        if (ownState.activeWaypoints.isNotEmpty()) {
            RouteWaypointsCard(ownState.activeWaypoints)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            if (ownState.activeContext?.savedRoute == null) {
                OutlinedButton(onClick = onOpenStopsEditor, modifier = Modifier.weight(1f)) {
                    Text("Add/Edit stops")
                }
            }
            OutlinedButton(onClick = onOpenRehearsal, modifier = Modifier.weight(1f)) {
                Text("Rehearse")
            }
        }
        if (ridePlanStore != null && ownState.activeContext?.savedRoute == null) {
            SavePlanInlineCard(
                ownNav = ownNav,
                defaultName = ownState.destination?.label.orEmpty(),
                savingPlan = savingPlan,
                onSavingPlanChange = onSavingPlanChange,
                planNameInput = planNameInput,
                onPlanNameChange = onPlanNameChange,
                planSaveMessage = planSaveMessage,
                onPlanSaveMessageChange = onPlanSaveMessageChange
            )
        }
    }
}

@Composable
private fun SavePlanInlineCard(
    ownNav: OwnNavigationController,
    defaultName: String,
    savingPlan: Boolean,
    onSavingPlanChange: (Boolean) -> Unit,
    planNameInput: String,
    onPlanNameChange: (String) -> Unit,
    planSaveMessage: String?,
    onPlanSaveMessageChange: (String?) -> Unit
) {
    if (savingPlan) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(
                    value = planNameInput,
                    onValueChange = onPlanNameChange,
                    label = { Text("Plan name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        val err = ownNav.savePlan(planNameInput)
                        onPlanSaveMessageChange(err ?: "Saved in your ride plans.")
                        if (err == null) onSavingPlanChange(false)
                    }) { Text("Save") }
                    TextButton(onClick = { onSavingPlanChange(false) }) { Text("Cancel") }
                }
            }
        }
    } else {
        TextButton(onClick = {
            onPlanNameChange(defaultName)
            onPlanSaveMessageChange(null)
            onSavingPlanChange(true)
        }) {
            Text("Save as a ride plan")
        }
    }
    planSaveMessage?.let {
        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun WaitingPlacesSection(
    inboxItems: List<IncomingItem>,
    incomingInbox: IncomingInbox,
    incomingLinkRouter: IncomingLinkRouter?,
    linkBannerMessage: String?,
    ownNav: OwnNavigationController
) {
    val waitingList = inboxItems.filter { it.status != IncomingStatus.RESERVED }
    linkBannerMessage?.let { msg ->
        Card(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(msg, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(onClick = { incomingLinkRouter?.clearMessage() }) { Text("OK") }
            }
        }
    }
    if (waitingList.isNotEmpty()) {
        Text("Waiting places", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            waitingList.forEach { item ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(item.label ?: "Shared place", fontWeight = FontWeight.Medium)
                            item.failureReason?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                        }
                        if (item.coordinate != null) {
                            TextButton(onClick = {
                                if (incomingLinkRouter != null) {
                                    incomingLinkRouter.openItem(item)
                                } else {
                                    ownNav.propose(item.coordinate, item.label ?: "Shared place", item.provenance)
                                }
                            }) { Text("Open") }
                        }
                        TextButton(onClick = { incomingInbox.remove(item.id) }) { Text("Discard") }
                    }
                }
            }
        }
    }
}

@Composable
private fun RideOverlaysAndDialogs(
    settings: RideSettings,
    ownNav: OwnNavigationController,
    ownState: OwnRideUiState,
    savedPlacesStore: SavedPlacesStore?,
    placeLookup: AndroidPlaceLookup,
    showConfirmSheet: Boolean,
    showRoundTripSheet: Boolean,
    onDismissRoundTrip: () -> Unit,
    showStopsSheet: Boolean,
    onDismissStops: () -> Unit,
    shortcutSetup: ShortcutTarget?,
    onDismissShortcut: () -> Unit,
    pendingModeSwitch: NavigationMode?,
    onDismissModeSwitch: () -> Unit,
    onSelectMode: (NavigationMode) -> Unit,
    showNotificationRationale: Boolean,
    onDismissNotificationRationale: () -> Unit,
    onAllowNotifications: () -> Unit
) {
    if (showConfirmSheet) {
        Surface(modifier = Modifier.fillMaxSize()) {
            DestinationConfirmationSheet(
                pending = ownState.pendingDestination!!,
                start = ownState.riderSample?.coordinate,
                savedPlacesStore = savedPlacesStore,
                placeLookup = placeLookup,
                isSimulating = settings.simulationMode,
                onConfirm = { lbl, fav, shortcut, stops ->
                    ownNav.confirmDestination(lbl, fav, shortcut, stops, savedPlacesStore)
                },
                onCancel = { ownNav.cancelDestination() }
            )
        }
    } else if (showRoundTripSheet) {
        Surface(modifier = Modifier.fillMaxSize()) {
            RoundTripScreen(
                loop = ownNav.loopCoordinator,
                onFind = { km, dir -> ownNav.findRoundTrips(km, dir) },
                onPick = { id, keep -> ownNav.rideRoundTrip(id, keep) },
                onDismiss = onDismissRoundTrip
            )
        }
    } else if (showStopsSheet) {
        Surface(modifier = Modifier.fillMaxSize()) {
            StopsEditorScreen(
                start = ownState.riderSample?.coordinate,
                destination = ownState.destination!!,
                initialStops = ownState.stops,
                placeLookup = placeLookup,
                savedPlacesStore = savedPlacesStore,
                onConfirm = { updated ->
                    onDismissStops()
                    ownNav.changeStops(updated)
                },
                onBack = onDismissStops
            )
        }
    } else if (shortcutSetup != null && savedPlacesStore != null) {
        Surface(modifier = Modifier.fillMaxSize()) {
            ShortcutSetupSheet(
                target = shortcutSetup,
                store = savedPlacesStore,
                placeLookup = placeLookup,
                onDismiss = onDismissShortcut
            )
        }
    }

    pendingModeSwitch?.let { target ->
        AlertDialog(
            onDismissRequest = onDismissModeSwitch,
            title = { Text("Switch navigation mode?") },
            text = {
                Text(
                    if (target == NavigationMode.GOOGLE_MAPS) {
                        "Switching to Google Maps mode ends your current ClusterNav session."
                    } else {
                        "Switching to ClusterNav stops Google Maps mode."
                    }
                )
            },
            confirmButton = {
                Button(onClick = {
                    onDismissModeSwitch()
                    onSelectMode(target)
                }) { Text("Switch") }
            },
            dismissButton = {
                TextButton(onClick = onDismissModeSwitch) { Text("Cancel") }
            }
        )
    }

    if (settings.navigationMode == NavigationMode.OWN_NAVIGATION && ownState.asksAboutFreeRide) {
        AlertDialog(
            onDismissRequest = { ownNav.dismissFreeRideQuestion() },
            title = { Text("Record this ride?") },
            text = {
                Text("Recording saves precise positions, times, speed and altitude on this phone, for this and later rides. Turn it off in History settings.")
            },
            confirmButton = {
                Button(onClick = { ownNav.startFreeRide(recording = true) }) {
                    Text("Record GPS track")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { ownNav.startFreeRide(recording = false) }) {
                        Text("Ride without recording")
                    }
                    TextButton(onClick = { ownNav.dismissFreeRideQuestion() }) {
                        Text("Cancel")
                    }
                }
            }
        )
    }

    if (settings.navigationMode == NavigationMode.OWN_NAVIGATION && showNotificationRationale && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        AlertDialog(
            onDismissRequest = {
                onDismissNotificationRationale()
                ownNav.startSelectedRoute()
            },
            title = { Text("Allow notifications") },
            text = {
                Text("Shows turn-by-turn directions on the Lock Screen and keeps the ride running in the background while your phone is locked.")
            },
            confirmButton = {
                Button(onClick = onAllowNotifications) {
                    Text("Allow")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    onDismissNotificationRationale()
                    ownNav.startSelectedRoute()
                }) {
                    Text("Not now")
                }
            }
        )
    }
}

@Composable
private fun PreRideReadyCard(
    routeReady: Boolean,
    routeLabel: String,
    positionReady: Boolean,
    positionLabel: String,
    bikeReady: Boolean,
    bikeLabel: String,
    audioReady: Boolean,
    audioLabel: String,
    onRouteClick: () -> Unit,
    onPositionClick: () -> Unit,
    onBikeClick: () -> Unit,
    onAudioClick: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusTile("Route", routeLabel, routeReady, Modifier.weight(1f).clickable(onClick = onRouteClick))
            StatusTile("Position", positionLabel, positionReady, Modifier.weight(1f).clickable(onClick = onPositionClick))
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusTile("Bike", bikeLabel, bikeReady, Modifier.weight(1f).clickable(onClick = onBikeClick))
            StatusTile("Audio", audioLabel, audioReady, Modifier.weight(1f).clickable(onClick = onAudioClick))
        }
    }
}

@Composable
private fun StatusTile(
    title: String,
    value: String,
    ok: Boolean,
    modifier: Modifier = Modifier
) {
    val semantic = LocalRideSemanticColors.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (ok) semantic.successContainer else MaterialTheme.colorScheme.surfaceVariant,
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text(title, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                value,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (ok) semantic.success else MaterialTheme.colorScheme.onSurface
            )
        }
    }
}
