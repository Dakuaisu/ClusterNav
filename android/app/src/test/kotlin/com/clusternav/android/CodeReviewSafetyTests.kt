package com.clusternav.android

import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.ble.DashboardInspector
import com.clusternav.android.ble.ScriptedBikeTransport
import com.clusternav.android.googlemaps.GoogleMapsBridge
import com.clusternav.android.ui.diagnostics.DiagnosticsScreen
import com.clusternav.core.diagnostics.DiagnosticsLog
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.guidance.DrivingSide
import com.clusternav.core.session.SessionCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CodeReviewSafetyTests {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun diagnosticsScreenDeleteLogUpdatesCountAndLocksStatusChips() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val bike = ScriptedBikeTransport(clock, coordinator)
        val log = DiagnosticsLog()
        log.record(DiagnosticsLog.Event.Network(true), clock.now)
        log.record(DiagnosticsLog.Event.Network(false), clock.now)
        val bridge = GoogleMapsBridge(app, clock, coordinator, { DrivingSide.LEFT })

        composeRule.setContent {
            DiagnosticsScreen(
                bikeLink = bike,
                coordinator = coordinator,
                diagnosticsLog = log,
                googleMapsBridge = bridge,
                onOpenConsole = {},
                onOpenChecklist = {},
                lockReason = "End the active ride to send bench commands."
            )
        }

        val scroller = composeRule.onNode(hasScrollAction())
        scroller.performScrollToNode(hasText("Legacy 55 B"))
        composeRule.onNodeWithText("Legacy 55 B").assertIsNotEnabled()
        scroller.performScrollToNode(hasText("Diagnostic log (2 events)"))
        composeRule.onNodeWithText("Diagnostic log (2 events)").assertIsDisplayed()
        scroller.performScrollToNode(hasText("Delete log"))
        composeRule.onNodeWithText("Delete log").performClick()
        composeRule.waitForIdle()
        scroller.performScrollToNode(hasText("Diagnostic log (0 events)"))
        composeRule.onNodeWithText("Diagnostic log (0 events)").assertIsDisplayed()
    }

    @Test
    fun dashboardInspectorCatchesSecurityExceptionOnReadWithoutCrashing() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val adapter: BluetoothAdapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        shadowOf(adapter).setEnabled(true)
        val scope = TestScope(UnconfinedTestDispatcher())
        val inspector = DashboardInspector(app, scope)
        try {
            inspector.read(
                DashboardInspector.Device(
                    id = "11:22:33:44:55:66",
                    name = "UnknownBike",
                    services = emptyList(),
                    rssi = -60
                )
            )
            // Either Robolectric succeeded connecting or SecurityException became Step.Failed; never throws.
            val st = inspector.step.value
            assertTrue(
                "Expected Reading or Failed, got $st",
                st is DashboardInspector.Step.Reading || st is DashboardInspector.Step.Failed
            )
        } finally {
            inspector.stop()
        }
    }
}
