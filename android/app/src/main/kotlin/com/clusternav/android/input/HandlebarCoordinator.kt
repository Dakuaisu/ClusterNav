package com.clusternav.android.input

import android.content.Context
import androidx.core.content.edit
import android.view.KeyEvent
import com.clusternav.android.persistence.SafeFileIO
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.RideClock
import com.clusternav.core.input.HandlebarBindings
import com.clusternav.core.input.HandlebarButton
import com.clusternav.core.input.HandlebarEvent
import com.clusternav.core.input.HandlebarPress
import com.clusternav.core.input.HandlebarRecognizer
import com.clusternav.core.input.RiderAction
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class HandlebarCoordinator(
    context: Context,
    private val clock: RideClock,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val ioExecutor: ExecutorService = Executors.newSingleThreadExecutor()
) {
    private val file = File(context.noBackupFilesDir, "handlebar-bindings.json")
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val recognizer = HandlebarRecognizer(clock)
    private val lastActionAt = mutableMapOf<RiderAction, MonotonicInstant>()
    private var pollJob: Job? = null

    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()

    private val _bindings = MutableStateFlow(loadBindings())
    val bindings: StateFlow<HandlebarBindings> = _bindings.asStateFlow()

    private val _lastPressed = MutableStateFlow<Pair<HandlebarButton, HandlebarPress>?>(null)
    val lastPressed: StateFlow<Pair<HandlebarButton, HandlebarPress>?> = _lastPressed.asStateFlow()

    private val _usesDashboardButtons = MutableStateFlow(prefs.getBoolean(KEY_USES_DASHBOARD, false))
    val usesDashboardButtons: StateFlow<Boolean> = _usesDashboardButtons.asStateFlow()

    var learningMode: Boolean = false
        set(value) {
            if (field && !value) linkLost()
            field = value
        }
    var isOnRide: () -> Boolean = { false }
    var isTypingText: () -> Boolean = { false }
    var onAction: ((RiderAction) -> Unit)? = null

    fun setUsesDashboardButtons(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_USES_DASHBOARD, enabled) }
        _usesDashboardButtons.value = enabled
        if (!enabled) linkLost()
    }

    fun handleKeyEvent(event: KeyEvent): Boolean {
        if (event.isShiftPressed || event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) {
            if (event.action == KeyEvent.ACTION_UP) {
                val button = buttonForKeyCode(event.keyCode)
                if (button != null) {
                    recognizer.cancel(button)
                    schedulePollIfNeeded()
                } else {
                    linkLost()
                }
            }
            return false
        }
        if (!learningMode && isTypingText()) {
            linkLost()
            return false
        }
        if (!learningMode && !isOnRide()) {
            linkLost()
            return false
        }
        val button = buttonForKeyCode(event.keyCode) ?: return false
        if (learningMode && isUiNavigationKey(event.keyCode)) {
            return false
        }
        if (!learningMode && HandlebarPress.entries.none { _bindings.value.action(button, it) != null }) {
            return false
        }
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) {
                    processEvent(HandlebarEvent(button, HandlebarEvent.Kind.Down))
                }
                true
            }
            KeyEvent.ACTION_UP -> {
                if (event.isCanceled) {
                    recognizer.cancel(button)
                    schedulePollIfNeeded()
                } else {
                    processEvent(HandlebarEvent(button, HandlebarEvent.Kind.Up))
                }
                true
            }
            else -> false
        }
    }

    fun handleDashboardEvent(event: HandlebarEvent) {
        if (!learningMode && isTypingText()) {
            linkLost()
            return
        }
        if (!learningMode && (!_usesDashboardButtons.value || !isOnRide())) {
            linkLost()
            return
        }
        processEvent(event)
    }

    fun poll() {
        recognizer.poll().forEach { input -> dispatch(input.button, input.press, input.isRepeat) }
        schedulePollIfNeeded()
    }

    fun linkLost() {
        pollJob?.cancel()
        pollJob = null
        recognizer.reset()
    }

    fun setBinding(action: RiderAction?, button: HandlebarButton, press: HandlebarPress) {
        val next = _bindings.value.setting(action, button, press)
        _bindings.value = next
        val encoded = json.encodeToString(HandlebarBindings.serializer(), next)
        ioExecutor.execute {
            try {
                SafeFileIO.writeTextAtomic(file, encoded)
                _problem.value = null
            } catch (_: Exception) {
                _problem.value = "Couldn't save handlebar button settings."
            }
        }
    }

    fun resetBindings() {
        _bindings.value = HandlebarBindings()
        _problem.value = null
        ioExecutor.execute {
            if (SafeFileIO.existsAtomic(file) && !SafeFileIO.deleteAtomic(file)) {
                _problem.value = "Couldn't remove handlebar button settings."
            }
        }
    }

    internal fun awaitPendingWrites() {
        val latch = CountDownLatch(1)
        ioExecutor.execute { latch.countDown() }
        latch.await(5, TimeUnit.SECONDS)
    }

    private fun processEvent(event: HandlebarEvent) {
        recognizer.handle(event).forEach { input ->
            dispatch(input.button, input.press, input.isRepeat)
        }
        schedulePollIfNeeded()
    }

    private fun schedulePollIfNeeded() {
        pollJob?.cancel()
        pollJob = null
        val deadline = recognizer.deadline ?: return
        val delayMs = (deadline - clock.now).inWholeMilliseconds.coerceAtLeast(1L)
        pollJob = scope.launch {
            delay(delayMs)
            poll()
        }
    }

    private fun dispatch(button: HandlebarButton, press: HandlebarPress, isRepeat: Boolean) {
        _lastPressed.value = button to press
        if (learningMode) return
        if (!isOnRide() || isTypingText()) return
        val action = _bindings.value.action(button, press) ?: return
        if (isRepeat && !action.mayRepeat) return
        val now = clock.now
        val prev = lastActionAt[action]
        if (prev != null && (now - prev) < action.guardTime) return
        lastActionAt[action] = now
        onAction?.invoke(action)
    }

    private fun loadBindings(): HandlebarBindings {
        return try {
            val text = SafeFileIO.readTextAtomic(file) ?: return HandlebarBindings()
            json.decodeFromString(HandlebarBindings.serializer(), text)
        } catch (_: Exception) {
            _problem.value = "Couldn't read saved handlebar button settings."
            HandlebarBindings()
        }
    }

    companion object {
        const val PREFS_NAME = "clusternav_handlebar"
        const val KEY_USES_DASHBOARD = "usesDashboardButtons"

        private fun isUiNavigationKey(keyCode: Int): Boolean = when (keyCode) {
            KeyEvent.KEYCODE_ESCAPE,
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_TAB,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER -> true
            else -> false
        }

        fun buttonForKeyCode(keyCode: Int): HandlebarButton? = when (keyCode) {
            in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z ->
                HandlebarButton.key(('a' + (keyCode - KeyEvent.KEYCODE_A)).toString())
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 ->
                HandlebarButton.key(('0' + (keyCode - KeyEvent.KEYCODE_0)).toString())
            in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 ->
                HandlebarButton.key("f${1 + (keyCode - KeyEvent.KEYCODE_F1)}")
            KeyEvent.KEYCODE_SPACE -> HandlebarButton.key("space")
            KeyEvent.KEYCODE_ESCAPE -> HandlebarButton.key("escape")
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> HandlebarButton.key("return")
            KeyEvent.KEYCODE_DPAD_UP -> HandlebarButton.key("up")
            KeyEvent.KEYCODE_DPAD_DOWN -> HandlebarButton.key("down")
            KeyEvent.KEYCODE_DPAD_LEFT -> HandlebarButton.key("left")
            KeyEvent.KEYCODE_DPAD_RIGHT -> HandlebarButton.key("right")
            KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_NUMPAD_ADD -> HandlebarButton.key("+")
            KeyEvent.KEYCODE_EQUALS -> HandlebarButton.key("=")
            KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> HandlebarButton.key("-")
            else -> null
        }
    }
}
