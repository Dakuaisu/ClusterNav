package com.clusternav.core.input

import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.RideClock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

class HandlebarRecognizer(
    private val clock: RideClock,
    private val timing: Timing = Timing()
) {
    data class Timing(
        val longPress: Duration = 600.milliseconds,
        val tapGap: Duration = 600.milliseconds,
        val tapRun: Duration = 800.milliseconds,
        val repeatWindow: Duration = 700.milliseconds
    )

    private data class Trigger(val button: HandlebarButton, val press: HandlebarPress)
    private data class Hold(val since: MonotonicInstant, var isDecided: Boolean = false)
    private data class Run(
        val button: HandlebarButton,
        val since: MonotonicInstant,
        var last: MonotonicInstant,
        var isDecided: Boolean = false
    )

    private val held = mutableMapOf<HandlebarButton, Hold>()
    private var run: Run? = null
    private val decidedAt = mutableMapOf<Trigger, MonotonicInstant>()

    fun handle(event: HandlebarEvent): List<HandlebarInput> {
        val button = event.button
        val now = clock.now
        return when (val kind = event.kind) {
            is HandlebarEvent.Kind.Press -> listOf(decide(button, kind.press))
            HandlebarEvent.Kind.Down -> {
                if (button !in held) held[button] = Hold(since = now)
                emptyList()
            }
            HandlebarEvent.Kind.Up -> {
                val hold = held.remove(button) ?: return emptyList()
                if (hold.isDecided) emptyList()
                else listOf(decide(button, if ((now - hold.since) < timing.longPress) HandlebarPress.SHORT else HandlebarPress.LONG))
            }
            HandlebarEvent.Kind.Tap -> {
                val current = run
                if (current == null || current.button != button || (now - current.last) >= timing.tapGap) {
                    val ended = endRun()
                    run = Run(button = button, since = now, last = now)
                    return ended
                }
                current.last = now
                val isLong = !current.isDecided && (now - current.since) >= timing.tapRun
                if (isLong) current.isDecided = true
                if (isLong) listOf(decide(button, HandlebarPress.LONG)) else emptyList()
            }
        }
    }

    fun poll(): List<HandlebarInput> {
        val now = clock.now
        val inputs = mutableListOf<HandlebarInput>()
        val sortedHeld = held.entries.sortedBy { it.value.since }
        for ((button, hold) in sortedHeld) {
            if (!hold.isDecided && (now - hold.since) >= timing.longPress) {
                hold.isDecided = true
                inputs.add(decide(button, HandlebarPress.LONG))
            }
        }
        val current = run
        if (current != null && (now - current.last) >= timing.tapGap) {
            inputs.addAll(endRun())
        }
        return inputs
    }

    val deadline: MonotonicInstant?
        get() {
            val holds = held.values.filter { !it.isDecided }.map { it.since + timing.longPress }
            val runDeadline = run?.let { it.last + timing.tapGap }
            return (holds + listOfNotNull(runDeadline)).minOrNull()
        }

    fun cancel(button: HandlebarButton) {
        held.remove(button)
        if (run?.button == button) run = null
    }

    fun reset() {
        held.clear()
        run = null
    }

    private fun endRun(): List<HandlebarInput> {
        val current = run ?: return emptyList()
        run = null
        return if (current.isDecided) emptyList() else listOf(decide(current.button, HandlebarPress.SHORT))
    }

    private fun decide(button: HandlebarButton, press: HandlebarPress): HandlebarInput {
        val trigger = Trigger(button, press)
        val now = clock.now
        val prev = decidedAt[trigger]
        val isRepeat = prev != null && (now - prev) < timing.repeatWindow
        decidedAt[trigger] = now
        return HandlebarInput(button = button, press = press, isRepeat = isRepeat)
    }
}
