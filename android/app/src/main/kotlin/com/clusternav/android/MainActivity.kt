package com.clusternav.android

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.Window
import android.view.WindowManager
import androidx.core.content.IntentCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.TwoWheeler
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.core.net.toUri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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

internal enum class MainTab(val label: String) {
    RIDE("Ride"),
    HISTORY("History"),
    BIKE("Bike"),
    DIAGNOSTICS("Diagnostics")
}

internal enum class SubScreen {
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
    HANDLEBAR_BUTTONS,
    NOTIFICATION_CONSENT,
    HAZARD_PACKS,
    CRASH_SAFETY,
    GARAGE,
    VAULT
}

internal data class IntentHandlerTarget(
    val onTab: (MainTab) -> Unit,
    val onOpenGroup: () -> Unit,
    val onCloseOverlay: () -> Unit = {}
)

internal fun previousSubScreen(
    current: SubScreen,
    handlebarReturn: SubScreen = SubScreen.SETTINGS,
    offlineMapsReturn: SubScreen = SubScreen.NONE,
    mapCreditsReturn: SubScreen = SubScreen.NONE
): SubScreen = when (current) {
    SubScreen.VOICE_PICKER, SubScreen.LICENCES, SubScreen.HAZARD_PACKS, SubScreen.CRASH_SAFETY -> SubScreen.SETTINGS
    SubScreen.GARAGE -> SubScreen.NONE
    SubScreen.VAULT -> SubScreen.GARAGE
    SubScreen.HANDLEBAR_BUTTONS -> handlebarReturn
    SubScreen.OFFLINE_MAPS -> offlineMapsReturn
    SubScreen.MAP_CREDITS -> mapCreditsReturn
    else -> SubScreen.NONE
}

class MainActivity : androidx.fragment.app.FragmentActivity() {
    private val container: AppContainer
        get() = (application as ClusterNavApplication).container

    private val requestedTab = MutableStateFlow<MainTab?>(null)
    private val requestedSub = MutableStateFlow<SubScreen?>(null)
    private val requestedGroupSheet = MutableStateFlow<Boolean?>(null)
    private var composeTextInputCount = 0
    private var pendingOnboardingIntent: Intent? = null
    private var pendingIncomingIntent: Intent? = null

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        lifecycleScope.launch {
            container.crashWatch.incident.collect { activeIncident ->
                val show = activeIncident != null
                setShowWhenLocked(show)
                setTurnScreenOn(show)
            }
        }
        syncGroupDynamicShortcut(this, container.groupRide.isAvailable)
        container.handlebarCoordinator.isTypingText = {
            composeTextInputCount > 0 || currentFocus is android.widget.EditText
        }
        pendingOnboardingIntent = savedInstanceState?.let {
            androidx.core.os.BundleCompat.getParcelable(it, KEY_PENDING_ONBOARDING_INTENT, Intent::class.java)
        }
        if (savedInstanceState == null && (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0) {
            if (intent.action != null && intent.action != Intent.ACTION_MAIN) {
                pendingIncomingIntent = Intent(intent)
                setIntent(Intent(this, MainActivity::class.java))
            }
        }
        setContent {
            RideTheme {
                androidx.compose.ui.platform.InterceptPlatformTextInput(
                    interceptor = { request, nextHandler ->
                        composeTextInputCount += 1
                        container.handlebarCoordinator.linkLost()
                        try {
                            nextHandler.startInputMethod(request)
                        } finally {
                            composeTextInputCount = (composeTextInputCount - 1).coerceAtLeast(0)
                            container.handlebarCoordinator.linkLost()
                        }
                    }
                ) {
                    AppShell(
                        container = container,
                        activityWindow = window,
                        requestedTab = requestedTab,
                        requestedSub = requestedSub,
                        requestedGroupSheet = requestedGroupSheet,
                        onOnboardingReady = { replayPendingOnboardingIntent() }
                    )
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        pendingOnboardingIntent?.let { outState.putParcelable(KEY_PENDING_ONBOARDING_INTENT, it) }
        super.onSaveInstanceState(outState)
    }

    private fun replayPendingOnboardingIntent() {
        val pending = pendingOnboardingIntent ?: return
        if (!container.settingsStore.settings.value.onboardingDone) return
        pendingOnboardingIntent = null
        if (handleIncomingIntent(pending)) {
            setIntent(Intent(this, MainActivity::class.java))
        }
    }

    override fun onStart() {
        super.onStart()
        container.isAppInForeground = true
        container.currentActivityRef = java.lang.ref.WeakReference(this)
        container.locationSource.setForeground(true)
        pendingIncomingIntent?.let { pending ->
            pendingIncomingIntent = null
            if (handleIncomingIntent(pending)) {
                setIntent(Intent(this, MainActivity::class.java))
            }
        }
        container.ownNavigation.ensureForegroundServiceIfNeeded()
        if (container.googleMapsBridge.isRunning.value && !com.clusternav.android.service.RideForegroundService.isRunning) {
            com.clusternav.android.service.RideForegroundService.start(this, "ClusterNav", "Google Maps guidance active")
        }
        container.documentVault.sceneChanged(active = true, background = false)
        container.crashWatch.refreshMotionStatus()
        container.crashWatch.catchUp()
        container.groupRide.checkConnection()
        container.bikeLink.connectRemembered(automatically = true)
    }

    override fun onStop() {
        container.handlebarCoordinator.linkLost()
        container.isAppInForeground = false
        container.locationSource.setForeground(false)
        container.documentVault.sceneChanged(active = false, background = true)
        if (container.currentActivityRef?.get() === this) {
            container.currentActivityRef = null
        }
        super.onStop()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) {
            container.handlebarCoordinator.linkLost()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (container.isAppInForeground) {
            if (handleIncomingIntent(intent)) {
                setIntent(Intent(this, MainActivity::class.java))
            }
        } else if (intent.action != null && intent.action != Intent.ACTION_MAIN) {
            pendingIncomingIntent = Intent(intent)
            setIntent(Intent(this, MainActivity::class.java))
        }
    }

    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (container.handlebarCoordinator.handleKeyEvent(event)) return true
        return super.dispatchKeyEvent(event)
    }

    private fun handleIncomingIntent(intent: Intent?): Boolean {
        intent ?: return false
        val action = intent.action ?: return false
        if (!container.settingsStore.settings.value.onboardingDone) {
            if (action != Intent.ACTION_MAIN) {
                pendingOnboardingIntent = Intent(intent)
            }
            return false
        }
        val target = IntentHandlerTarget(
            onTab = {
                requestedSub.value = SubScreen.NONE
                requestedGroupSheet.value = false
                requestedTab.value = it
            },
            onOpenGroup = {
                requestedSub.value = SubScreen.NONE
                requestedGroupSheet.value = true
            },
            onCloseOverlay = {
                requestedSub.value = SubScreen.NONE
                requestedGroupSheet.value = false
            }
        )
        return when (action) {
            "com.clusternav.android.SHORTCUT_HOME" -> {
                dispatchDeepLink("n250ride://home".toUri(), container, target)
                true
            }
            "com.clusternav.android.SHORTCUT_WORK" -> {
                dispatchDeepLink("n250ride://work".toUri(), container, target)
                true
            }
            "com.clusternav.android.SHORTCUT_FREE_RIDE" -> {
                dispatchDeepLink("n250ride://ride".toUri(), container, target)
                true
            }
            "com.clusternav.android.SHORTCUT_PARKED_BIKE" -> {
                dispatchDeepLink("n250ride://bike".toUri(), container, target)
                true
            }
            "com.clusternav.android.SHORTCUT_GROUP" -> {
                dispatchDeepLink("n250ride://group".toUri(), container, target)
                true
            }
            Intent.ACTION_SEND -> {
                val stream = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                if (stream != null && isGpxIntent(intent.type, stream)) {
                    importGpxFromUri(stream)
                    return true
                }
                val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return false
                consumeSharedText(text)
                true
            }
            Intent.ACTION_VIEW -> {
                val data = intent.data ?: return false
                if (data.scheme.equals("n250ride", ignoreCase = true)) {
                    dispatchDeepLink(data, container, target)
                    return true
                }
                if (isGpxIntent(intent.type, data)) {
                    importGpxFromUri(data)
                } else {
                    consumeSharedText(data.toString())
                }
                true
            }
            else -> false
        }
    }

    private fun isGpxIntent(mimeType: String?, uri: Uri): Boolean {
        val m = mimeType?.lowercase(java.util.Locale.ROOT).orEmpty()
        val path = uri.toString().lowercase(java.util.Locale.ROOT)
        return m in setOf("application/gpx+xml", "application/xml", "text/xml", "application/octet-stream") ||
            path.endsWith(".gpx")
    }

    private fun importGpxFromUri(uri: Uri) {
        requestedSub.value = SubScreen.NONE
        requestedGroupSheet.value = false
        requestedTab.value = MainTab.RIDE
        container.appScope.launch {
            val outcome = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                when (val read = com.clusternav.android.persistence.GpxUriReader.readBounded(contentResolver, uri)) {
                    is com.clusternav.android.persistence.GpxReadResult.TooLarge ->
                        com.clusternav.android.persistence.RouteLibrary.problemMessage(GPXFile.Problem.TooLarge()) to null
                    is com.clusternav.android.persistence.GpxReadResult.Unreadable ->
                        "That file couldn't be opened." to null
                    is com.clusternav.android.persistence.GpxReadResult.Ok -> {
                        val fallback = com.clusternav.android.ui.ride.gpxDisplayName(
                            contentResolver,
                            uri,
                            fallback = "Imported route"
                        )
                        null to (read.bytes to fallback)
                    }
                }
            }
            val (err, payload) = outcome
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                if (err != null) {
                    container.ownNavigation.setRouteMessage(err)
                } else if (payload != null) {
                    val (bytes, fallback) = payload
                    container.ownNavigation.importGpxBytes(bytes, fallback)
                }
            }
        }
    }

    private fun consumeSharedText(raw: String) {
        if (!container.settingsStore.settings.value.onboardingDone) return
        val bounded = MapLinkParser.boundedShareText(raw)
        if (GroupLink.looksLikeInvite(bounded)) {
            val group = GroupLink.parse(bounded, container.groupRide.relayHost.takeIf { it.isNotBlank() })
            if (group != null && container.groupRide.isAvailable) {
                container.groupRide.openInvite(group)
                requestedSub.value = SubScreen.NONE
                requestedGroupSheet.value = true
            } else {
                val reason = GroupLink.problemForUnparsedInvite(bounded)
                    ?: "Group rides aren't set up in this copy of the app."
                if (container.groupRide.isAvailable && group == null) {
                    container.groupRide.reportInviteProblem(reason)
                    requestedSub.value = SubScreen.NONE
                    requestedGroupSheet.value = true
                } else {
                    container.ownNavigation.setRouteMessage(reason)
                }
            }
            return
        }
        if (container.incomingLinkRouter.handleSharedText(bounded)) {
            val phase = container.ownNavigation.ui.value.phase
            val isIdleOwn = !container.googleMapsBridge.isRunning.value &&
                phase != com.clusternav.android.navigation.OwnRidePhase.NAVIGATING &&
                phase != com.clusternav.android.navigation.OwnRidePhase.FREE_RIDE &&
                phase != com.clusternav.android.navigation.OwnRidePhase.AT_STOP &&
                phase != com.clusternav.android.navigation.OwnRidePhase.ARRIVED
            if (isIdleOwn) {
                if (container.settingsStore.settings.value.navigationMode == com.clusternav.core.navigation.NavigationMode.GOOGLE_MAPS) {
                    container.setNavigationMode(com.clusternav.core.navigation.NavigationMode.OWN_NAVIGATION)
                }
                requestedSub.value = SubScreen.NONE
                requestedGroupSheet.value = false
                requestedTab.value = MainTab.RIDE
            }
        }
    }

    companion object {
        private const val KEY_PENDING_ONBOARDING_INTENT = "pending_onboarding_intent"

        internal fun dispatchDeepLink(uri: Uri, container: AppContainer, target: IntentHandlerTarget) {
            val ownRelay = container.groupRide.relayHost.takeIf { it.isNotBlank() }
            val rawUri = uri.toString()
            val inviteLink = GroupLink.parse(rawUri, ownRelay)
            if (inviteLink != null) {
                if (container.groupRide.isAvailable) {
                    container.groupRide.openInvite(inviteLink)
                    target.onCloseOverlay()
                    target.onOpenGroup()
                }
                return
            }
            if (GroupLink.looksLikeInvite(rawUri)) {
                val reason = GroupLink.problemForUnparsedInvite(rawUri)
                    ?: "That invitation link couldn't be read. Ask for it to be sent again."
                if (container.groupRide.isAvailable) {
                    container.groupRide.reportInviteProblem(reason)
                    target.onCloseOverlay()
                    target.onOpenGroup()
                } else {
                    container.ownNavigation.setRouteMessage(reason)
                }
                return
            }
            val host = uri.host?.lowercase(java.util.Locale.ROOT).orEmpty()
            val phase = container.ownNavigation.ui.value.phase
            val isBusy = container.googleMapsBridge.isRunning.value ||
                phase == com.clusternav.android.navigation.OwnRidePhase.NAVIGATING ||
                phase == com.clusternav.android.navigation.OwnRidePhase.FREE_RIDE ||
                phase == com.clusternav.android.navigation.OwnRidePhase.AT_STOP ||
                phase == com.clusternav.android.navigation.OwnRidePhase.ARRIVED
            fun switchToOwnIfIdle() {
                if (!isBusy && container.settingsStore.settings.value.navigationMode == com.clusternav.core.navigation.NavigationMode.GOOGLE_MAPS) {
                    container.setNavigationMode(com.clusternav.core.navigation.NavigationMode.OWN_NAVIGATION)
                }
            }
            when (host) {
                "home" -> {
                    target.onCloseOverlay()
                    target.onTab(MainTab.RIDE)
                    if (!isBusy) {
                        switchToOwnIfIdle()
                        container.savedPlacesStore.places.value.home?.let { home ->
                            container.ownNavigation.planTo(
                                RideDestination(coordinate = home.coordinate, label = home.label, provenance = DestinationProvenance.SAVED)
                            )
                        }
                    }
                }
                "work" -> {
                    target.onCloseOverlay()
                    target.onTab(MainTab.RIDE)
                    if (!isBusy) {
                        switchToOwnIfIdle()
                        container.savedPlacesStore.places.value.work?.let { work ->
                            container.ownNavigation.planTo(
                                RideDestination(coordinate = work.coordinate, label = work.label, provenance = DestinationProvenance.SAVED)
                            )
                        }
                    }
                }
                "bike" -> {
                    target.onCloseOverlay()
                    target.onTab(MainTab.BIKE)
                }
                "group" -> if (container.groupRide.isAvailable) {
                    target.onCloseOverlay()
                    target.onOpenGroup()
                }
                "ride" -> {
                    target.onCloseOverlay()
                    target.onTab(MainTab.RIDE)
                    if (!isBusy) {
                        switchToOwnIfIdle()
                        val records = container.settingsStore.settings.value.recordRideHistory ||
                            container.settingsStore.settings.value.recordGpsTracks
                        if (records) container.ownNavigation.startFreeRide() else container.ownNavigation.askAboutFreeRide()
                    }
                }
                "join" -> {
                    val frag = uri.fragment ?: return
                    val queryRelay = uri.getQueryParameter("relay")?.takeIf { it.isNotBlank() }
                    val candidate = if (queryRelay != null) {
                        "n250ride://group?relay=$queryRelay#$frag"
                    } else {
                        "https://${ownRelay ?: "relay.disabled.invalid"}/join#$frag"
                    }
                    val parsed = GroupLink.parse(candidate, ownRelay)
                    if (parsed != null && container.groupRide.isAvailable) {
                        container.groupRide.openInvite(parsed)
                        target.onCloseOverlay()
                        target.onOpenGroup()
                    }
                }
                "open" -> {
                    val ll = uri.getQueryParameter("ll")
                    val name = uri.getQueryParameter("name")?.trim().orEmpty()
                    val link = uri.getQueryParameter("link")
                    when {
                        !ll.isNullOrBlank() -> {
                            val parsed = com.clusternav.core.destinations.DestinationInputParser.parse(ll)
                            if (parsed is com.clusternav.core.destinations.DestinationParseResult.Success) {
                                val resolvedName = name.ifBlank { ll }
                                if (isBusy) {
                                    container.incomingInbox.add(
                                        com.clusternav.android.persistence.IncomingItem(
                                            text = uri.toString(),
                                            receivedAtMs = container.clock.wallNowMs,
                                            coordinate = parsed.coordinate,
                                            label = resolvedName,
                                            provenance = DestinationProvenance.SHARED
                                        ),
                                        nowMs = container.clock.wallNowMs
                                    )
                                } else {
                                    switchToOwnIfIdle()
                                    target.onCloseOverlay()
                                    container.ownNavigation.propose(
                                        coordinate = parsed.coordinate,
                                        label = resolvedName,
                                        provenance = DestinationProvenance.SHARED
                                    )
                                    target.onTab(MainTab.RIDE)
                                }
                            }
                        }
                        !link.isNullOrBlank() -> {
                            container.incomingLinkRouter.handleSharedText(link)
                            if (!isBusy) {
                                switchToOwnIfIdle()
                                target.onCloseOverlay()
                                target.onTab(MainTab.RIDE)
                            }
                        }
                    }
                }
            }
        }

        internal fun syncGroupDynamicShortcut(context: Context, available: Boolean) {
            runCatching {
                if (available) {
                    val intent = Intent(context, MainActivity::class.java).apply {
                        action = "com.clusternav.android.SHORTCUT_GROUP"
                    }
                    val info = ShortcutInfoCompat.Builder(context, "group")
                        .setShortLabel("Group ride")
                        .setLongLabel("Start or join a group ride")
                        .setIcon(IconCompat.createWithResource(context, android.R.drawable.ic_menu_share))
                        .setIntent(intent)
                        .build()
                    ShortcutManagerCompat.pushDynamicShortcut(context, info)
                } else {
                    ShortcutManagerCompat.removeDynamicShortcuts(context, listOf("group"))
                }
            }
        }
    }
}

@Composable
private fun AppShell(
    container: AppContainer,
    activityWindow: Window?,
    requestedTab: MutableStateFlow<MainTab?>,
    requestedSub: MutableStateFlow<SubScreen?>,
    requestedGroupSheet: MutableStateFlow<Boolean?>,
    onOnboardingReady: () -> Unit = {}
) {
    val settings by container.settingsStore.settings.collectAsStateWithLifecycle()
    LaunchedEffect(settings.onboardingDone) {
        if (settings.onboardingDone) {
            onOnboardingReady()
        }
    }
    val ownUi by container.ownNavigation.ui.collectAsStateWithLifecycle()
    val googleState by container.googleMapsBridge.state.collectAsStateWithLifecycle()
    val googleRunning by container.googleMapsBridge.isRunning.collectAsStateWithLifecycle()
    val groupState by container.groupRide.ui.collectAsStateWithLifecycle()
    val pendingTab by requestedTab.collectAsStateWithLifecycle()
    val pendingSub by requestedSub.collectAsStateWithLifecycle()
    val pendingGroup by requestedGroupSheet.collectAsStateWithLifecycle()
    val roadWarning by container.roadAlerts.current.collectAsStateWithLifecycle()
    val voiceOutputDescription by container.voiceGuide.outputDescription.collectAsStateWithLifecycle()
    val roadAlertBreakers by container.roadAlerts.speedBreakers.collectAsStateWithLifecycle()
    val roadAlertCameras by container.roadAlerts.speedCameras.collectAsStateWithLifecycle()
    val rememberedBikeId by container.bikeLink.rememberedBikeId.collectAsStateWithLifecycle()
    val rememberedBikeName by container.bikeLink.rememberedBikeName.collectAsStateWithLifecycle()
    val isAppInForeground by container.isAppInForegroundFlow.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(MainTab.RIDE) }
    var sub by rememberSaveable { mutableStateOf(SubScreen.NONE) }
    var handlebarReturnSub by rememberSaveable { mutableStateOf(SubScreen.SETTINGS) }
    var offlineMapsReturnSub by rememberSaveable { mutableStateOf(SubScreen.NONE) }
    var mapCreditsReturnSub by rememberSaveable { mutableStateOf(SubScreen.NONE) }
    var showGroupSheet by rememberSaveable { mutableStateOf(false) }

    val keepScreenOn = ownUi.phase == com.clusternav.android.navigation.OwnRidePhase.NAVIGATING ||
        ownUi.phase == com.clusternav.android.navigation.OwnRidePhase.FREE_RIDE ||
        (settings.navigationMode == com.clusternav.core.navigation.NavigationMode.GOOGLE_MAPS &&
            googleRunning &&
            googleState.state == com.clusternav.core.domain.NavigationState.Active)
    androidx.compose.runtime.DisposableEffect(activityWindow, keepScreenOn) {
        if (keepScreenOn) {
            activityWindow?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            activityWindow?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            activityWindow?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    val lockReason = remember(ownUi.phase, ownUi.isCalculating, googleRunning, googleState.state) {
        container.diagnosticsLockReason()
    }

    LaunchedEffect(pendingTab) {
        pendingTab?.let {
            tab = it
            requestedTab.value = null
        }
    }
    LaunchedEffect(pendingSub) {
        pendingSub?.let {
            sub = it
            requestedSub.value = null
        }
    }
    LaunchedEffect(pendingGroup) {
        pendingGroup?.let { open ->
            if (open) {
                sub = SubScreen.NONE
                showGroupSheet = true
            } else {
                showGroupSheet = false
            }
            requestedGroupSheet.value = null
        }
    }

    androidx.compose.runtime.DisposableEffect(container) {
        container.ownNavigation.onFreeRideSaved = { tab = MainTab.HISTORY }
        onDispose { container.ownNavigation.onFreeRideSaved = null }
    }

    if (!settings.onboardingDone) {
        var pendingOnboardingFinish by rememberSaveable { mutableStateOf(false) }
        val onboardingLocationLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.RequestMultiplePermissions()
        ) {
            container.ownNavigation.onLocationPermissionChanged()
            if (pendingOnboardingFinish) {
                pendingOnboardingFinish = false
                container.settingsStore.update { it.copy(onboardingDone = true) }
            }
        }
        OnboardingScreen(
            onFinished = { container.settingsStore.update { it.copy(onboardingDone = true) } },
            onRequestLocationPermissions = { done ->
                if (container.locationSource.hasFinePermission()) {
                    done()
                } else {
                    pendingOnboardingFinish = true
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

    LaunchedEffect(tab, settings.showDiagnosticsTab) {
        if (tab == MainTab.DIAGNOSTICS && !settings.showDiagnosticsTab) {
            tab = MainTab.RIDE
        }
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

    val hazardMarkers = remember(groupState.hazards) {
        groupState.hazards.map { pin ->
            com.clusternav.android.map.MapPin(
                id = "hazard-${pin.id}",
                coordinate = pin.at,
                title = pin.kind.wireValue.replaceFirstChar { it.titlecase(java.util.Locale.ROOT) },
                symbol = "hazard"
            )
        }
    }

    val inCockpit = settings.navigationMode == com.clusternav.core.navigation.NavigationMode.OWN_NAVIGATION &&
        ownUi.cockpitMode &&
        ownUi.phase == com.clusternav.android.navigation.OwnRidePhase.NAVIGATING
    val garageBikes by container.garageStore.bikes.collectAsStateWithLifecycle()
    val garageDueCount = remember(garageBikes, ownUi.phase) {
        container.garageStore.dueCount(container.clock.wallNowMs)
    }

    val crashIncident by container.crashWatch.incident.collectAsStateWithLifecycle()
    val emergencyDetails by container.crashEmergencyStore.details.collectAsStateWithLifecycle()
    val crashNotifProblem by container.crashWatch.notificationProblem.collectAsStateWithLifecycle()
    LaunchedEffect(crashIncident != null) {
        if (crashIncident != null) showGroupSheet = false
    }

    val isDarkActiveChrome = sub == SubScreen.NONE &&
        settings.navigationMode == com.clusternav.core.navigation.NavigationMode.OWN_NAVIGATION &&
        ownUi.phase in setOf(
            com.clusternav.android.navigation.OwnRidePhase.NAVIGATING,
            com.clusternav.android.navigation.OwnRidePhase.AT_STOP,
            com.clusternav.android.navigation.OwnRidePhase.ARRIVED,
            com.clusternav.android.navigation.OwnRidePhase.FREE_RIDE
        )
    val systemDark = androidx.compose.foundation.isSystemInDarkTheme()
    val effectiveDarkBars = systemDark || (crashIncident == null && sub == SubScreen.NONE && (isDarkActiveChrome || inCockpit))
    val hostView = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.SideEffect {
        activityWindow?.let { win ->
            val controller = androidx.core.view.WindowCompat.getInsetsController(win, hostView)
            controller.isAppearanceLightStatusBars = !effectiveDarkBars
            controller.isAppearanceLightNavigationBars = !effectiveDarkBars
        }
    }
    val containerWidthDp = with(androidx.compose.ui.platform.LocalDensity.current) {
        androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width.toDp()
    }
    val useRail = containerWidthDp >= 600.dp
    val coverInteraction = remember { MutableInteractionSource() }

    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = if (sub != SubScreen.NONE || inCockpit || crashIncident != null) {
                Modifier.fillMaxSize().clearAndSetSemantics {}
            } else {
                Modifier.fillMaxSize()
            }
        ) {
            RideTheme(darkTheme = isDarkActiveChrome || androidx.compose.foundation.isSystemInDarkTheme()) {
                Scaffold(
                    bottomBar = {
                        if (!useRail) {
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
                                    icon = {
                                        if (garageDueCount > 0) {
                                            androidx.compose.material3.BadgedBox(
                                                badge = { androidx.compose.material3.Badge { Text("$garageDueCount") } }
                                            ) { Icon(Icons.Rounded.TwoWheeler, contentDescription = null) }
                                        } else {
                                            Icon(Icons.Rounded.TwoWheeler, contentDescription = null)
                                        }
                                    },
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
                    }
                ) { padding ->
                    Row(modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                        if (useRail) {
                            NavigationRail {
                                NavigationRailItem(
                                    selected = tab == MainTab.RIDE,
                                    onClick = { tab = MainTab.RIDE },
                                    icon = { Icon(Icons.Rounded.Navigation, contentDescription = null) },
                                    label = { Text(MainTab.RIDE.label) }
                                )
                                NavigationRailItem(
                                    selected = tab == MainTab.HISTORY,
                                    onClick = { tab = MainTab.HISTORY },
                                    icon = { Icon(Icons.Rounded.History, contentDescription = null) },
                                    label = { Text(MainTab.HISTORY.label) }
                                )
                                NavigationRailItem(
                                    selected = tab == MainTab.BIKE,
                                    onClick = { tab = MainTab.BIKE },
                                    icon = {
                                        if (garageDueCount > 0) {
                                            androidx.compose.material3.BadgedBox(
                                                badge = { androidx.compose.material3.Badge { Text("$garageDueCount") } }
                                            ) { Icon(Icons.Rounded.TwoWheeler, contentDescription = null) }
                                        } else {
                                            Icon(Icons.Rounded.TwoWheeler, contentDescription = null)
                                        }
                                    },
                                    label = { Text(MainTab.BIKE.label) }
                                )
                                if (settings.showDiagnosticsTab) {
                                    NavigationRailItem(
                                        selected = tab == MainTab.DIAGNOSTICS,
                                        onClick = { tab = MainTab.DIAGNOSTICS },
                                        icon = { Icon(Icons.Rounded.Build, contentDescription = null) },
                                        label = { Text(MainTab.DIAGNOSTICS.label) }
                                    )
                                }
                            }
                        }
                        Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                            when (tab) {
                                MainTab.RIDE -> RideScreen(
                    isVisible = sub == SubScreen.NONE,
                    settingsStore = container.settingsStore,
                    ownNav = container.ownNavigation,
                    googleMapsBridge = container.googleMapsBridge,
                    packStore = container.packStore,
                    placeLookup = container.placeLookup,
                    bikeLink = container.bikeLink,
                    onOpenOfflineMaps = {
                        offlineMapsReturnSub = SubScreen.NONE
                        sub = SubScreen.OFFLINE_MAPS
                    },
                    onOpenSettings = { sub = SubScreen.SETTINGS },
                    onOpenRehearsal = { sub = SubScreen.REHEARSAL },
                    onOpenCredits = {
                        mapCreditsReturnSub = SubScreen.NONE
                        sub = SubScreen.MAP_CREDITS
                    },
                    onOpenBikeTab = { tab = MainTab.BIKE },
                    onOpenNotificationConsent = { sub = SubScreen.NOTIFICATION_CONSENT },
                    onOpenGroupSheet = { showGroupSheet = true },
                    onSelectMode = { mode -> container.setNavigationMode(mode) },
                    savedPlacesStore = container.savedPlacesStore,
                    incomingInbox = container.incomingInbox,
                    incomingLinkRouter = container.incomingLinkRouter,
                    routeLibrary = container.routeLibrary,
                    ridePlanStore = container.ridePlanStore,
                    groupFriendMarkers = friendMarkers,
                    groupHazardMarkers = hazardMarkers,
                    showGroupButton = container.groupRide.isAvailable,
                    onMarkHazard = if (groupState.active) { kind -> container.groupRide.markHazard(kind) } else null,
                    roadWarning = roadWarning,
                    garageDueCount = garageDueCount,
                    onOpenGarage = { sub = SubScreen.GARAGE },
                    relayHost = container.groupRide.relayHost.takeIf { it.isNotBlank() },
                    onOpenGroupInvite = { link ->
                        container.groupRide.openInvite(link)
                        sub = SubScreen.NONE
                        showGroupSheet = true
                    },
                    suppressModals = crashIncident != null
                )
                MainTab.HISTORY -> HistoryScreen(
                    historyStore = container.historyStore,
                    trackStore = container.trackStore,
                    routeLibrary = container.routeLibrary,
                    settingsStore = container.settingsStore,
                    onSetRememberDestinations = { container.setRememberDestinations(it) },
                    onSetRecordRideHistory = { container.setRecordRideHistory(it) },
                    onSetRecordGpsTracks = { container.setRecordGpsTracks(it) }
                )
                MainTab.BIKE -> BikeScreen(
                    bikeLink = container.bikeLink,
                    coordinator = container.coordinator,
                    reportsStore = container.bikeReportsStore,
                    onOpenBikeCheck = { sub = SubScreen.BIKE_CHECK },
                    onOpenUnsupportedReport = { sub = SubScreen.UNSUPPORTED_REPORT },
                    onOpenHandlebarButtons = {
                        handlebarReturnSub = SubScreen.NONE
                        sub = SubScreen.HANDLEBAR_BUTTONS
                    },
                    onOpenGarage = { sub = SubScreen.GARAGE },
                    garageDueCount = garageDueCount,
                    extraFooter = {
                        ParkedBikeSection(
                            parkedStore = container.parkedBikeStore,
                            locationSource = container.locationSource,
                            settingsStore = container.settingsStore,
                            clock = container.clock,
                            coordinator = container.parkedBikeCoordinator
                        )
                    }
                )
                MainTab.DIAGNOSTICS -> DiagnosticsScreen(
                    bikeLink = container.bikeLink,
                    coordinator = container.coordinator,
                    diagnosticsLog = container.diagnosticsLog,
                    googleMapsBridge = container.googleMapsBridge,
                    lockReason = lockReason,
                    onOpenConsole = { sub = SubScreen.BT_CONSOLE },
                    onOpenChecklist = { sub = SubScreen.MANUAL_CHECKLIST }
                )
                            }
                        }
                    }
                }
            }
        }

        if (inCockpit) {
            Box(
                modifier = if (crashIncident != null) {
                    Modifier.fillMaxSize().clearAndSetSemantics {}
                } else {
                    Modifier.fillMaxSize()
                }
            ) {
                com.clusternav.android.ui.ride.CockpitView(
                    state = ownUi,
                    onExit = { container.ownNavigation.setCockpitMode(false) },
                    onEndRide = { container.ownNavigation.endRide() },
                    showGroupButton = container.groupRide.isAvailable,
                    onOpenGroup = { showGroupSheet = true },
                    onMarkHazard = if (groupState.active) { kind -> container.groupRide.markHazard(kind) } else null,
                    roadWarning = roadWarning,
                    suppressModals = crashIncident != null
                )
            }
        }

        if (sub != SubScreen.NONE) {
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .let { if (crashIncident != null) it.clearAndSetSemantics {} else it }
                    .clickable(indication = null, interactionSource = coverInteraction) {}
            ) {
                when (sub) {
                    SubScreen.BIKE_CHECK -> BikeSetupScreen(
                        bikeLink = container.bikeLink,
                        coordinator = container.coordinator,
                        reportsStore = container.bikeReportsStore,
                        lockReason = lockReason,
                        onBack = { sub = SubScreen.NONE }
                    )
                    SubScreen.UNSUPPORTED_REPORT -> DashboardReportScreen(onBack = { sub = SubScreen.NONE })
                    SubScreen.BT_CONSOLE -> BluetoothConsoleScreen(
                        bikeLink = container.bikeLink,
                        coordinator = container.coordinator,
                        lockReason = lockReason,
                        onBack = { sub = SubScreen.NONE }
                    )
                    SubScreen.MANUAL_CHECKLIST -> ManualChecklistScreen(
                        bikeLink = container.bikeLink,
                        coordinator = container.coordinator,
                        lockReason = lockReason,
                        onBack = { sub = SubScreen.NONE }
                    )
                    SubScreen.OFFLINE_MAPS -> OfflineMapsScreen(
                        store = container.packStore,
                        router = container.router,
                        onBack = { sub = offlineMapsReturnSub }
                    )
                    SubScreen.SETTINGS -> {
                        var packCount by remember { mutableIntStateOf(0) }
                        LaunchedEffect(Unit) {
                            packCount = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                runCatching { container.hazardPackStore.installedPacks().size }.getOrDefault(0)
                            }
                        }
                        RideSettingsScreen(
                            settingsStore = container.settingsStore,
                            diagnosticsLog = container.diagnosticsLog,
                            onSettingsChanged = { container.ownNavigation.syncVoiceConfig() },
                            onOpenOfflineMaps = {
                                offlineMapsReturnSub = SubScreen.SETTINGS
                                sub = SubScreen.OFFLINE_MAPS
                            },
                            onOpenVoicePicker = { sub = SubScreen.VOICE_PICKER },
                            onOpenCredits = {
                                mapCreditsReturnSub = SubScreen.SETTINGS
                                sub = SubScreen.MAP_CREDITS
                            },
                            onOpenLicences = { sub = SubScreen.LICENCES },
                            onOpenHandlebarButtons = {
                                handlebarReturnSub = SubScreen.SETTINGS
                                sub = SubScreen.HANDLEBAR_BUTTONS
                            },
                            onSetRecoveryEnabled = { container.setRecoveryEnabled(it) },
                            onSetRememberDestinations = { container.setRememberDestinations(it) },
                            onSetRecordRideHistory = { container.setRecordRideHistory(it) },
                            onSetRecordGpsTracks = { container.setRecordGpsTracks(it) },
                            onRoutePreferencesChanged = { tolls, highways ->
                                container.ownNavigation.updateRoutePreferences(tolls, highways)
                            },
                            onRouteStyleChanged = { curviness, prefersPaved ->
                                container.ownNavigation.updateRouteStyle(curviness, prefersPaved)
                            },
                            canPreferPaved = true,
                            onSetAnnouncesArrivals = { container.groupRide.setAnnouncesArrivals(it) },
                            voiceOutputDescription = voiceOutputDescription,
                            roadAlertBreakers = roadAlertBreakers,
                            roadAlertCameras = roadAlertCameras,
                            hazardPackCount = packCount,
                            onSetRoadAlertBreakers = { container.roadAlerts.setSpeedBreakers(it) },
                            onSetRoadAlertCameras = { container.roadAlerts.setSpeedCameras(it) },
                            onOpenHazardPacks = { sub = SubScreen.HAZARD_PACKS },
                            onOpenCrashSafety = { sub = SubScreen.CRASH_SAFETY },
                            canToggleSimulation = ownUi.phase == com.clusternav.android.navigation.OwnRidePhase.IDLE &&
                                !groupState.active &&
                                !container.googleMapsBridge.isRunning.collectAsStateWithLifecycle().value,
                            onBack = { sub = SubScreen.NONE }
                        )
                    }
                    SubScreen.HAZARD_PACKS -> com.clusternav.android.ui.settings.HazardPacksScreen(
                        store = container.hazardPackStore,
                        onChange = { container.roadAlerts.invalidate() },
                        onBack = { sub = SubScreen.SETTINGS }
                    )
                    SubScreen.CRASH_SAFETY -> com.clusternav.android.ui.safety.CrashSafetySettingsScreen(
                        crashWatch = container.crashWatch,
                        emergencyStore = container.crashEmergencyStore,
                        isRiding = ownUi.phase in setOf(
                            com.clusternav.android.navigation.OwnRidePhase.NAVIGATING,
                            com.clusternav.android.navigation.OwnRidePhase.FREE_RIDE
                        ),
                        onBack = { sub = SubScreen.SETTINGS }
                    )
                    SubScreen.GARAGE -> com.clusternav.android.ui.garage.GarageScreen(
                        store = container.garageStore,
                        reminders = container.garageReminders,
                        rememberedBikeId = rememberedBikeId,
                        rememberedBikeName = rememberedBikeName,
                        onOpenVault = { sub = SubScreen.VAULT },
                        onBack = { sub = SubScreen.NONE }
                    )
                    SubScreen.VAULT -> com.clusternav.android.ui.vault.VaultScreen(
                        vault = container.documentVault,
                        isSceneActive = isAppInForeground,
                        onBack = { sub = SubScreen.GARAGE }
                    )
                    SubScreen.VOICE_PICKER -> VoicePickerScreen(
                        voice = container.voiceGuide,
                        settingsStore = container.settingsStore,
                        onBack = { sub = SubScreen.SETTINGS }
                    )
                    SubScreen.LICENCES -> LicenceScreen(onBack = { sub = SubScreen.SETTINGS })
                    SubScreen.MAP_CREDITS -> MapCreditsScreen(onBack = { sub = mapCreditsReturnSub })
                    SubScreen.REHEARSAL -> RouteRehearsalScreen(
                        steps = container.ownNavigation.rehearsalSteps(),
                        voiceStyle = settings.voiceStyle,
                        language = container.voiceGuide.currentLanguage,
                        onHearCue = { container.voiceGuide.preview(it) },
                        onBack = { sub = SubScreen.NONE }
                    )
                    SubScreen.HANDLEBAR_BUTTONS -> HandlebarButtonsScreen(
                        coordinator = container.handlebarCoordinator,
                        includeDashboardButtons = true,
                        onBack = { sub = handlebarReturnSub }
                    )
                    SubScreen.NOTIFICATION_CONSENT -> NotificationAccessConsentScreen(
                        onAgreeAndOpenSettings = {
                            container.settingsStore.update { it.copy(notificationConsentAccepted = true) }
                            sub = SubScreen.NONE
                            runCatching {
                                container.appContext.startActivity(
                                    Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        },
                        onDecline = { sub = SubScreen.NONE }
                    )
                    SubScreen.NONE -> Unit
                }
            }
        }
    }

    BackHandler(enabled = sub != SubScreen.NONE) {
        sub = previousSubScreen(sub, handlebarReturnSub, offlineMapsReturnSub, mapCreditsReturnSub)
    }

    if (showGroupSheet && container.groupRide.isAvailable && crashIncident == null) {
        val googleRunning by container.googleMapsBridge.isRunning.collectAsStateWithLifecycle()
        val allowGroupNavigation = !googleRunning && ownUi.phase !in setOf(
            com.clusternav.android.navigation.OwnRidePhase.NAVIGATING,
            com.clusternav.android.navigation.OwnRidePhase.FREE_RIDE,
            com.clusternav.android.navigation.OwnRidePhase.AT_STOP,
            com.clusternav.android.navigation.OwnRidePhase.ARRIVED,
            com.clusternav.android.navigation.OwnRidePhase.CONFIRMING
        )
        GroupSheet(
            controller = container.groupRide,
            onDismiss = { showGroupSheet = false },
            onFollowSharedPlan = if (allowGroupNavigation) {
                { plan ->
                    val dest = plan.places.lastOrNull() ?: return@GroupSheet
                    val stops = plan.places.dropLast(1).map {
                        RideDestination(coordinate = it.at, label = it.label, provenance = DestinationProvenance.SHARED)
                    }
                    if (settings.navigationMode == com.clusternav.core.navigation.NavigationMode.GOOGLE_MAPS) {
                        container.setNavigationMode(com.clusternav.core.navigation.NavigationMode.OWN_NAVIGATION)
                    }
                    container.ownNavigation.planTo(
                        destination = RideDestination(coordinate = dest.at, label = dest.label, provenance = DestinationProvenance.SHARED),
                        stops = stops
                    )
                    tab = MainTab.RIDE
                }
            } else {
                null
            },
            currentDestination = ownUi.destination?.let { it.coordinate to it.label },
            currentRoutePlaces = buildList {
                ownUi.stops.forEach { add(it.coordinate to it.label) }
                ownUi.destination?.let { add(it.coordinate to it.label) }
            },
            onRideToMeet = if (allowGroupNavigation) {
                { coord ->
                    if (settings.navigationMode == com.clusternav.core.navigation.NavigationMode.GOOGLE_MAPS) {
                        container.setNavigationMode(com.clusternav.core.navigation.NavigationMode.OWN_NAVIGATION)
                    }
                    container.ownNavigation.propose(coord, "Meeting point", DestinationProvenance.SHARED)
                    tab = MainTab.RIDE
                }
            } else {
                null
            }
        )
    }

    crashIncident?.let { activeIncident ->
        androidx.compose.ui.window.Dialog(
            onDismissRequest = {},
            properties = androidx.compose.ui.window.DialogProperties(
                dismissOnBackPress = false,
                dismissOnClickOutside = false,
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false
            )
        ) {
            com.clusternav.android.ui.safety.CrashAlertScreen(
                incident = activeIncident,
                emergencyDetails = emergencyDetails,
                notificationProblem = crashNotifProblem,
                groupActive = groupState.active,
                onOkay = { container.crashWatch.okay(activeIncident.id) },
                onRequestGroupHelp = { container.crashWatch.requestHelp(activeIncident.id) }
            )
        }
    }
}
