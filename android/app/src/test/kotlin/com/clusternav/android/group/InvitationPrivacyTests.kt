package com.clusternav.android.group

import android.app.Application
import android.net.Uri
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.AppContainer
import com.clusternav.android.IntentHandlerTarget
import com.clusternav.android.MainActivity
import com.clusternav.android.ble.ScriptedBikeTransport
import com.clusternav.android.googlemaps.GoogleMapsBridge
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.navigation.FakeRawRouteEngine
import com.clusternav.android.navigation.FakeRoutingPackSource
import com.clusternav.android.navigation.OnDeviceRouter
import com.clusternav.android.navigation.OwnNavigationController
import com.clusternav.android.packs.OfflinePackStore
import com.clusternav.android.persistence.IncomingInbox
import com.clusternav.android.persistence.RecoveryStore
import com.clusternav.android.persistence.RideSettingsStore
import com.clusternav.android.places.AndroidPlaceLookup
import com.clusternav.android.places.IncomingLinkRouter
import com.clusternav.android.places.ShortLinkExpander
import com.clusternav.android.ui.ride.RideScreen
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.group.GroupInvite
import com.clusternav.core.group.GroupLink
import com.clusternav.core.guidance.DrivingSide
import com.clusternav.core.session.SessionCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Base64

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h915dp-xxhdpi")
class InvitationPrivacyTests {

    @get:Rule
    val composeRule = createComposeRule()

    private val secret = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(16) { (it + 1).toByte() })
    private val httpsInvite = "https://relay.example.com/join#$secret"
    private val deepInvite = "n250ride://group?relay=other.example.com#$secret"
    private val incompleteInvite = "https://relay.example.com/join#"

    private fun makeNav(app: Application, clock: ManualClock, scope: TestScope): Pair<OwnNavigationController, OfflinePackStore> {
        val dir = File(app.noBackupFilesDir, "inv-${System.nanoTime()}").apply { mkdirs() }
        val packs = OfflinePackStore(storageDir = dir, catalogueAddress = null, scope = scope)
        val router = OnDeviceRouter(FakeRoutingPackSource(FakeRawRouteEngine.sampleTiles(File(dir, "t"))), FakeRawRouteEngine(), scope)
        val coord = SessionCoordinator(clock)
        val nav = OwnNavigationController(
            context = app,
            clock = clock,
            location = AndroidLocationSource(app, clock),
            router = router,
            packs = packs,
            coordinator = coord,
            bikeLink = ScriptedBikeTransport(clock, coord),
            settingsStore = RideSettingsStore(app),
            recoveryStore = RecoveryStore(File(dir, "rec"), isEnabled = { false }),
            voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {}),
            scope = scope
        )
        return nav to packs
    }

    @Test
    fun invitationLinksNeverReachPlaceSearchOrIncomingInbox() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        var searchCalls = 0
        val lookup = AndroidPlaceLookup(app) { _, _ ->
            searchCalls++
            Result.success(emptyList())
        }
        val (nav, packs) = makeNav(app, clock, scope)
        val inbox = IncomingInbox(File(app.noBackupFilesDir, "inb-${System.nanoTime()}").apply { mkdirs() })
        val router = IncomingLinkRouter(inbox, nav, ShortLinkExpander(), clock, scope)

        try {
            // Direct lookup guard.
            for (candidate in listOf(httpsInvite, deepInvite, incompleteInvite)) {
                assertTrue(runBlocking { lookup.search(candidate) }.isFailure)
                assertFalse(router.handleSharedText(candidate))
            }
            assertEquals("Place search must never be called for invitations", 0, searchCalls)
            assertTrue(inbox.items.value.isEmpty())

            // RideScreen with NO relay (showGroupButton = false).
            composeRule.setContent {
                RideScreen(
                    settingsStore = RideSettingsStore(app),
                    ownNav = nav,
                    googleMapsBridge = GoogleMapsBridge(app, clock, SessionCoordinator(clock), { DrivingSide.LEFT }, scope),
                    packStore = packs,
                    placeLookup = lookup,
                    bikeLink = ScriptedBikeTransport(clock, SessionCoordinator(clock)),
                    onOpenOfflineMaps = {},
                    onOpenSettings = {},
                    onOpenRehearsal = {},
                    onOpenCredits = {},
                    onOpenBikeTab = {},
                    showGroupButton = false,
                    relayHost = null
                )
            }
            for (candidate in listOf(httpsInvite, deepInvite, incompleteInvite)) {
                composeRule.onNodeWithText("Search, coords or link").performTextReplacement(candidate)
                composeRule.onNodeWithContentDescription("Find destination").performClick()
                composeRule.waitForIdle()
            }
            assertEquals("RideScreen without relay must never send invites to place search", 0, searchCalls)
        } finally {
            nav.shutdown()
        }
    }

    @Test
    fun rideScreenWithRelayPassesParsedInviteToGroupSheetWithoutSearching() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        var searchCalls = 0
        var openedInvite: GroupLink? = null
        val lookup = AndroidPlaceLookup(app) { _, _ ->
            searchCalls++
            Result.success(emptyList())
        }
        val (nav, packs) = makeNav(app, clock, scope)
        try {
            composeRule.setContent {
                RideScreen(
                    settingsStore = RideSettingsStore(app),
                    ownNav = nav,
                    googleMapsBridge = GoogleMapsBridge(app, clock, SessionCoordinator(clock), { DrivingSide.LEFT }, scope),
                    packStore = packs,
                    placeLookup = lookup,
                    bikeLink = ScriptedBikeTransport(clock, SessionCoordinator(clock)),
                    onOpenOfflineMaps = {},
                    onOpenSettings = {},
                    onOpenRehearsal = {},
                    onOpenCredits = {},
                    onOpenBikeTab = {},
                    showGroupButton = true,
                    relayHost = "relay.example.com",
                    onOpenGroupInvite = { openedInvite = it }
                )
            }
            composeRule.onNodeWithText("Search, coords or link").performTextReplacement(httpsInvite)
            composeRule.onNodeWithContentDescription("Find destination").performClick()
            composeRule.waitForIdle()

            assertEquals(0, searchCalls)
            assertNotNull(openedInvite)
            assertTrue(openedInvite is GroupLink.Invitation)
            assertEquals(GroupInvite.fromSecretText(secret), (openedInvite as GroupLink.Invitation).invite)
        } finally {
            nav.shutdown()
        }
    }

    @Test
    fun n250rideGroupDeepLinkWithOtherRelayOpensJoinPromptWithWarningAndClosesOverlay() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val container = AppContainer(app, ManualClock(), relayHost = "mine.example.com")
        var openedGroup = false
        var closedOverlay = false
        MainActivity.dispatchDeepLink(
            Uri.parse(deepInvite),
            container,
            IntentHandlerTarget(
                onTab = {},
                onOpenGroup = { openedGroup = true },
                onCloseOverlay = { closedOverlay = true }
            )
        )
        assertTrue("Expected GroupSheet to open", openedGroup)
        assertTrue("Expected covering overlay to close", closedOverlay)
        assertEquals(GroupInvite.fromSecretText(secret), container.groupRide.ui.value.offeredInvite)
        val problem = container.groupRide.ui.value.inviteProblem
        assertNotNull("Expected other-relay warning", problem)
        assertTrue("Expected warning to mention other.example.com, got: $problem", problem!!.contains("other.example.com"))
        assertFalse("Must never auto-join", container.groupRide.ui.value.active)
    }

    @Test
    fun invitationsWithPortsAndTrailingSlashAreRecognisedAndNeverReachPlaceSearch() {
        val withPort = "https://relay.example:8443/join#$secret"
        val withPortSlash = "https://relay.example:8443/join/?x=1#$secret"
        val deepWithPort = "n250ride://group?relay=relay.example:8443#$secret"
        val deepWithEncodedPort = "n250ride://group?relay=relay.example%3A8443#$secret"
        val shapeOnly = "https://relay.example:8443/join/?x=1"

        for (raw in listOf(withPort, withPortSlash, deepWithPort, deepWithEncodedPort, shapeOnly)) {
            assertTrue("Expected looksLikeInvite == true for $raw", GroupLink.looksLikeInvite(raw))
        }
        // Per relay/test/vectors/group-vectors.json and iOS GroupInvite.swift, GroupLink.parse rejects :port.
        assertEquals(null, GroupLink.parse(withPort))

        val app = ApplicationProvider.getApplicationContext<Application>()
        var searchCalls = 0
        val lookup = AndroidPlaceLookup(app) { _, _ ->
            searchCalls++
            Result.success(emptyList())
        }
        for (raw in listOf(withPort, withPortSlash, deepWithPort, deepWithEncodedPort, shapeOnly)) {
            assertTrue("lookup.search must reject $raw", runBlocking { lookup.search(raw) }.isFailure)
        }
        assertEquals(0, searchCalls)

        // Dispatching an invitation with a port must report why it was rejected instead of dropping silently.
        val container = AppContainer(app, ManualClock(), relayHost = "relay.example")
        var openedGroup = false
        MainActivity.dispatchDeepLink(
            Uri.parse(withPort),
            container,
            IntentHandlerTarget(onTab = {}, onOpenGroup = { openedGroup = true }, onCloseOverlay = {})
        )
        assertTrue("Rejected port invitation should surface message in group sheet", openedGroup)
        val problem = container.groupRide.ui.value.inviteProblem
        assertNotNull("Expected explanation for port invitation", problem)
        assertTrue("Expected port explanation, got: $problem", problem!!.contains("port", ignoreCase = true))

        // RideScreen search bar also explains why port invitations aren't accepted.
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        val (nav, packs) = makeNav(app, clock, scope)
        try {
            composeRule.setContent {
                RideScreen(
                    settingsStore = RideSettingsStore(app),
                    ownNav = nav,
                    googleMapsBridge = GoogleMapsBridge(app, clock, SessionCoordinator(clock), { DrivingSide.LEFT }, scope),
                    packStore = packs,
                    placeLookup = lookup,
                    bikeLink = ScriptedBikeTransport(clock, SessionCoordinator(clock)),
                    onOpenOfflineMaps = {},
                    onOpenSettings = {},
                    onOpenRehearsal = {},
                    onOpenCredits = {},
                    onOpenBikeTab = {},
                    showGroupButton = true,
                    relayHost = "relay.example"
                )
            }
            composeRule.onNodeWithText("Search, coords or link").performTextReplacement(withPort)
            composeRule.onNodeWithContentDescription("Find destination").performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithText("Invitations with a port number aren't supported. Ask for a standard invitation link.").assertExists()
            assertEquals(0, searchCalls)
        } finally {
            nav.shutdown()
        }
    }
}
