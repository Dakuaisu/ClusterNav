package com.clusternav.core.domain

import java.util.Locale

object BluetoothUuid {
    private const val BASE_SUFFIX = "-0000-1000-8000-00805F9B34FB"
    private val hexOnly = Regex("^[0-9A-F]+$")

    fun canonical(uuid: String): String {
        val clean = uuid.trim().uppercase(Locale.ROOT)
        return when {
            clean.length == 4 && hexOnly.matches(clean) -> "0000$clean$BASE_SUFFIX"
            clean.length == 8 && hexOnly.matches(clean) -> "$clean$BASE_SUFFIX"
            else -> clean
        }
    }

    fun matches(a: String, b: String): Boolean = canonical(a) == canonical(b)
}
