package com.clusternav.android.group

import android.Manifest
import android.app.Application
import android.content.Context
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.group.GroupInvite
import com.clusternav.core.group.GroupMessage
import com.clusternav.core.input.GroupQuickNote
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GroupRideHazardsTests {
    private fun gpsFix(lat: Double, lon: Double, wallMs: Long, speed: Float = 10f, bearing: Float = 0f): Location =
        Location(LocationManager.GPS_PROVIDER).apply {
            latitude = lat
            longitude = lon
            accuracy = 5f
            time = wallMs
            this.speed = speed
            this.bearing = bearing
            elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
        }

    @Test
    fun markHazardEnforcesDebounceCapAndTurnTakingBesideLongPlan() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)

        val clock = ManualClock()
        val dir = File(app.noBackupFilesDir, "grp-hz-${UUID.randomUUID()}").apply { mkdirs() }
        val location = AndroidLocationSource(app, clock)
        val spoken = mutableListOf<String>()
        val voice = AndroidVoiceGuide(app, clock, speechSink = { text, _ -> spoken.add(text) }, stopSink = {})
        val transport = FakeGroupTransport()
        val scope = TestScope(StandardTestDispatcher())
        val controller = GroupRideController(
            context = app,
            clock = clock,
            location = location,
            voice = voice,
            scope = scope,
            relayHost = "relay.example",
            transportOverride = transport,
            storageDir = dir
        )

        val invite = GroupInvite.generate()
        controller.startGroup(invite, "Rider")
        scope.runCurrent()

        lm.simulateLocation(gpsFix(28.6139, 77.2090, clock.wallNowMs))
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(controller.markHazard(GroupMessage.HazardKind.POTHOLE))
        // Debounce < 3 s rejects second mark.
        clock.advance(1.seconds)
        assertFalse(controller.markHazard(GroupMessage.HazardKind.GRAVEL))
        clock.advance(3.seconds)
        assertTrue(controller.markHazard(GroupMessage.HazardKind.GRAVEL))
        assertEquals(2, controller.ui.value.hazards.size)

        // Check membership-bound say() ignores mismatched rider UUID.
        assertFalse(controller.say(GroupQuickNote.WAIT, forRider = UUID.randomUUID()))
        assertTrue(controller.say(GroupQuickNote.WAIT, forRider = null))

        // Large plan forces pinsAreWaiting turn-taking without exceeding 2048 bytes.
        val places = (0 until 9).map { i ->
            Coordinate.of(28.6 + i * 0.01, 77.2 + i * 0.01)!! to "VeryLongStopName${i}XYZ"
        }
        controller.sharePlan(places)
        assertTrue(transport.sentFrames.all { it.first.length <= GroupMessage.MAX_SEALED_LENGTH })
        val lastDecoded = GroupMessage.open("0 ${transport.sentFrames.last().first}", invite, clock.wallNowMs / 1_000.0)
        assertNotNull(lastDecoded)

        controller.leaveGroup()
        dir.deleteRecursively()
    }

    @Test
    fun markHazardRejectsPositionMeasuredBeforeJoiningGroup() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)

        val clock = ManualClock(initialWallMs = 1_767_000_000_000L)
        val dir = File(app.noBackupFilesDir, "grp-hz-pre-${UUID.randomUUID()}").apply { mkdirs() }
        val location = AndroidLocationSource(app, clock).apply { setForeground(true) }
        val voice = AndroidVoiceGuide(app, clock, speechSink = { _, _ -> }, stopSink = {})
        val transport = FakeGroupTransport()
        val scope = TestScope(StandardTestDispatcher())
        val controller = GroupRideController(
            context = app,
            clock = clock,
            location = location,
            voice = voice,
            scope = scope,
            relayHost = "relay.example",
            transportOverride = transport,
            storageDir = dir
        )

        val baseNanos = SystemClock.elapsedRealtimeNanos()
        val invite = GroupInvite.generate()
        clock.advance(2.seconds)
        controller.startGroup(invite, "Rider")
        scope.runCurrent()

        // Deliver a GPS fix whose measured time is 2 s BEFORE joining (still admitted as <= 5 s old).
        val preJoinLoc = gpsFix(28.5000, 77.1000, clock.wallNowMs - 2_000L).apply { elapsedRealtimeNanos = baseNanos }
        lm.simulateLocation(preJoinLoc)
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse("Hazard pin must reject a position measured before joining", controller.markHazard(GroupMessage.HazardKind.POTHOLE))
        assertTrue(controller.ui.value.hazards.isEmpty())

        // Fresh post-join fix succeeds.
        clock.advance(1.seconds)
        val postJoinLoc = gpsFix(28.6000, 77.2000, clock.wallNowMs).apply { elapsedRealtimeNanos = baseNanos + 3_000_000_000L }
        lm.simulateLocation(postJoinLoc)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(controller.markHazard(GroupMessage.HazardKind.POTHOLE))
        assertEquals(1, controller.ui.value.hazards.size)

        controller.leaveGroup()
        dir.deleteRecursively()
    }
}
