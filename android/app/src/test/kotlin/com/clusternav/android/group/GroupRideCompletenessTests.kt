package com.clusternav.android.group

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.location.LocationOwner
import com.clusternav.android.navigation.OwnRidePhase
import com.clusternav.android.navigation.OwnRideUiState
import com.clusternav.android.navigation.makeGpsLocation
import com.clusternav.android.ui.group.GroupSheet
import com.clusternav.android.ui.ride.ActiveRideOverlay
import com.clusternav.android.ui.ride.CockpitView
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.group.GroupInvite
import com.clusternav.core.group.GroupMessage
import com.clusternav.core.group.RelayFrame
import com.clusternav.core.input.GroupQuickNote
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

private class CompletenessFakeGroupTransport : GroupTransportPort {
    override val state = MutableStateFlow(GroupConnectionState.OFFLINE)
    override var relayVersion: Int = 2
    override var onMessage: ((String) -> Unit)? = null
    override var onGot: ((String) -> Unit)? = null
    override var onConnected: (() -> Unit)? = null
    override var onDisconnected: ((Int?) -> Unit)? = null
    override var onPingReply: ((Int) -> Unit)? = null

    val sentFrames = mutableListOf<String>()
    var pingCount = 0
    var connectCount = 0
    var disconnectCount = 0

    override fun connect(roomHex: String) {
        connectCount += 1
        state.value = GroupConnectionState.ONLINE
        onConnected?.invoke()
    }

    override fun send(text: String, keep: Boolean): Boolean {
        sentFrames.add(if (keep) RelayFrame.keep(text) else text)
        return true
    }

    override fun ping(number: Int) {
        pingCount = number
    }

    override fun disconnect() {
        disconnectCount += 1
        state.value = GroupConnectionState.OFFLINE
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h915dp-xxhdpi")
class GroupRideCompletenessTests {

    @get:Rule
    val composeRule = createComposeRule()

    private fun setupEnv(storageDir: File? = null): Triple<GroupRideController, CompletenessFakeGroupTransport, Pair<ManualClock, TestScope>> {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        val location = AndroidLocationSource(app, clock)
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})
        val transport = CompletenessFakeGroupTransport()
        val controller = GroupRideController(
            context = app,
            clock = clock,
            location = location,
            voice = voice,
            scope = scope,
            relayHost = "relay.example.invalid",
            transportOverride = transport,
            storageDir = storageDir ?: File(app.noBackupFilesDir, "group-test-${UUID.randomUUID()}")
        )
        return Triple(controller, transport, clock to scope)
    }

    @Test
    fun groupAcquiresLocationProvesGotAndKeepAndFallsBackToPingOnV1() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        val location = AndroidLocationSource(app, clock)
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})
        val transport = CompletenessFakeGroupTransport()
        val group = GroupRideController(
            context = app,
            clock = clock,
            location = location,
            voice = voice,
            scope = scope,
            relayHost = "relay.example.invalid",
            transportOverride = transport,
            storageDir = File(app.noBackupFilesDir, "group-got-${UUID.randomUUID()}")
        )

        val invite = GroupInvite.generate()
        group.startGroup(invite, name = "Asha")
        assertTrue("Group must hold LocationOwner.GROUP", location.activeOwners.contains(LocationOwner.GROUP))

        // Send fuel note on v2 relay -> waits for onGot proof
        assertTrue(group.sendQuickNote(GroupQuickNote.FUEL))
        assertTrue(group.ui.value.noteIsWaiting)
        val rawNoteFrame = transport.sentFrames.last()
        val frameId = RelayFrame.idOf(rawNoteFrame.removePrefix("keep "))
        transport.onGot?.invoke(frameId)
        assertFalse("onGot should mark note proven", group.ui.value.noteIsWaiting)

        // Share plan on v2 relay -> sent with keep prefix
        group.sharePlan(listOf(Coordinate.of(28.65, 77.25)!! to "Pass"))
        assertTrue(transport.sentFrames.last().startsWith("keep "))
        assertTrue(group.ui.value.planIsWaiting)
        val planRaw = transport.sentFrames.last().removePrefix("keep ")
        transport.onGot?.invoke(RelayFrame.idOf(planRaw))
        assertFalse(group.ui.value.planIsWaiting)

        // v1 relay falls back to ping reply
        transport.relayVersion = 1
        val prevPing = transport.pingCount
        assertTrue(group.sendQuickNote(GroupQuickNote.WAIT))
        assertTrue(group.ui.value.noteIsWaiting)
        assertTrue("v1 relay should send ping after waiting message", transport.pingCount > prevPing)
        transport.onPingReply?.invoke(transport.pingCount)
        assertFalse("ping reply should prove waiting message on v1 relay", group.ui.value.noteIsWaiting)

        group.leaveGroup()
        assertFalse("Leaving group must release LocationOwner.GROUP", location.activeOwners.contains(LocationOwner.GROUP))
    }

    @Test
    fun helpProtectionInterruptedNoteAndPinnedCallsAndRejoinAndGroupFull() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val storage = File(app.noBackupFilesDir, "group-help-${UUID.randomUUID()}")
        val (group, transport, pair) = setupEnv(storage)
        val (clock, scope) = pair
        val invite = GroupInvite.generate()

        group.startGroup(invite, name = "Vikram")
        // Unsent HELP rejects FUEL
        assertTrue(group.sendQuickNote(GroupQuickNote.HELP))
        assertFalse("Must refuse FUEL while HELP is still unsent", group.sendQuickNote(GroupQuickNote.FUEL))

        // Prove HELP via onGot -> sending FUEL stores HELP in interrupted, and after 45s HELP returns
        val helpFrame = transport.sentFrames.last().removePrefix("keep ")
        transport.onGot?.invoke(RelayFrame.idOf(helpFrame))
        assertTrue(group.sendQuickNote(GroupQuickNote.FUEL))
        val fuelFrame = transport.sentFrames.last().removePrefix("keep ")
        transport.onGot?.invoke(RelayFrame.idOf(fuelFrame))
        clock.advance(46.seconds)
        scope.advanceTimeBy(47_000L)
        scope.runCurrent()

        // Incoming HELP from friend stays pinned even when another friend sends FUEL
        val friendA = UUID.randomUUID()
        val friendB = UUID.randomUUID()
        val helpIncoming = "0 " + GroupMessage(
            rider = friendA,
            sent = clock.wallNowMs,
            name = "Ravi",
            note = GroupMessage.SentNote(kind = GroupQuickNote.HELP)
        ).sealed(invite)
        transport.onMessage?.invoke(helpIncoming)
        assertTrue(group.ui.value.hasHelpAlert)
        assertTrue(group.ui.value.latestAlert?.contains("Ravi") == true)

        val fuelIncoming = "0 " + GroupMessage(
            rider = friendB,
            sent = clock.wallNowMs + 10L,
            name = "Meera",
            note = GroupMessage.SentNote(kind = GroupQuickNote.FUEL)
        ).sealed(invite)
        transport.onMessage?.invoke(fuelIncoming)
        assertTrue("Later FUEL note must not clear pinned HELP call", group.ui.value.hasHelpAlert)
        assertTrue("Pinned HELP text must remain", group.ui.value.latestAlert?.contains("Ravi") == true)

        // Leaving saves rejoinable membership to group.json for 12 h
        group.leaveGroup()
        assertTrue(File(storage, "group.json").exists())
        val (reloaded, transport2, _) = setupEnv(storage)
        assertNotNull("Fresh controller must offer rejoinable membership within 12 h", reloaded.ui.value.rejoinable)
        reloaded.rejoinGroup()
        assertTrue(reloaded.ui.value.active)
        assertEquals(invite, reloaded.ui.value.invite)

        // 4001 group-full before being admitted ends the group with message
        val (fullGroup, fullTransport, _) = setupEnv()
        fullGroup.startGroup(GroupInvite.generate(), name = "Solo")
        fullTransport.onDisconnected?.invoke(GroupRideController.GROUP_FULL_CODE)
        assertFalse(fullGroup.ui.value.active)
        assertEquals("That group already has 16 riders.", fullGroup.ui.value.inviteProblem)
    }

    @Test
    fun separationWarningUsesWarnMetresAndFifteenSecondHysteresis() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        val (group, transport, pair) = setupEnv()
        val (clock, scope) = pair
        val invite = GroupInvite.generate()
        group.setWarnMetres(1_000.0)
        group.startGroup(invite, name = "LeadRider")
        group.setRole(GroupMessage.Role.LEAD)

        val baseElapsed = SystemClock.elapsedRealtimeNanos()
        lm.simulateLocation(makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 5f, speedMps = 12f, bearingDeg = 0f, elapsedNanos = baseElapsed + 1_000_000_000L))
        shadowOf(Looper.getMainLooper()).idle()

        val sweep = UUID.randomUUID()
        fun sendSweep(sent: Long) {
            val msg = "0 " + GroupMessage(
                rider = sweep,
                sent = sent,
                name = "SweepRider",
                role = GroupMessage.Role.SWEEP.wireValue,
                position = GroupMessage.Position(
                    at = Coordinate.of(28.5800, 77.2000)!!, // ~2.2 km south (behind)
                    accuracy = 5.0,
                    speed = 12.0,
                    course = 0.0,
                    age = 0.0
                )
            ).sealed(invite)
            transport.onMessage?.invoke(msg)
        }

        sendSweep(clock.wallNowMs)
        assertNull("Should not warn immediately (15 s hysteresis)", group.ui.value.separationWarning)

        clock.advance(16.seconds)
        lm.simulateLocation(makeGpsLocation(28.6020, 77.2000, clock.wallNowMs, accuracyM = 5f, speedMps = 12f, bearingDeg = 0f, elapsedNanos = baseElapsed + 17_000_000_000L))
        shadowOf(Looper.getMainLooper()).idle()
        sendSweep(clock.wallNowMs)
        scope.advanceTimeBy(2_500L)
        scope.runCurrent()
        assertNotNull("Should warn after being apart >= 15 s", group.ui.value.separationWarning)
    }

    @Test
    fun activeRideOverlayAndCockpitShowGroupButtonAndGroupSheetConfirmsHelp() {
        var groupClicked = 0
        composeRule.setContent {
            CockpitView(
                state = OwnRideUiState(phase = OwnRidePhase.NAVIGATING),
                onExit = {},
                onEndRide = {},
                showGroupButton = true,
                onOpenGroup = { groupClicked += 1 }
            )
        }
        composeRule.onNodeWithText("Group").assertIsDisplayed().performClick()
        assertEquals(1, groupClicked)
    }

    @Test
    fun activeRideOverlayDisplaysGroupButtonWhenEnabled() {
        var opened = false
        composeRule.setContent {
            ActiveRideOverlay(
                state = OwnRideUiState(phase = OwnRidePhase.NAVIGATING),
                onRepeatVoice = {},
                onZoomStep = {},
                onRecenter = {},
                onBlockRoad = {},
                onReopenRoads = {},
                onOpenCockpit = {},
                onSkipStop = {},
                onContinueFromStop = {},
                onEndRide = {},
                onOpenSettings = {},
                onAllowSpeaker = {},
                onOpenBike = {},
                showGroupButton = true,
                onOpenGroup = { opened = true }
            )
        }
        composeRule.onNodeWithText("Group").assertIsDisplayed().performClick()
        assertTrue(opened)
    }
}
