package com.clusternav.android.input

import android.content.Context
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import java.io.File

class HandlebarCoordinator(
    context: Context,
    private val clock: RideClock
) {
    private val file = File(context.noBackupFilesDir, "handlebar-bindings.json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val recognizer = HandlebarRecognizer(clock)
    private val lastActionAt = mutableMapOf<RiderAction, MonotonicInstant>()

    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()

    private val _bindings = MutableStateFlow(loadBindings())
    val bindings: StateFlow<HandlebarBindings> = _bindings.asStateFlow()

    private val _lastPressed = MutableStateFlow<Pair<HandlebarButton, HandlebarPress>?>(null)
    val lastPressed: StateFlow<Pair<HandlebarButton, HandlebarPress>?> = _lastPressed.asStateFlow()

    var learningMode: Boolean = false
    var onAction: ((RiderAction) -> Unit)? = null

    fun handleKeyEvent(event: KeyEvent): Boolean {
        val button = buttonForKeyCode(event.keyCode) ?: return false
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) {
                    processEvent(HandlebarEvent(button, HandlebarEvent.Kind.Down))
                }
                learningMode || onAction != null
            }
            KeyEvent.ACTION_UP -> {
                processEvent(HandlebarEvent(button, HandlebarEvent.Kind.Up))
                learningMode || onAction != null
            }
            else -> false
        }
    }

    fun handleDashboardEvent(event: HandlebarEvent) {
        processEvent(event)
    }

    fun poll() {
        recognizer.poll().forEach { input -> dispatch(input.button, input.press, input.isRepeat) }
    }

    fun setBinding(action: RiderAction?, button: HandlebarButton, press: HandlebarPress) {
        val next = _bindings.value.setting(action, button, press)
        _bindings.value = next
        try {
            SafeFileIO.writeTextAtomic(file, json.encodeToString(HandlebarBindings.serializer(), next))
            _problem.value = null
        } catch (_: Exception) {
            _problem.value = "Couldn't save handlebar button settings."
        }
    }

    fun resetBindings() {
        _bindings.value = HandlebarBindings()
        _problem.value = null
        if (file.exists() && !file.delete()) {
            _problem.value = "Couldn't remove handlebar button settings."
        }
    }

    private fun processEvent(event: HandlebarEvent) {
        recognizer.handle(event).forEach { input ->
            dispatch(input.button, input.press, input.isRepeat)
        }
    }

    private fun dispatch(button: HandlebarButton, press: HandlebarPress, isRepeat: Boolean) {
        _lastPressed.value = button to press
        if (learningMode) return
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
        fun buttonForKeyCode(keyCode: Int): HandlebarButton? = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> HandlebarButton.key("up")
            KeyEvent.KEYCODE_DPAD_DOWN -> HandlebarButton.key("down")
            KeyEvent.KEYCODE_DPAD_LEFT -> HandlebarButton.key("left")
            KeyEvent.KEYCODE_DPAD_RIGHT -> HandlebarButton.key("right")
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> HandlebarButton.key("return")
            KeyEvent.KEYCODE_N -> HandlebarButton.key("n")
            KeyEvent.KEYCODE_C -> HandlebarButton.key("c")
            KeyEvent.KEYCODE_L -> HandlebarButton.key("l")
            KeyEvent.KEYCODE_D -> HandlebarButton.key("d")
            KeyEvent.KEYCODE_B -> HandlebarButton.key("b")
            KeyEvent.KEYCODE_M -> HandlebarButton.key("m")
            KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_NUMPAD_ADD -> HandlebarButton.key("+")
            KeyEvent.KEYCODE_EQUALS -> HandlebarButton.key("=")
            KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> HandlebarButton.key("-")
            KeyEvent.KEYCODE_F6 -> HandlebarButton.key("f6")
            KeyEvent.KEYCODE_F7 -> HandlebarButton.key("f7")
            else -> null
        }
    }
}
