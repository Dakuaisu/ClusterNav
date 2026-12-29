package com.clusternav.core.input

import kotlinx.serialization.Serializable

@Serializable
@JvmInline
value class HandlebarButton(val rawValue: String) {
    val isKey: Boolean
        get() = rawValue.startsWith(KEY_PREFIX)

    val displayName: String
        get() {
            if (!isKey) return rawValue.replaceFirstChar { it.uppercase() }
            val key = rawValue.removePrefix(KEY_PREFIX)
            return when (key) {
                "up", "down", "left", "right" -> "${key.replaceFirstChar { it.uppercase() }} arrow key"
                else -> "${key.replaceFirstChar { it.uppercase() }} key"
            }
        }

    companion object {
        private const val KEY_PREFIX = "key."

        val up = HandlebarButton("up")
        val down = HandlebarButton("down")
        val left = HandlebarButton("left")
        val right = HandlebarButton("right")
        val select = HandlebarButton("select")
        val back = HandlebarButton("back")
        val menu = HandlebarButton("menu")
        val mute = HandlebarButton("mute")
        val previous = HandlebarButton("previous")
        val next = HandlebarButton("next")

        val onDashboards: List<HandlebarButton> = listOf(
            select, back, mute, previous, next, up, down, left, right, menu
        )

        fun key(name: String): HandlebarButton = HandlebarButton(KEY_PREFIX + name)

        fun keyFromHidUsage(usage: Int): HandlebarButton? = when (usage) {
            in 0x04..0x1D -> key(('a' + (usage - 0x04)).toString())
            in 0x1E..0x26 -> key((usage - 0x1D).toString())
            0x27 -> key("0")
            0x28, 0x58 -> key("return")
            0x29 -> key("escape")
            0x2C -> key("space")
            0x2D, 0x56 -> key("-")
            0x2E -> key("=")
            0x57 -> key("+")
            in 0x3A..0x45 -> key("f${usage - 0x39}")
            0x4F -> key("right")
            0x50 -> key("left")
            0x51 -> key("down")
            0x52 -> key("up")
            else -> null
        }
    }
}

@Serializable
enum class HandlebarPress {
    SHORT,
    LONG
}

data class HandlebarEvent(
    val button: HandlebarButton,
    val kind: Kind
) {
    sealed class Kind {
        data object Down : Kind()
        data object Up : Kind()
        data object Tap : Kind()
        data class Press(val press: HandlebarPress) : Kind()
    }
}

data class HandlebarInput(
    val button: HandlebarButton,
    val press: HandlebarPress,
    val isRepeat: Boolean
)
