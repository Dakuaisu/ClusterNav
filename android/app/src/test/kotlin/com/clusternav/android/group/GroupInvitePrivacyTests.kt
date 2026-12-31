package com.clusternav.android.group

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.group.GroupInvite
import com.clusternav.core.group.GroupLink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

class FakeGroupTransport : GroupTransportPort {
    private val _state = MutableStateFlow(GroupConnectionState.OFFLINE)
    override val state: StateFlow<GroupConnectionState> = _state.asStateFlow()
    override var relayVersion: Int = 2
    override var onConnecting: (() -> Unit)? = null
    override var onMessage: ((String) -> Unit)? = null
    override var onGot: ((String) -> Unit)? = null
    override var onVersion: ((Int) -> Unit)? = null
    override var onConnected: (() -> Unit)? = null
    override var onDisconnected: ((Int?) -> Unit)? = null

    val connectCalls = mutableListOf<String>()
    val sentFrames = mutableListOf<Pair<String, Boolean>>()
    var disconnectCalls = 0
    var dropForReconnectCalls = 0

    override fun connect(roomHex: String) {
        connectCalls.add(roomHex)
        _state.value = GroupConnectionState.ONLINE
        onConnected?.invoke()
    }

    override fun send(text: String, keep: Boolean): Boolean {
        sentFrames.add(text to keep)
        return true
    }

    override fun disconnect() {
        disconnectCalls++
        _state.value = GroupConnectionState.OFFLINE
    }

    override fun dropForReconnect() {
        recordDropForReconnect()
    }

    fun recordDropForReconnect() {
        dropForReconnectCalls++
        _state.value = GroupConnectionState.OFFLINE
        onDisconnected?.invoke(null)
    }

    fun deliver(frame: String) {
        onMessage?.invoke(frame)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GroupInvitePrivacyTests {

    @Test
    fun openingInviteNeverAutoJoinsWarnsOnRelayMismatchAndHandlesIncomplete() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val transport = FakeGroupTransport()
        val scope = TestScope(StandardTestDispatcher())
        val controller = GroupRideController(
            context = ctx,
            clock = clock,
            location = AndroidLocationSource(ctx, clock),
            voice = AndroidVoiceGuide(ctx, clock, speechSink = { _, _ -> }, stopSink = {}),
            scope = scope,
            relayHost = "relay.example",
            transportOverride = transport
        )

        val invite = GroupInvite.generate()
        // Same relay invite must offer without connecting.
        controller.openInvite(GroupLink.Invitation(invite, relay = "relay.example"))
        assertFalse(controller.ui.value.active)
        assertEquals(invite, controller.ui.value.offeredInvite)
        assertNull(controller.ui.value.inviteProblem)
        assertTrue(transport.connectCalls.isEmpty())
        assertTrue(transport.sentFrames.isEmpty())

        // Different relay warns clearly and still does not connect.
        controller.openInvite(GroupLink.Invitation(invite, relay = "other.relay.example"))
        assertFalse(controller.ui.value.active)
        assertNotNull(controller.ui.value.inviteProblem)
        assertTrue(controller.ui.value.inviteProblem!!.contains("other.relay.example"))
        assertTrue(transport.connectCalls.isEmpty())

        // Incomplete link reports problem without connecting.
        controller.openInvite(GroupLink.Incomplete)
        assertNull(controller.ui.value.offeredInvite)
        assertNotNull(controller.ui.value.inviteProblem)
        assertTrue(transport.connectCalls.isEmpty())

        // Accepting explicitly connects once.
        controller.openInvite(GroupLink.Invitation(invite, relay = "relay.example"))
        controller.acceptOfferedInvite("Asha")
        assertTrue(controller.ui.value.active)
        assertEquals(listOf(invite.room), transport.connectCalls)
        controller.leaveGroup()
    }

    @Test
    fun mainActivityIgnoresGroupInviteBeforeOnboardingIsCompleted() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val app = ctx as com.clusternav.android.ClusterNavApplication
        app.container.settingsStore.update { it.copy(onboardingDone = false) }
        val invite = GroupInvite.generate()
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
            data = android.net.Uri.parse(invite.link("relay.example"))
        }
        val controller = org.robolectric.Robolectric.buildActivity(com.clusternav.android.MainActivity::class.java, intent)
        controller.create()
        assertFalse(app.container.groupRide.ui.value.active)
        assertNull(app.container.groupRide.ui.value.offeredInvite)
        controller.destroy()
    }

    @Test
    fun mainActivityReplaysPreOnboardingGroupInviteAfterRecreationAndOnboardingCompletion() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val app = ctx as com.clusternav.android.ClusterNavApplication
        val prevContainer = app.container
        app.container = com.clusternav.android.AppContainer(app, relayHost = "relay.example")
        try {
            app.container.settingsStore.update { it.copy(onboardingDone = false) }
            val invite = GroupInvite.generate()
            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
                data = android.net.Uri.parse(invite.link("relay.example"))
            }
            val controller = org.robolectric.Robolectric.buildActivity(com.clusternav.android.MainActivity::class.java, intent)
            controller.setup()
            // Before onboarding finishes: never offered, never active.
            assertFalse(app.container.groupRide.ui.value.active)
            assertNull(app.container.groupRide.ui.value.offeredInvite)

            // Survives activity recreation before onboarding completes.
            controller.recreate()
            assertNull(app.container.groupRide.ui.value.offeredInvite)

            // Finishing onboarding replays the stashed invitation.
            app.container.settingsStore.update { it.copy(onboardingDone = true) }
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            assertEquals(invite, app.container.groupRide.ui.value.offeredInvite)
            assertFalse(app.container.groupRide.ui.value.active)
            controller.destroy()
        } finally {
            app.container = prevContainer
        }
    }
}
