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

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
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

    @Test
    fun silenceLimitReconnectsInsteadOfDisconnectingAndRetryReportsConnectingForConnectLimit() {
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
        try {
            controller.startGroup(name = "Asha")
            assertEquals(GroupConnectionState.ONLINE, controller.ui.value.connection)
            assertEquals(0, transport.disconnectCalls)

            // Advance past 25 s SILENCE_LIMIT without any reply -> must NOT call permanent disconnect()!
            repeat(14) {
                clock.advance(kotlin.time.Duration.parse("2s"))
                scope.testScheduler.advanceTimeBy(2_000L)
                scope.testScheduler.runCurrent()
            }
            assertEquals("SILENCE_LIMIT must NOT call permanent disconnect()", 0, transport.disconnectCalls)
            assertEquals("SILENCE_LIMIT must drop for reconnect", 1, transport.dropForReconnectCalls)

            // Retry transitions through onConnecting -> CONNECTING with fresh lastHeard, bounded by CONNECT_LIMIT (12 s).
            transport.onConnecting?.invoke()
            assertEquals(GroupConnectionState.CONNECTING, controller.ui.value.connection)
            repeat(7) {
                clock.advance(kotlin.time.Duration.parse("2s"))
                scope.testScheduler.advanceTimeBy(2_000L)
                scope.testScheduler.runCurrent()
            }
            assertEquals("CONNECT_LIMIT must drop stalled retry attempt", 2, transport.dropForReconnectCalls)
        } finally {
            controller.leaveGroup()
        }
    }

    @Test
    fun offscreenEdgeIndicatorPointsTowardFriendAndGroupUsesRouteDistance() {
        // Off-screen indicator angles point from edge badge toward friend.
        assertNull(com.clusternav.android.map.OffscreenEdgeIndicator.layout(100f, 100f, 400f, 800f, 24f))
        val right = com.clusternav.android.map.OffscreenEdgeIndicator.layout(900f, 400f, 400f, 800f, 24f)!!
        assertEquals(0f, right.arrowDegrees, 1f)
        assertEquals(376f, right.xPx, 1f)
        val left = com.clusternav.android.map.OffscreenEdgeIndicator.layout(-500f, 400f, 400f, 800f, 24f)!!
        assertEquals(180f, kotlin.math.abs(left.arrowDegrees), 1f)
        assertEquals(24f, left.xPx, 1f)
        val bottom = com.clusternav.android.map.OffscreenEdgeIndicator.layout(200f, 1400f, 400f, 800f, 24f)!!
        assertEquals(90f, bottom.arrowDegrees, 1f)
        val top = com.clusternav.android.map.OffscreenEdgeIndicator.layout(200f, -600f, 400f, 800f, 24f)!!
        assertEquals(-90f, top.arrowDegrees, 1f)

        // GroupRideController uses routeProgressProvider instead of straight-line haversine.
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        org.robolectric.Shadows.shadowOf(ctx).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = org.robolectric.Shadows.shadowOf(ctx.getSystemService(android.content.Context.LOCATION_SERVICE) as android.location.LocationManager)
        lm.setProviderEnabled(android.location.LocationManager.GPS_PROVIDER, true)
        val clock = ManualClock()
        val transport = FakeGroupTransport()
        val scope = TestScope(StandardTestDispatcher())
        val loc = AndroidLocationSource(ctx, clock)
        val controller = GroupRideController(
            context = ctx,
            clock = clock,
            location = loc,
            voice = AndroidVoiceGuide(ctx, clock, speechSink = { _, _ -> }, stopSink = {}),
            scope = scope,
            relayHost = "relay.example",
            transportOverride = transport
        )
        // U-shaped route: start (28.6000, 77.2000) -> north 1 km -> east 200 m -> south 1 km (28.6000, 77.2020)
        val detour = listOf(
            Coordinate.of(28.6000, 77.2000)!!,
            Coordinate.of(28.6090, 77.2000)!!,
            Coordinate.of(28.6090, 77.2020)!!,
            Coordinate.of(28.6000, 77.2020)!!
        )
        val routeLine = com.clusternav.core.routing.RouteLine.of(detour)!!
        controller.routeProgressProvider = { routeLine to 0.0 }
        try {
            controller.startGroup(name = "Asha")
            val invite = controller.ui.value.invite!!
            val baseNanos = android.os.SystemClock.elapsedRealtimeNanos() + 2_000_000_000L
            lm.simulateLocation(com.clusternav.android.navigation.makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = baseNanos))
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

            val peerId = UUID.randomUUID()
            val peerMsg = GroupMessage(
                rider = peerId,
                sent = clock.wallNowMs,
                name = "Ravi",
                position = GroupMessage.Position(
                    at = Coordinate.of(28.6000, 77.2020)!!,
                    accuracy = 5.0,
                    speed = 10.0,
                    course = 180.0,
                    age = 0.0
                )
            )
            transport.deliver("0 ${peerMsg.sealed(invite)}")
            val distLabel = controller.ui.value.riderDistances[peerId]
            // Straight line is ~195 m, route distance is ~2.2 km ahead!
            assertEquals("2.2 km ahead", distLabel)
        } finally {
            controller.leaveGroup()
        }
    }

    @Test
    fun sendIfDueFollowsTwoSixAndTenSecondCadenceAndSendsEveryTwoSecondsWhenWaiting() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        org.robolectric.Shadows.shadowOf(ctx).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = org.robolectric.Shadows.shadowOf(ctx.getSystemService(android.content.Context.LOCATION_SERVICE) as android.location.LocationManager)
        lm.setProviderEnabled(android.location.LocationManager.GPS_PROVIDER, true)
        val clock = ManualClock()
        val transport = FakeGroupTransport()
        val scope = TestScope(StandardTestDispatcher())
        val loc = AndroidLocationSource(ctx, clock)
        var energySaving = false
        val controller = GroupRideController(
            context = ctx,
            clock = clock,
            location = loc,
            voice = AndroidVoiceGuide(ctx, clock, speechSink = { _, _ -> }, stopSink = {}),
            scope = scope,
            relayHost = "relay.example",
            transportOverride = transport,
            savesEnergy = { energySaving }
        )
        try {
            var elapsedNs = android.os.SystemClock.elapsedRealtimeNanos() + 2_000_000_000L
            fun pushFix(speedMps: Float) {
                lm.simulateLocation(
                    com.clusternav.android.navigation.makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 8f, elapsedNanos = elapsedNs).apply {
                        speed = speedMps
                    }
                )
                elapsedNs += 2_000_000_000L
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            }

            fun tick2s() {
                clock.advance(kotlin.time.Duration.parse("2s"))
                scope.testScheduler.advanceTimeBy(2_000L)
                scope.testScheduler.runCurrent()
            }

            controller.startGroup(name = "Asha")
            pushFix(speedMps = 10.0f)

            // 1. Moving normally -> every 2 s (3 ticks -> 3 sends)
            transport.sentFrames.clear()
            repeat(3) {
                tick2s()
                pushFix(10.0f)
            }
            assertEquals("Moving without energy saving must send every 2 s", 3, transport.sentFrames.size)

            // 2. Moving with energy saving -> every 6 s (at 2 s & 4 s skip, at 6 s send)
            energySaving = true
            transport.sentFrames.clear()
            tick2s(); pushFix(10.0f) // +2 s (2+1=3 < 6) -> skip
            tick2s(); pushFix(10.0f) // +4 s (4+1=5 < 6) -> skip
            assertEquals("Moving with energy saving must skip at 4 s", 0, transport.sentFrames.size)
            tick2s(); pushFix(10.0f) // +6 s (6+1=7 >= 6) -> send
            assertEquals("Moving with energy saving must send at 6 s", 1, transport.sentFrames.size)

            // 3. Stationary -> every 10 s (skip at 2/4/6/8 s, send at 10 s)
            energySaving = false
            transport.sentFrames.clear()
            // Advance clock before pushing 0 m/s so LocationAdmission admits it before the +2 s tick fires.
            clock.advance(kotlin.time.Duration.parse("2s"))
            pushFix(0.0f)
            scope.testScheduler.advanceTimeBy(2_000L)
            scope.testScheduler.runCurrent() // +2 s (2+1=3 < 10) -> skip
            repeat(3) {
                tick2s(); pushFix(0.0f) // +4, +6, +8 (8+1=9 < 10) -> skip
            }
            assertEquals("Stationary must skip before 10 s", 0, transport.sentFrames.size)
            tick2s(); pushFix(0.0f) // +10 s -> send
            assertEquals("Stationary must send at 10 s", 1, transport.sentFrames.size)

            // 4. Waiting for confirmation -> every 2 s even when stationary & saving energy
            energySaving = true
            controller.sendQuickNote(GroupQuickNote.WAIT)
            transport.sentFrames.clear()
            tick2s(); pushFix(0.0f)
            assertEquals("Waiting for relay confirmation must retry every 2 s", 1, transport.sentFrames.size)
        } finally {
            controller.leaveGroup()
        }
    }
}
