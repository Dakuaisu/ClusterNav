package com.clusternav.android.group

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.SystemRideClock
import com.clusternav.core.group.GroupInvite
import com.clusternav.core.input.GroupQuickNote
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GroupStrictRelayTests {

    @Test
    fun twoRealGroupTransportsStayOnlineOverTwentySecondsAgainstStrictRelayWithout4002() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val relay = StrictFakeRelay()
        relay.start()
        val scopeA = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val scopeB = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val clock = SystemRideClock()
        val transportA = GroupTransport(app, relay.hostAndPort, scopeA, scheme = "ws")
        val transportB = GroupTransport(app, relay.hostAndPort, scopeB, scheme = "ws")
        val groupA = GroupRideController(
            context = app,
            clock = clock,
            location = AndroidLocationSource(app, clock),
            voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {}),
            scope = scopeA,
            relayHost = relay.hostAndPort,
            transportOverride = transportA,
            storageDir = File(app.noBackupFilesDir, "strict-a-${UUID.randomUUID()}")
        )
        val groupB = GroupRideController(
            context = app,
            clock = clock,
            location = AndroidLocationSource(app, clock),
            voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {}),
            scope = scopeB,
            relayHost = relay.hostAndPort,
            transportOverride = transportB,
            storageDir = File(app.noBackupFilesDir, "strict-b-${UUID.randomUUID()}")
        )
        try {
            val invite = GroupInvite.generate()
            groupA.startGroup(invite = invite, name = "Asha")
            groupB.startGroup(invite = invite, name = "Vikram")

            val waitOnline = System.currentTimeMillis() + 5_000L
            while ((groupA.ui.value.connection != GroupConnectionState.ONLINE ||
                    groupB.ui.value.connection != GroupConnectionState.ONLINE) &&
                System.currentTimeMillis() < waitOnline
            ) {
                Thread.sleep(50)
            }
            assertEquals(GroupConnectionState.ONLINE, groupA.ui.value.connection)
            assertEquals(GroupConnectionState.ONLINE, groupB.ui.value.connection)

            // Wait until both riders see each other, then share a kept plan and keep alive past 20 s (2x old 10 s ping failure).
            val waitPeers = System.currentTimeMillis() + 5_000L
            while ((groupA.ui.value.riders.isEmpty() || groupB.ui.value.riders.isEmpty()) &&
                System.currentTimeMillis() < waitPeers
            ) {
                Thread.sleep(50)
            }
            assertEquals(1, groupA.ui.value.riders.size)
            assertEquals(1, groupB.ui.value.riders.size)

            groupA.sharePlan(listOf(Coordinate.of(28.6100, 77.2100)!! to "Pass"))
            groupA.sendQuickNote(GroupQuickNote.FUEL)

            Thread.sleep(21_000L)

            assertEquals("Strict relay must reject 0 bad messages (no text pings)", 0, relay.rejectedBadMessages.get())
            assertTrue("Must have 0 4002 closes, got ${relay.closeCodes}", relay.closeCodes.none { it.first == 4002 })
            assertTrue(
                "Relay must never receive any text ping frame",
                relay.receivedRawMessages.none { it.startsWith("ping ") }
            )
            assertEquals(GroupConnectionState.ONLINE, groupA.ui.value.connection)
            assertEquals(GroupConnectionState.ONLINE, groupB.ui.value.connection)
            assertEquals("Pass", groupB.ui.value.sharedPlan?.places?.firstOrNull()?.label)
            assertFalse("A's FUEL note should be confirmed via got", groupA.ui.value.noteIsWaiting)
            assertEquals("Relay must have only 2 initial admissions (no 10 s reconnect loop)", 2, relay.admittedCount.get())
        } finally {
            groupA.leaveGroup()
            groupB.leaveGroup()
            scopeA.cancel()
            scopeB.cancel()
            relay.close()
        }
    }
}
