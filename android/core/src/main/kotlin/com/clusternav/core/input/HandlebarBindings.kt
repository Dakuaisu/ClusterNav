package com.clusternav.core.input

import kotlinx.serialization.Serializable

@Serializable
data class HandlebarBindings(
    private val changed: Map<String, String> = emptyMap()
) {
    data class Trigger(val button: HandlebarButton, val press: HandlebarPress) {
        val stored: String get() = "${button.rawValue}/${press.name}"

        companion object {
            fun fromStored(stored: String): Trigger? {
                val slash = stored.lastIndexOf('/')
                if (slash <= 0 || slash >= stored.length - 1) return null
                val pressName = stored.substring(slash + 1)
                val press = runCatching { HandlebarPress.valueOf(pressName) }.getOrNull() ?: return null
                return Trigger(HandlebarButton(stored.substring(0, slash)), press)
            }
        }
    }

    val isStandard: Boolean get() = changed.isEmpty()

    fun action(button: HandlebarButton, press: HandlebarPress): RiderAction? {
        val trigger = Trigger(button, press)
        val defaultAction = standard[trigger]
        val word = changed[trigger.stored] ?: return defaultAction
        if (word == NOTHING) return null
        return runCatching { RiderAction.valueOf(word) }.getOrNull() ?: defaultAction
    }

    fun setting(action: RiderAction?, button: HandlebarButton, press: HandlebarPress): HandlebarBindings {
        val trigger = Trigger(button, press)
        val next = changed.toMutableMap()
        if (action == standard[trigger]) {
            next.remove(trigger.stored)
        } else {
            next[trigger.stored] = action?.name ?: NOTHING
        }
        return HandlebarBindings(next)
    }

    fun triggers(dashboard: Boolean): List<Trigger> {
        val all = standard.keys + changed.keys.mapNotNull(Trigger::fromStored)
        fun place(button: HandlebarButton): Int {
            val idx = HandlebarButton.onDashboards.indexOf(button)
            return if (idx >= 0) idx else Int.MAX_VALUE
        }
        return all.filter { dashboard || it.button.isKey }.sortedWith(
            compareBy<Trigger> { place(it.button) }
                .thenBy { it.button.rawValue }
                .thenBy { if (it.press == HandlebarPress.SHORT) 0 else 1 }
        )
    }

    companion object {
        private const val NOTHING = "none"

        val standard: Map<Trigger, RiderAction> = mapOf(
            Trigger(HandlebarButton.key("n"), HandlebarPress.SHORT) to RiderAction.REPEAT_INSTRUCTION,
            Trigger(HandlebarButton.key("return"), HandlebarPress.SHORT) to RiderAction.REPEAT_INSTRUCTION,
            Trigger(HandlebarButton.key("c"), HandlebarPress.SHORT) to RiderAction.RECENTRE_MAP,
            Trigger(HandlebarButton.key("l"), HandlebarPress.SHORT) to RiderAction.RECENTRE_MAP,
            Trigger(HandlebarButton.key("d"), HandlebarPress.SHORT) to RiderAction.SKIP_STOP,
            Trigger(HandlebarButton.key("b"), HandlebarPress.SHORT) to RiderAction.ROAD_BLOCKED,
            Trigger(HandlebarButton.key("m"), HandlebarPress.SHORT) to RiderAction.TOGGLE_VOICE,
            Trigger(HandlebarButton.key("="), HandlebarPress.SHORT) to RiderAction.ZOOM_IN,
            Trigger(HandlebarButton.key("+"), HandlebarPress.SHORT) to RiderAction.ZOOM_IN,
            Trigger(HandlebarButton.key("f6"), HandlebarPress.SHORT) to RiderAction.ZOOM_IN,
            Trigger(HandlebarButton.key("up"), HandlebarPress.SHORT) to RiderAction.ZOOM_IN,
            Trigger(HandlebarButton.key("-"), HandlebarPress.SHORT) to RiderAction.ZOOM_OUT,
            Trigger(HandlebarButton.key("f7"), HandlebarPress.SHORT) to RiderAction.ZOOM_OUT,
            Trigger(HandlebarButton.key("down"), HandlebarPress.SHORT) to RiderAction.ZOOM_OUT,
            Trigger(HandlebarButton.select, HandlebarPress.SHORT) to RiderAction.REPEAT_INSTRUCTION,
            Trigger(HandlebarButton.select, HandlebarPress.LONG) to RiderAction.ROAD_BLOCKED,
            Trigger(HandlebarButton.back, HandlebarPress.SHORT) to RiderAction.RECENTRE_MAP,
            Trigger(HandlebarButton.back, HandlebarPress.LONG) to RiderAction.TOGGLE_VOICE,
            Trigger(HandlebarButton.mute, HandlebarPress.SHORT) to RiderAction.TOGGLE_VOICE,
            Trigger(HandlebarButton.next, HandlebarPress.LONG) to RiderAction.SKIP_STOP,
            Trigger(HandlebarButton.previous, HandlebarPress.LONG) to RiderAction.TELL_GROUP_WAIT
        )
    }
}
