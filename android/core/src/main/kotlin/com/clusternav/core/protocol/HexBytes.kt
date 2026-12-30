package com.clusternav.core.protocol

import java.util.Locale

object HexBytes {
    fun parse(text: String): ByteArray? {
        val groups = text.lowercase(Locale.ROOT)
            .split(' ', '\t', '\n', '\r', ',', ':', '-')
            .filter { it.isNotEmpty() }
            .map { if (it.startsWith("0x")) it.drop(2) else it }
        if (groups.isEmpty()) return null
        if (groups.any { it.isEmpty() || it.length % 2 != 0 || it.any { ch -> !isAsciiHex(ch) } }) {
            return null
        }
        val digits = groups.joinToString("")
        if (digits.isEmpty()) return null
        val out = ByteArray(digits.length / 2)
        var i = 0
        while (i < digits.length) {
            out[i / 2] = digits.substring(i, i + 2).toInt(16).toByte()
            i += 2
        }
        return out
    }

    fun format(bytes: ByteArray, grouping: Int = 1): String {
        val step = grouping.coerceAtLeast(1)
        val sb = StringBuilder(bytes.size * 3)
        bytes.forEachIndexed { index, b ->
            if (index > 0 && index % step == 0) sb.append(' ')
            val v = b.toInt() and 0xFF
            if (v < 0x10) sb.append('0')
            sb.append(v.toString(16).uppercase(Locale.ROOT))
        }
        return sb.toString()
    }

    private fun isAsciiHex(ch: Char): Boolean =
        ch in '0'..'9' || ch in 'a'..'f'
}
