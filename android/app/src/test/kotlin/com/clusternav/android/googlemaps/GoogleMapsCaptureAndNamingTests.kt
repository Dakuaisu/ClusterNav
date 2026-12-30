package com.clusternav.android.googlemaps

import android.app.Application
import android.app.Notification
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Icon
import androidx.test.core.app.ApplicationProvider
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.googlemaps.GoogleMapsNotificationParser
import com.clusternav.core.googlemaps.TurnIconLabel
import com.clusternav.core.guidance.DrivingSide
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.session.DashboardIntent
import com.clusternav.core.session.SessionCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GoogleMapsCaptureAndNamingTests {

    private fun makeCustomShapeBitmap(): Bitmap {
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint().apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        // Unusual asymmetric pattern that no built-in archetype should match.
        canvas.drawRect(12f, 12f, 52f, 22f, paint)
        canvas.drawRect(12f, 28f, 30f, 52f, paint)
        canvas.drawRect(38f, 36f, 52f, 52f, paint)
        return bmp
    }

    @Test
    fun extractsLargeIconCapturesPngAllowsNamingAndExportsZipImmediately() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock(initialWallMs = 1_767_000_000_000L)
        val coordinator = SessionCoordinator(clock)
        val bridge = GoogleMapsBridge(
            context = app,
            clock = clock,
            coordinator = coordinator,
            drivingSideProvider = { DrivingSide.LEFT }
        )
        bridge.clearCapture()
        bridge.setCaptureEnabled(true)
        bridge.start()

        val iconBitmap = makeCustomShapeBitmap()
        val notification = Notification.Builder(app, "nav")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("100 m")
            .setContentText("High St towards Blah")
            .setSubText("13 min · 4.6 km · 11:55 ETA")
            .setOngoing(true)
            .setLargeIcon(Icon.createWithBitmap(iconBitmap))
            .build()

        val extracted = NotificationExtractor.extractFromNotification(
            context = app,
            packageName = GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE,
            notificationKey = "0|com.google.android.apps.maps|1|null|100",
            postedAtWallMs = clock.wallNowMs,
            notification = notification
        )
        assertNotNull(extracted.raw.iconGlyph)
        assertNotNull(extracted.iconPngBytes)

        // Unknown icon clears dashboard instead of guessing an arrow.
        bridge.onNotificationPosted(extracted.raw, extracted.iconPngBytes)
        assertTrue(coordinator.intent is DashboardIntent.Clear)
        assertEquals(1, bridge.capturedIcons.value.size)

        val hash = extracted.raw.iconGlyph!!.hash
        // Naming the captured icon takes effect IMMEDIATELY on the active notification.
        bridge.assignIconLabel(hash, TurnIconLabel(Maneuver.TURN_LEFT))
        assertEquals(NavigationState.Active, bridge.state.value.state)
        assertEquals(Maneuver.TURN_LEFT, bridge.state.value.snapshot?.step?.maneuver)
        assertEquals(100, bridge.state.value.snapshot?.step?.distanceMetres)
        assertEquals("High St towards Blah", bridge.state.value.snapshot?.step?.roadText)
        assertTrue(coordinator.intent is DashboardIntent.Guidance)

        val zipFile = bridge.exportCaptureBundle()
        assertNotNull(zipFile)
        ZipFile(zipFile!!).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toSet()
            assertTrue(names.contains("capture.jsonl"))
            assertTrue(names.contains("icon-labels.json"))
            assertTrue(names.contains("icons/$hash.png"))
        }

        bridge.stop()
        bridge.clearCapture()
    }

    @Test
    fun extractsApi36ShortCriticalTextAndPromotedFlag() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val iconBitmap = makeCustomShapeBitmap()
        val notification = Notification.Builder(app, "nav")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("200 m")
            .setContentText("Park Lane")
            .setOngoing(true)
            .setLargeIcon(Icon.createWithBitmap(iconBitmap))
            .setShortCriticalText("200 m")
            .build()
        notification.flags = notification.flags or Notification.FLAG_PROMOTED_ONGOING

        val extracted = NotificationExtractor.extractFromNotification(
            context = app,
            packageName = GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE,
            notificationKey = "0|com.google.android.apps.maps|2|null|100",
            postedAtWallMs = 1_767_000_000_000L,
            notification = notification
        )
        assertEquals("200 m", extracted.raw.shortCriticalText)
        assertTrue(extracted.raw.isPromotedOngoing)
    }
}
