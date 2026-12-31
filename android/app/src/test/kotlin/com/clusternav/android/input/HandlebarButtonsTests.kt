package com.clusternav.android.input

import android.app.Application
import android.view.KeyEvent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.ui.settings.HandlebarButtonsScreen
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.input.HandlebarButton
import com.clusternav.core.input.HandlebarEvent
import com.clusternav.core.input.RiderAction
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h915dp-xxhdpi")
class HandlebarButtonsTests {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun keysOnlyActOnRideNotWhileTypingAndIgnoreModifiers() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        val coord = HandlebarCoordinator(app, clock, scope)
        val actions = mutableListOf<RiderAction>()
        coord.onAction = { actions.add(it) }
        coord.setBinding(RiderAction.RECENTRE_MAP, HandlebarButton.key("space"), com.clusternav.core.input.HandlebarPress.SHORT)

        // Off a ride -> ignored
        coord.isOnRide = { false }
        coord.isTypingText = { false }
        assertFalse(coord.handleKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE)))
        assertFalse(coord.handleKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SPACE)))
        assertTrue(actions.isEmpty())

        // On ride, typing in text field -> ignored
        coord.isOnRide = { true }
        coord.isTypingText = { true }
        assertFalse(coord.handleKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE)))
        assertTrue(actions.isEmpty())

        // On ride with Shift/Ctrl modifier -> ignored
        coord.isTypingText = { false }
        assertFalse(coord.handleKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE, 0, KeyEvent.META_CTRL_ON)))
        assertFalse(coord.handleKeyEvent(KeyEvent(0L, 0L, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE, 0, KeyEvent.META_SHIFT_ON)))
        assertTrue(actions.isEmpty())

        // On ride, not typing, no modifiers -> fires!
        assertTrue(coord.handleKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE)))
        assertTrue(coord.handleKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SPACE)))
        assertEquals(listOf(RiderAction.RECENTRE_MAP), actions)

        // Full HID key map check
        assertNotNull(HandlebarCoordinator.buttonForKeyCode(KeyEvent.KEYCODE_A))
        assertNotNull(HandlebarCoordinator.buttonForKeyCode(KeyEvent.KEYCODE_Z))
        assertNotNull(HandlebarCoordinator.buttonForKeyCode(KeyEvent.KEYCODE_0))
        assertNotNull(HandlebarCoordinator.buttonForKeyCode(KeyEvent.KEYCODE_9))
        assertNotNull(HandlebarCoordinator.buttonForKeyCode(KeyEvent.KEYCODE_F1))
        assertNotNull(HandlebarCoordinator.buttonForKeyCode(KeyEvent.KEYCODE_F12))
        assertNotNull(HandlebarCoordinator.buttonForKeyCode(KeyEvent.KEYCODE_ESCAPE))
        assertNotNull(HandlebarCoordinator.buttonForKeyCode(KeyEvent.KEYCODE_SPACE))
    }

    @Test
    fun dashboardButtonsDefaultOffAutoPollSingleTapAndResetOnLinkLost() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        val coord = HandlebarCoordinator(app, clock, scope)
        val actions = mutableListOf<RiderAction>()
        coord.onAction = { actions.add(it) }
        coord.isOnRide = { true }
        coord.setBinding(RiderAction.REPEAT_INSTRUCTION, HandlebarButton.up, com.clusternav.core.input.HandlebarPress.SHORT)

        // Default off -> dashboard tap ignored
        assertFalse(coord.usesDashboardButtons.value)
        coord.handleDashboardEvent(HandlebarEvent(HandlebarButton.up, HandlebarEvent.Kind.Tap))
        clock.advance(700.milliseconds)
        scope.advanceTimeBy(750L)
        scope.runCurrent()
        assertTrue(actions.isEmpty())

        // Turn on -> persisted & auto-polls Tap after tapGap (600 ms) without calling poll() manually
        coord.setUsesDashboardButtons(true)
        assertTrue(HandlebarCoordinator(app, clock, scope).usesDashboardButtons.value)
        coord.handleDashboardEvent(HandlebarEvent(HandlebarButton.up, HandlebarEvent.Kind.Tap))
        clock.advance(650.milliseconds)
        scope.advanceTimeBy(650L)
        scope.runCurrent()
        assertEquals(listOf(RiderAction.REPEAT_INSTRUCTION), actions)

        // linkLost cancels pending hold/tap before timer fires
        actions.clear()
        coord.handleDashboardEvent(HandlebarEvent(HandlebarButton.up, HandlebarEvent.Kind.Tap))
        coord.linkLost()
        clock.advance(700.milliseconds)
        scope.advanceTimeBy(750L)
        scope.runCurrent()
        assertTrue("linkLost must cancel pending tap", actions.isEmpty())
    }

    @Test
    fun handlebarButtonsScreenAutoEnablesLearningShowsItDoesAndDashboardToggle() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        val coord = HandlebarCoordinator(app, clock, scope)
        coord.setUsesDashboardButtons(false)

        composeRule.setContent {
            HandlebarButtonsScreen(
                coordinator = coord,
                includeDashboardButtons = true,
                onBack = {}
            )
        }
        assertTrue("Opening HandlebarButtonsScreen must enable learning mode automatically", coord.learningMode)
        composeRule.onNodeWithText("Use the dashboard's buttons").assertIsDisplayed()

        // Press a key -> Last button updates and "It does" picker appears
        coord.handleKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_F1))
        coord.handleKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_F1))
        composeRule.waitForIdle()
        composeRule.onNodeWithText("It does").assertIsDisplayed()
    }

    @Test
    fun delayedDispatchRespectsTypingTextAndUnboundKeysPassThrough() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val clock = ManualClock()
        val scope = TestScope(StandardTestDispatcher())
        val coord = HandlebarCoordinator(app, clock, scope)
        val actions = mutableListOf<RiderAction>()
        coord.onAction = { actions.add(it) }
        coord.isOnRide = { true }
        coord.isTypingText = { false }
        coord.setBinding(RiderAction.REPEAT_INSTRUCTION, HandlebarButton.up, com.clusternav.core.input.HandlebarPress.SHORT)

        // Unbound key ('q') must NOT be consumed when not in learning mode.
        assertFalse(
            "Unbound key must pass through to text fields / OS",
            coord.handleKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_Q))
        )

        // Start a delayed tap while not typing, then open a text field before the 600 ms timer fires.
        coord.setUsesDashboardButtons(true)
        coord.handleDashboardEvent(HandlebarEvent(HandlebarButton.up, HandlebarEvent.Kind.Tap))
        coord.isTypingText = { true }
        clock.advance(650.milliseconds)
        scope.advanceTimeBy(650L)
        scope.runCurrent()
        assertTrue("Delayed action must NOT fire once typing text starts", actions.isEmpty())

        // A press started while typing must be cleared immediately so it does NOT fire after typing stops.
        coord.isTypingText = { true }
        coord.handleDashboardEvent(HandlebarEvent(HandlebarButton.up, HandlebarEvent.Kind.Down))
        coord.handleKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_SPACE))
        coord.isTypingText = { false }
        coord.handleDashboardEvent(HandlebarEvent(HandlebarButton.up, HandlebarEvent.Kind.Up))
        coord.handleKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_SPACE))
        clock.advance(650.milliseconds)
        scope.advanceTimeBy(650L)
        scope.runCurrent()
        assertTrue("Press begun while typing must NOT fire after typing ends", actions.isEmpty())
    }
}
