package com.clusternav.core.group

sealed class RelayFrame {
    data class Version(val number: Int) : RelayFrame()
    data class Got(val id: String) : RelayFrame()

    companion object {
        fun parse(frame: String): RelayFrame? {
            val parts = frame.split(' ', limit = 2)
            if (parts.size != 2) return null
            return when (parts[0]) {
                "relay" -> parts[1].toIntOrNull()?.let { Version(it) }
                "got" -> Got(parts[1])
                else -> null
            }
        }

        fun idOf(sealed: String): String = sealed.take(16)

        fun keep(sealed: String): String = "keep $sealed"
    }
}
