package com.clusternav.wear

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import com.clusternav.core.watch.WatchCrash
import com.clusternav.core.watch.WatchCue
import com.clusternav.core.watch.WatchEvent
import com.clusternav.core.watch.WatchHaptic
import com.clusternav.core.watch.WatchMessage
import com.clusternav.core.watch.WatchOkay
import com.clusternav.core.watch.WatchScope
import com.clusternav.core.watch.WatchSnapshot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

private class TestWearTransport : WearTransport {
    override var onMessage: ((WatchMessage) -> Unit)? = null
    override var onReachability: ((Boolean) -> Unit)? = null
    override var onFailure: ((String) -> Unit)? = null
    override fun start() {
        onReachability?.invoke(true)
    }
    override fun sendOkay(okay: WatchOkay): Boolean = true
}

private class TestWearHaptics : WearHapticPlayer {
    val played = mutableListOf<WatchHaptic>()
    override fun play(haptic: WatchHaptic) {
        played.add(haptic)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Round3WearTests {
    @Test
    fun splitNotificationIdsPreventSosOverwritingCrashAndCancelPreservesSos() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val ctx: Context = app
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNm = shadowOf(nm)

        val crashSnap = WatchSnapshot(
            stream = "s1",
            revision = 1,
            capturedAtMs = System.currentTimeMillis(),
            crash = WatchCrash("inc-split")
        )
        WearNavigationService.postBackgroundAlert(ctx, WatchCue.CRASH, crashSnap)
        WearNavigationService.postBackgroundAlert(ctx, WatchCue.GROUP_SOS, crashSnap)

        assertNotNull(shadowNm.getNotification(WearNavigationService.CRASH_NOTIFICATION_ID))
        assertNotNull(shadowNm.getNotification(WearNavigationService.SOS_NOTIFICATION_ID))

        WearNavigationService.cancelAlert(ctx)
        assertNull(shadowNm.getNotification(WearNavigationService.CRASH_NOTIFICATION_ID))
        assertNotNull(shadowNm.getNotification(WearNavigationService.SOS_NOTIFICATION_ID))
    }

    @Test
    fun coldStartClearsCrashAlertAndDedupsSnapshotPlusEventCrashBuzz() {
        var now = 50_000L
        val scope = TestScope(StandardTestDispatcher())
        val nav = WearNavigationSession()
        val transport = TestWearTransport()
        val haptics = TestWearHaptics()
        val alerts = mutableListOf<WatchCue>()
        var clears = 0

        WearCompanionModel(
            navigation = nav,
            transport = transport,
            haptics = haptics,
            scope = scope,
            nowMs = { now },
            onBackgroundAlert = { cue, _ -> alerts.add(cue) },
            onClearBackgroundAlert = { clears += 1 }
        )

        // Cold-start (previous == null) receiving non-crash snapshot clears stale crash notification.
        val nonCrash = WatchSnapshot(
            stream = "s1",
            revision = 1,
            capturedAtMs = now,
            scope = WatchScope("r1", 1),
            crash = null
        )
        transport.onMessage?.invoke(WatchMessage.Snapshot(nonCrash))
        assertEquals(1, clears)

        // Snapshot + Event for the same crash ID emits only a single CRASH notification.
        val crashSnap = nonCrash.copy(revision = 2, crash = WatchCrash("inc-dup", deadlineMs = now + 30_000L))
        transport.onMessage?.invoke(WatchMessage.Snapshot(crashSnap))
        transport.onMessage?.invoke(WatchMessage.Event(WatchEvent("e1", now, crashSnap, WatchCue.CRASH)))
        assertEquals(listOf(WatchCue.CRASH), alerts)
    }

    @Test
    fun navigationSessionRevertsWhenStartFails() {
        val nav = WearNavigationSession(
            onStartSession = { false },
            onStopSession = {}
        )
        nav.start()
        assertFalse(nav.isActive)
        assertNull(nav.activeSessionId)
        assertEquals(WearNavigationSession.Status.STOPPED, nav.status.value)
    }

    @Test
    fun oldServiceDestroyDoesNotStopRestartedSession() {
        val app = RuntimeEnvironment.getApplication() as WearApplication
        val nav = app.container.navigation
        nav.stop()
        nav.start()
        val firstSessionId = nav.activeSessionId!!
        val controllerA = Robolectric.buildService(
            WearNavigationService::class.java,
            Intent(app, WearNavigationService::class.java).apply {
                action = WearNavigationService.ACTION_START
                putExtra(WearNavigationService.EXTRA_SESSION_ID, firstSessionId)
            }
        ).create().startCommand(0, 1)

        // Stop session A and start session B before A finishes destroying.
        assertTrue("Expected session A active after startCommand", nav.isActive)
        assertEquals(firstSessionId, nav.activeSessionId)
        nav.stop()
        nav.start()
        val secondSessionId = nav.activeSessionId!!
        assertTrue(firstSessionId != secondSessionId)

        controllerA.get().onTimeout(1, 0)
        assertTrue(nav.isActive)
        assertEquals(secondSessionId, nav.activeSessionId)

        controllerA.destroy()
        assertTrue(nav.isActive)
        assertEquals(secondSessionId, nav.activeSessionId)

        nav.stop()
    }

    @Test
    fun okayReceiverTimeoutReportsFailureAndFinishesOnce() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val ctx: Context = app
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNm = shadowOf(nm)
        nm.cancelAll()

        val prevTimeout = WearOkayReceiver.okTimeoutMs
        WearOkayReceiver.okTimeoutMs = 50L
        try {
            val receiver = WearOkayReceiver()
            val intent = Intent(WearNavigationService.ACTION_OKAY).apply {
                putExtra(WearNavigationService.EXTRA_INCIDENT_ID, "inc-timeout")
            }
            receiver.onReceive(ctx, intent)
            shadowOf(ctx.mainLooper).idleFor(Duration.ofMillis(100L))
            val notif = shadowNm.getNotification(WearNavigationService.CRASH_NOTIFICATION_ID)
            assertNotNull("Expected failure retry notification on timeout", notif)
        } finally {
            WearOkayReceiver.okTimeoutMs = prevTimeout
        }
    }

    @Test
    fun ambientExpiryComputesDeadlineAndSchedulesAlarmInAmbientMode() {
        val now = 1_700_000_000_000L
        val fresh = WatchSnapshot(
            stream = "s1",
            revision = 1,
            capturedAtMs = now,
            scope = WatchScope("r1", 1),
            symbol = "arrow.turn.up.left",
            distance = "200 m",
            guidanceExpiresAtMs = now + 15_000L
        )
        assertEquals(now + 15_000L, nextAmbientExpiryAtMs(fresh, now))
        assertNull(nextAmbientExpiryAtMs(fresh, now + 15_000L))
        assertNull(nextAmbientExpiryAtMs(fresh.copy(confirmedArrival = true), now))

        val app = RuntimeEnvironment.getApplication() as WearApplication
        val alarmManager = app.getSystemService(Context.ALARM_SERVICE) as android.app.AlarmManager
        val am = shadowOf(alarmManager)
        var currentNow = now
        var expiredCount = 0
        val scheduler = AmbientExpiryScheduler(
            alarmManager = alarmManager,
            handler = android.os.Handler(android.os.Looper.getMainLooper()),
            nowMs = { currentNow },
            onExpired = { expiredCount += 1 }
        )
        scheduler.update(isAmbient = true, snapshot = fresh)
        assertEquals(1, am.scheduledAlarms.size)
        assertEquals(now + 15_000L, am.scheduledAlarms.first().triggerAtMs)

        // Exiting ambient cancels the alarm cleanly.
        scheduler.update(isAmbient = false, snapshot = fresh)
        assertTrue("Exiting ambient must cancel expiry alarm", am.scheduledAlarms.isEmpty())

        // Re-entering ambient schedules the alarm; firing invokes onExpired once.
        scheduler.update(isAmbient = true, snapshot = fresh)
        val alarm = am.scheduledAlarms.single()
        currentNow = now + 15_000L
        alarm.onAlarmListener?.onAlarm()
        assertEquals(1, expiredCount)
        assertFalse("Turn must be expired after ambient expiry alarm fires", fresh.guidanceIsFresh(currentNow))
        assertTrue(wearSessionFooterText(running = true).contains("Not tried on the road."))
        assertTrue(wearSessionFooterText(running = false).contains("Not tried on the road."))
    }
}
