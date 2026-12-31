package com.clusternav.android.group

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.location.LocationOwner
import com.clusternav.android.navigation.makeGpsLocation
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.group.GroupInvite
import com.clusternav.core.group.GroupLink
import com.clusternav.core.group.GroupMessage
import com.clusternav.core.input.GroupQuickNote
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GroupRidePrivacyTests {

    @Test
    fun neverSendsPreJoinOrLastKnownOrExpiredPosition() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val clock = ManualClock(initialWallMs = 1_767_000_000_000L)
        val scope = TestScope(StandardTestDispatcher())
        val location = AndroidLocationSource(app, clock).apply { setForeground(true) }
        val transport = FakeGroupTransport()
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})
        val group = GroupRideController(
            context = app,
            clock = clock,
            location = location,
            voice = voice,
            scope = scope,
            relayHost = "relay.example",
            transportOverride = transport,
            storageDir = File(app.noBackupFilesDir, "grp-priv-${UUID.randomUUID()}")
        )

        // Seed both last-known location and latestSample BEFORE joining the group.
        val baseNanos = SystemClock.elapsedRealtimeNanos()
        val oldLoc = makeGpsLocation(28.5000, 77.1000, clock.wallNowMs, accuracyM = 5f, elapsedNanos = baseNanos)
        lm.setLastKnownLocation(LocationManager.GPS_PROVIDER, oldLoc)
        location.acquire(LocationOwner.RIDE_TAB)
        lm.simulateLocation(oldLoc)
        shadowOf(Looper.getMainLooper()).idle()
        assertNotNull(location.latestSample.value)

        // Join group slightly later -> first frame MUST NOT contain the pre-join place.
        clock.advance(2.seconds)
        val invite = GroupInvite.generate()
        group.startGroup(invite, name = "Asha")
        val firstMsg = GroupMessage.open("0 ${transport.sentFrames.last().first}", invite, clock.wallNowMs / 1000.0)!!.first
        assertNull("Pre-join / last-known position must never be sent", firstMsg.position)

        // Fresh admitted fix AFTER joining IS sent.
        clock.advance(1.seconds)
        val freshLoc = makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 5f, elapsedNanos = baseNanos + 3_000_000_000L)
        lm.simulateLocation(freshLoc)
        shadowOf(Looper.getMainLooper()).idle()
        group.sendQuickNote(GroupQuickNote.WAIT)
        val secondMsg = GroupMessage.open("0 ${transport.sentFrames.last().first}", invite, clock.wallNowMs / 1000.0)!!.first
        assertNotNull("Fresh post-join admitted fix must be sent", secondMsg.position)
        assertEquals(28.6000, secondMsg.position!!.at.latitude, 0.0001)

        // Once the admitted fix expires (> 5 s), position MUST drop back to null.
        clock.advance(6.seconds)
        group.sendQuickNote(GroupQuickNote.FUEL)
        val thirdMsg = GroupMessage.open("0 ${transport.sentFrames.last().first}", invite, clock.wallNowMs / 1000.0)!!.first
        assertNull("Expired fix must not be sent", thirdMsg.position)

        group.leaveGroup()
    }

    @Test
    fun twelveHourLifetimeCountsFromFirstJoiningAcrossRejoinAndInviteReaccept() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock(initialWallMs = 1_767_000_000_000L)
        val scope = TestScope(StandardTestDispatcher())
        val transport = FakeGroupTransport()
        val group = GroupRideController(
            context = app,
            clock = clock,
            location = AndroidLocationSource(app, clock),
            voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {}),
            scope = scope,
            relayHost = "relay.example",
            transportOverride = transport,
            storageDir = File(app.noBackupFilesDir, "grp-12h-${UUID.randomUUID()}")
        )

        val invite = GroupInvite.generate()
        group.startGroup(invite, name = "Asha")
        val initialRiderId = GroupMessage.open("0 ${transport.sentFrames.last().first}", invite, clock.wallNowMs / 1000.0)!!.first.rider

        // Advance 7 hours, leave, and rejoin via rejoinGroup() -> only 5 hours left.
        clock.advance(7.hours)
        group.leaveGroup()
        group.rejoinGroup()
        assertTrue(group.ui.value.active)
        val rejoinRiderId = GroupMessage.open("0 ${transport.sentFrames.last().first}", invite, clock.wallNowMs / 1000.0)!!.first.rider
        assertEquals(initialRiderId, rejoinRiderId)

        clock.advance(5.hours)
        scope.advanceTimeBy(2_500L)
        scope.runCurrent()
        assertFalse("Group must end 12 hours after first join even after rejoin", group.ui.value.active)
        assertEquals("The group ride ended after 12 hours.", group.ui.value.inviteProblem)
        assertNull(group.ui.value.rejoinable)

        // Same lifetime applies when re-opening the same invite link & accepting.
        val invite2 = GroupInvite.generate()
        group.startGroup(invite2, name = "Asha")
        val rider2 = GroupMessage.open("0 ${transport.sentFrames.last().first}", invite2, clock.wallNowMs / 1000.0)!!.first.rider
        clock.advance(8.hours)
        group.leaveGroup()
        group.openInvite(GroupLink.Invitation(invite2, "relay.example"))
        group.acceptOfferedInvite("Asha")
        val rider2Re = GroupMessage.open("0 ${transport.sentFrames.last().first}", invite2, clock.wallNowMs / 1000.0)!!.first.rider
        assertEquals("Re-accepting matching rejoinable invite must preserve riderId", rider2, rider2Re)
        clock.advance(4.hours)
        scope.advanceTimeBy(2_500L)
        scope.runCurrent()
        assertFalse("Group must end 12 hours after first join even after re-accepting invite", group.ui.value.active)
        assertNull(group.ui.value.rejoinable)

        // Rejoin after >12 hours from first join is refused without connecting.
        val invite3 = GroupInvite.generate()
        group.startGroup(invite3, name = "Asha")
        group.leaveGroup()
        val connectsBefore = transport.connectCalls.size
        clock.advance(12.hours + 1.seconds)
        group.rejoinGroup()
        assertFalse(group.ui.value.active)
        assertNull(group.ui.value.rejoinable)
        assertEquals(connectsBefore, transport.connectCalls.size)
    }

    @Test
    fun meetWhereIAmRequiresFreshPostJoinAdmittedFix() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val clock = ManualClock(initialWallMs = 1_767_000_000_000L)
        val scope = TestScope(StandardTestDispatcher())
        val location = AndroidLocationSource(app, clock).apply { setForeground(true) }
        val transport = FakeGroupTransport()
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})
        val group = GroupRideController(
            context = app,
            clock = clock,
            location = location,
            voice = voice,
            scope = scope,
            relayHost = "relay.example",
            transportOverride = transport,
            storageDir = File(app.noBackupFilesDir, "grp-meet-${UUID.randomUUID()}")
        )

        val baseNanos = SystemClock.elapsedRealtimeNanos()
        location.acquire(LocationOwner.RIDE_TAB)
        lm.simulateLocation(makeGpsLocation(28.5000, 77.1000, clock.wallNowMs, accuracyM = 5f, elapsedNanos = baseNanos))
        shadowOf(Looper.getMainLooper()).idle()
        assertNotNull(location.latestSample.value)

        clock.advance(2.seconds)
        val invite = GroupInvite.generate()
        group.startGroup(invite, name = "Asha")
        val beforeSent = transport.sentFrames.size
        assertFalse("Pre-join sample must not enable Meet where I am", group.ui.value.canMeetHere)
        assertFalse("setMeetingPointHere must refuse pre-join sample", group.setMeetingPointHere())
        assertEquals("Refused setMeetingPointHere must send nothing", beforeSent, transport.sentFrames.size)

        // Fresh post-join admitted fix enables Meet where I am and sends it.
        clock.advance(1.seconds)
        lm.simulateLocation(makeGpsLocation(28.6000, 77.2000, clock.wallNowMs, accuracyM = 5f, elapsedNanos = baseNanos + 3_000_000_000L))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(group.ui.value.canMeetHere)
        assertTrue(group.setMeetingPointHere())
        val msg = GroupMessage.open("0 ${transport.sentFrames.last().first}", invite, clock.wallNowMs / 1000.0)!!.first
        assertEquals(28.6000, msg.meet!!.at!!.latitude, 0.0001)

        // After fix expires (> 5 s), Meet where I am refuses again.
        clock.advance(6.seconds)
        scope.advanceTimeBy(2_500L)
        scope.runCurrent()
        assertFalse(group.ui.value.canMeetHere)
        val beforeExpired = transport.sentFrames.size
        assertFalse(group.setMeetingPointHere())
        assertEquals(beforeExpired, transport.sentFrames.size)
        group.leaveGroup()
    }

    @Test
    fun twelveHourLimitEndsGroupBeforeAnySendNoteActionOrReconnectWithoutSendingGoodbye() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val clock = ManualClock(initialWallMs = 1_767_000_000_000L)
        val scope = TestScope(StandardTestDispatcher())
        val location = AndroidLocationSource(app, clock).apply { setForeground(true) }
        val baseNanos = SystemClock.elapsedRealtimeNanos()
        var fixIdx = 0

        val actions: List<Pair<String, (GroupRideController, FakeGroupTransport) -> Unit>> = listOf(
            "sendQuickNote" to { g, _ -> assertFalse(g.sendQuickNote(GroupQuickNote.WAIT)) },
            "setMeetingPoint" to { g, _ -> g.setMeetingPoint(com.clusternav.core.destinations.Coordinate.of(28.61, 77.21)) },
            "setMeetingPointHere" to { g, _ ->
                fixIdx += 1
                lm.simulateLocation(makeGpsLocation(28.61, 77.21, clock.wallNowMs - 1_000L, accuracyM = 5f, elapsedNanos = baseNanos + fixIdx * 10_000_000_000L))
                shadowOf(Looper.getMainLooper()).idle()
                assertFalse(g.setMeetingPointHere())
            },
            "sharePlan" to { g, _ -> g.sharePlan(listOf(com.clusternav.core.destinations.Coordinate.of(28.61, 77.21)!! to "Pass")) },
            "setRole" to { g, _ -> g.setRole(GroupMessage.Role.LEAD) },
            "onConnected" to { _, t -> t.onConnected?.invoke() },
            "onConnecting" to { _, t -> t.onConnecting?.invoke() },
            "onVersion" to { _, t -> t.onVersion?.invoke(2) },
            "checkConnection" to { g, _ -> g.checkConnection() }
        )

        for ((label, trigger) in actions) {
            val transport = FakeGroupTransport()
            val group = GroupRideController(
                context = app,
                clock = clock,
                location = location,
                voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {}),
                scope = scope,
                relayHost = "relay.example",
                transportOverride = transport,
                storageDir = File(app.noBackupFilesDir, "grp-exp-$label-${UUID.randomUUID()}")
            )
            group.startGroup(GroupInvite.generate(), name = "Asha")
            assertTrue("$label should start active", group.ui.value.active)
            // Advance past 12 h WITHOUT running startLoop tick yet.
            clock.advance(12.hours + 1.seconds)
            transport.sentFrames.clear()
            trigger(group, transport)
            assertFalse("$label past 12 h must end the group immediately", group.ui.value.active)
            assertNull("$label past 12 h must clear rejoinable membership", group.ui.value.rejoinable)
            assertEquals("$label past 12 h must send ZERO frames (not even goodbye)", 0, transport.sentFrames.size)
            assertEquals("The group ride ended after 12 hours.", group.ui.value.inviteProblem)
        }
    }
}
