package com.clusternav.android.googlemaps

import android.app.Application
import android.app.Notification
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Icon
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.clusternav.android.ui.googlemaps.TurnIconCaptureCard
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.googlemaps.GoogleMapsNotificationParser
import com.clusternav.core.googlemaps.TurnIconGlyph
import com.clusternav.core.googlemaps.TurnIconLabel
import com.clusternav.core.googlemaps.TurnIconTemplate
import com.clusternav.core.guidance.DrivingSide
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.session.DashboardIntent
import com.clusternav.core.session.SessionCoordinator
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GoogleMapsCaptureAndNamingTests {

    @get:Rule
    val composeRule = createComposeRule()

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

    @Test
    fun importsIconLabelsFromZipAndJsonRejectsInvalidAndShowsCountAndHelpOnCard() {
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
        bridge.start()

        val iconBitmap = makeCustomShapeBitmap()
        val notification = Notification.Builder(app, "nav")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("150 m")
            .setContentText("Bridge Rd")
            .setOngoing(true)
            .setLargeIcon(Icon.createWithBitmap(iconBitmap))
            .build()
        val extracted = NotificationExtractor.extractFromNotification(
            context = app,
            packageName = GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE,
            notificationKey = "0|com.google.android.apps.maps|9|null|100",
            postedAtWallMs = clock.wallNowMs,
            notification = notification
        )
        val glyph = extracted.raw.iconGlyph!!
        bridge.onNotificationPosted(extracted.raw, extracted.iconPngBytes)
        assertTrue(coordinator.intent is DashboardIntent.Clear)

        val validTemplate = TurnIconTemplate(
            hash = glyph.hash,
            bitsHex = glyph.toHexBits(),
            label = TurnIconLabel(Maneuver.ROUNDABOUT_CLOCKWISE, roundaboutExit = 3),
            createdAtMs = 42L
        )
        val jsonText = Json.encodeToString(ListSerializer(TurnIconTemplate.serializer()), listOf(validTemplate))
        val zipBytes = ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zip ->
                zip.putNextEntry(ZipEntry("icon-labels.json"))
                zip.write(jsonText.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            baos.toByteArray()
        }

        // Import from .zip merges template, bumps knownTurnCount, and re-evaluates active notification.
        val zipRes = bridge.importIconLabels(zipBytes)
        assertTrue("Expected Success importing zip, got $zipRes", zipRes is ImportLabelsResult.Success)
        assertEquals(1, bridge.knownTurnCount.value)
        assertEquals(Maneuver.ROUNDABOUT_CLOCKWISE, bridge.state.value.snapshot?.step?.maneuver)
        assertEquals(3, bridge.state.value.snapshot?.step?.roundaboutExit)

        // Import raw JSON updates existing entry without duplicating.
        val updated = validTemplate.copy(label = TurnIconLabel(Maneuver.TURN_RIGHT))
        val jsonBytes = Json.encodeToString(ListSerializer(TurnIconTemplate.serializer()), listOf(updated)).toByteArray(Charsets.UTF_8)
        val jsonRes = bridge.importIconLabels(jsonBytes)
        assertTrue(jsonRes is ImportLabelsResult.Success)
        assertEquals(1, bridge.knownTurnCount.value)
        assertEquals(Maneuver.TURN_RIGHT, bridge.state.value.snapshot?.step?.maneuver)

        // Tampered hash and oversized payload must fail cleanly.
        val badHash = listOf(validTemplate.copy(hash = "0000000000000000"))
        val badBytes = Json.encodeToString(ListSerializer(TurnIconTemplate.serializer()), badHash).toByteArray(Charsets.UTF_8)
        assertTrue(bridge.importIconLabels(badBytes) is ImportLabelsResult.Failure)
        assertTrue(bridge.importIconLabels(ByteArray(GoogleMapsBridge.MAX_IMPORT_BYTES + 1)) is ImportLabelsResult.Failure)

        // UI card always shows known count, explanation, and Import names button.
        composeRule.setContent {
            TurnIconCaptureCard(bridge = bridge)
        }
        composeRule.onNodeWithText("1 turn known by name").assertIsDisplayed()
        composeRule.onNodeWithText("A turn picture appears here only while riding towards that turn in Google Maps.").assertIsDisplayed()
        composeRule.onNodeWithText("Import names").assertIsDisplayed()

        bridge.stop()
        bridge.clearCapture()
    }

    @Test
    fun stoppingGoogleMapsEndsCaptureAndClearDeletesNamesAndStopsMatching() {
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
        bridge.start()
        bridge.setCaptureEnabled(true)

        val iconBitmap = makeCustomShapeBitmap()
        val notification = Notification.Builder(app, "nav")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("100 m")
            .setContentText("Park Ave")
            .setOngoing(true)
            .setLargeIcon(Icon.createWithBitmap(iconBitmap))
            .build()
        val extracted = NotificationExtractor.extractFromNotification(
            context = app,
            packageName = GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE,
            notificationKey = "0|com.google.android.apps.maps|11|null|100",
            postedAtWallMs = clock.wallNowMs,
            notification = notification
        )
        bridge.onNotificationPosted(extracted.raw, extracted.iconPngBytes)
        bridge.assignIconLabel(extracted.raw.iconGlyph!!.hash, TurnIconLabel(Maneuver.TURN_LEFT))
        assertEquals(1, bridge.knownTurnCount.value)

        // Stopping Google Maps mode turns capture off and ignores subsequent notifications.
        bridge.stop()
        assertTrue(!bridge.captureEnabled.value)
        bridge.setCaptureEnabled(true)
        val prevCount = bridge.captureCount.value
        bridge.onNotificationPosted(extracted.raw, extracted.iconPngBytes)
        assertEquals(prevCount, bridge.captureCount.value)

        // Clearing capture deletes persisted icon names and stops matching them.
        bridge.start()
        bridge.clearCapture()
        assertEquals(0, bridge.knownTurnCount.value)
        assertTrue(!java.io.File(app.noBackupFilesDir, "google-maps-icon-labels.json").exists())
        bridge.onNotificationPosted(extracted.raw, extracted.iconPngBytes)
        assertTrue(coordinator.intent is DashboardIntent.Clear)
        bridge.stop()
    }

    @Test
    fun clearCaptureDeletesCachedZipAndTmpPreventsStaleFlushAndBufferIsThreadSafe() {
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
        bridge.start()
        bridge.setCaptureEnabled(true)

        val notification = Notification.Builder(app, "nav")
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("120 m")
            .setContentText("Ring Rd")
            .setOngoing(true)
            .setLargeIcon(Icon.createWithBitmap(makeCustomShapeBitmap()))
            .build()
        val extracted = NotificationExtractor.extractFromNotification(
            context = app,
            packageName = GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE,
            notificationKey = "0|com.google.android.apps.maps|19|null|100",
            postedAtWallMs = clock.wallNowMs,
            notification = notification
        )
        bridge.onNotificationPosted(extracted.raw, extracted.iconPngBytes)
        val zipFile = bridge.exportCaptureBundle()
        assertNotNull(zipFile)
        assertTrue(zipFile!!.exists())
        val tmpFile = java.io.File(zipFile.parentFile, "google-maps-capture.zip.tmp").apply { writeText("partial") }

        // Clear immediately after export + another posted capture whose flush may be queued.
        bridge.onNotificationPosted(extracted.raw, extracted.iconPngBytes)
        bridge.clearCapture()
        Thread.sleep(1_200L)

        assertTrue("Cached capture ZIP must be deleted by clearCapture()", !zipFile.exists())
        assertTrue("Cached capture ZIP .tmp must be deleted by clearCapture()", !tmpFile.exists())
        assertTrue(
            "capture.jsonl must not be resurrected after clearCapture()",
            !java.io.File(app.noBackupFilesDir, "google-maps-capture/capture.jsonl").exists()
        )
        assertTrue(
            "icon-labels.json must remain deleted after clearCapture()",
            !java.io.File(app.noBackupFilesDir, "google-maps-icon-labels.json").exists()
        )

        // Concurrent NotificationCaptureBuffer stress check.
        val buffer = com.clusternav.core.diagnostics.NotificationCaptureBuffer(capacity = 50)
        buffer.enabled = true
        val errors = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val writer = Thread {
            runCatching {
                repeat(500) {
                    buffer.record(extracted.raw, com.clusternav.core.googlemaps.GoogleMapsParseResult.Ignored)
                }
            }.onFailure(errors::add)
        }
        val reader = Thread {
            runCatching {
                repeat(500) {
                    buffer.snapshot()
                    buffer.exportJsonLines()
                    if (it % 100 == 0) buffer.clear()
                }
            }.onFailure(errors::add)
        }
        writer.start(); reader.start()
        writer.join(); reader.join()
        assertTrue("Concurrent NotificationCaptureBuffer ops threw: $errors", errors.isEmpty())
        bridge.stop()
    }

    @Test
    fun textOnlyCapturePersistsCountAcrossRestartAndShowsDeleteButton() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock(initialWallMs = 1_767_000_000_000L)
        val bridge1 = GoogleMapsBridge(app, clock, SessionCoordinator(clock), { DrivingSide.LEFT })
        bridge1.clearCapture()
        bridge1.start()
        bridge1.setCaptureEnabled(true)

        val raw = com.clusternav.core.googlemaps.RawNavigationNotification(
            packageName = GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE,
            postedAtWallMs = clock.wallNowMs,
            isOngoing = true,
            title = "200 m",
            text = "Turn left onto Main St"
        )
        bridge1.onNotificationPosted(raw, iconPngBytes = null)
        val exported = bridge1.exportCaptureFile()
        assertNotNull(exported)
        bridge1.stop()

        // Restart with a fresh bridge instance: text-only capture count must be restored so Delete stays visible.
        val bridge2 = GoogleMapsBridge(app, clock, SessionCoordinator(clock), { DrivingSide.LEFT })
        assertTrue("Expected persisted text-only capture count > 0, got ${bridge2.captureCount.value}", bridge2.captureCount.value > 0)
        composeRule.setContent { TurnIconCaptureCard(bridge = bridge2) }
        composeRule.onNodeWithText("Delete capture & names").assertIsDisplayed()
        bridge2.clearCapture()
    }

    @Test
    fun clearCaptureDuringSlowImportPreventsResurrectingNames() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock(initialWallMs = 1_767_000_000_000L)
        val bridge = GoogleMapsBridge(app, clock, SessionCoordinator(clock), { DrivingSide.LEFT })
        bridge.clearCapture()
        bridge.start()

        val glyph = TurnIconGlyph.fromArgb(64, 64, IntArray(64 * 64) { x ->
            val px = x % 64; val py = x / 64
            if ((px in 12..52 && py in 12..22) || (px in 12..30 && py in 28..52) || (px in 38..52 && py in 36..52)) Color.WHITE else Color.TRANSPARENT
        })!!
        val tmpl = TurnIconTemplate(glyph.hash, glyph.toHexBits(), TurnIconLabel(Maneuver.TURN_LEFT), createdAtMs = 1L)
        val bytes = Json.encodeToString(ListSerializer(TurnIconTemplate.serializer()), listOf(tmpl)).toByteArray(Charsets.UTF_8)

        val genBeforeClear = bridge.currentCaptureGeneration()
        bridge.clearCapture()
        val res = bridge.importIconLabels(bytes, expectedGeneration = genBeforeClear)
        assertTrue("Stale import after clearCapture must fail, got $res", res is ImportLabelsResult.Failure)
        assertEquals(0, bridge.knownTurnCount.value)
        assertTrue(!java.io.File(app.noBackupFilesDir, "google-maps-icon-labels.json").exists())
        bridge.stop()
    }
}
