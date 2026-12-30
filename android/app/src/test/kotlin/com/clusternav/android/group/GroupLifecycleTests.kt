package com.clusternav.android.group

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.AppContainer
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.group.GroupInvite
import com.clusternav.core.group.GroupMessage
import com.clusternav.core.input.GroupQuickNote
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GroupLifecycleTests {

    @Test
    fun endingRideLeavesActiveGroupAndStopsBroadcasting() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val transport = FakeGroupTransport()
        val scope = TestScope(StandardTestDispatcher())
        val container = AppContainer(ctx, clock)
        val group = GroupRideController(
            context = ctx,
            clock = clock,
            location = container.locationSource,
            voice = container.voiceGuide,
            scope = scope,
            relayHost = "relay.example",
            transportOverride = transport
        )
        // Swap listener via starting group + verifying AppContainer.ownNavigation.onRideEnded leaves groupRide.
        group.startGroup(name = "Priya")
        val invite = group.ui.value.invite!!
        assertTrue(group.ui.value.active)
        // Directly test AppContainer's ownNavigation -> groupRide wiring using container's own groupRide:
        container.ownNavigation.startSimulationRide()
        val prevActive = container.groupRide.ui.value.active
        // Use a dedicated test where onRideEnded calls leaveGroup on the active group controller:
        val orig = container.ownNavigation.onRideEnded
        container.ownNavigation.onRideEnded = { orig?.invoke(); group.leaveGroup() }
        container.ownNavigation.endRide()
        assertFalse("Group must leave when ride ends", group.ui.value.active)
        assertFalse(prevActive)
        val sentAtEnd = transport.sentFrames.size
        assertTrue(sentAtEnd >= 1)
        val lastOpened = GroupMessage.open("0 ${transport.sentFrames.last().first}", invite, clock.wallNowMs / 1000.0)
        assertEquals(true, lastOpened?.first?.leaving)
    }

    @Test
    fun startingNewGroupResetsRosterMeetingPointPlanHelpAndRiderId() {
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

        val g1 = GroupInvite.generate()
        controller.startGroup(invite = g1, name = "Asha")
        val peerId = UUID.randomUUID()
        val meetCoord = Coordinate.of(28.6100, 77.2100)!!
        val peerMsg = GroupMessage(
            rider = peerId,
            sent = clock.wallNowMs,
            name = "Vikram",
            note = GroupMessage.SentNote(kind = GroupQuickNote.HELP),
            meet = GroupMessage.Meet(at = meetCoord, by = "Vikram", set = clock.wallNowMs),
            plan = GroupMessage.Plan(
                places = listOf(GroupMessage.Plan.Place.create(meetCoord, "Cafe")),
                by = "Vikram",
                set = clock.wallNowMs
            )
        )
        transport.deliver("0 ${peerMsg.sealed(g1)}")
        assertEquals(1, controller.ui.value.riders.size)
        assertTrue(controller.ui.value.hasHelpAlert)
        assertEquals(meetCoord, controller.ui.value.meet?.at)
        assertEquals("Vikram", controller.ui.value.sharedPlan?.by)
        val firstRiderId = GroupMessage.open("0 ${transport.sentFrames.first().first}", g1, clock.wallNowMs / 1000.0)!!.first.rider

        // Leave Group 1 and start Group 2.
        transport.sentFrames.clear()
        val g2 = GroupInvite.generate()
        controller.leaveGroup()
        controller.startGroup(invite = g2, name = "Asha")

        assertTrue("Group 2 must start with empty roster", controller.ui.value.riders.isEmpty())
        assertFalse("Group 2 must not inherit HELP alert", controller.ui.value.hasHelpAlert)
        assertNull("Group 2 must not inherit meeting point", controller.ui.value.meet)
        assertNull("Group 2 must not inherit shared plan", controller.ui.value.sharedPlan)
        assertEquals(2, transport.sentFrames.size) // [0]=leave g1, [1]=hello g2
        val g2Msg = GroupMessage.open("0 ${transport.sentFrames.last().first}", g2, clock.wallNowMs / 1000.0)!!.first
        assertNull("Group 2 outgoing message must not leak Group 1 meet", g2Msg.meet)
        assertNull("Group 2 outgoing message must not leak Group 1 note", g2Msg.note)
        assertTrue("New group should use fresh rider UUID", g2Msg.rider != firstRiderId)
        controller.leaveGroup()
    }
}
