package com.clusternav.core.protocol

import java.text.BreakIterator
import java.util.Locale

enum class GeneralStatusProfile(val length: Int) {
    LEGACY_55(55),
    V2_89(89)
}

data class GeneralStatusFields(
    val volume: Int = 5,
    val batteryBars: Int = 3,
    val signal: Int = 4,
    val heartbeat: Int,
    val phoneModel: String = "Android",
    val callState: ClusterCallState = ClusterCallState.NONE,
    val callerName: String = ""
) {
    companion object {
        fun batteryBars(level: Double): Int {
            val pct = level * 100.0
            return when {
                pct < 20.0 -> 0
                pct < 40.0 -> 1
                pct < 60.0 -> 2
                pct < 80.0 -> 3
                else -> 4
            }
        }
    }
}

object GeneralStatusEncoder {
    private const val MODEL_MAX_BYTES = 32

    fun encode(profile: GeneralStatusProfile, fields: GeneralStatusFields): ByteArray {
        val b = ByteArray(profile.length)
        val bars = maxOf(fields.batteryBars, 0)
        b[0] = ((fields.volume and 0x0F) or 0xC0).toByte()
        b[2] = (fields.signal and 0x07).toByte()
        when (profile) {
            GeneralStatusProfile.LEGACY_55 -> {
                b[1] = (((bars.coerceAtMost(7) and 0x07) shl 3) or (fields.callState.raw and 0x07)).toByte()
                b[3] = if (fields.callState == ClusterCallState.ACTIVE) 1 else 0
                b[4] = if (fields.callState == ClusterCallState.ACTIVE) 0 else 1
                putCaller(fields, b, flag = 18, lengthOffset = 20, offset = 21, max = 30)
                b[53] = (fields.heartbeat and 0xFF).toByte()
            }
            GeneralStatusProfile.V2_89 -> {
                b[1] = (((bars.coerceAtMost(3) and 0x03) shl 4) or (fields.callState.raw and 0x0F)).toByte()
                putCaller(fields, b, flag = 18, lengthOffset = 19, offset = 20, max = 32)
                b[54] = (fields.heartbeat and 0xFF).toByte()
                val model = utf8Prefix(cleaned(fields.phoneModel), MODEL_MAX_BYTES)
                b[55] = model.size.toByte()
                model.copyInto(b, destinationOffset = 56)
                b[88] = sumByte(b, 88)
            }
        }
        return b
    }

    private fun putCaller(
        fields: GeneralStatusFields,
        b: ByteArray,
        flag: Int,
        lengthOffset: Int,
        offset: Int,
        max: Int
    ) {
        if (!fields.callState.showsCaller) return
        val name = utf8Prefix(cleaned(fields.callerName), max)
        if (name.isEmpty()) return
        b[flag] = 1
        b[lengthOffset] = name.size.toByte()
        name.copyInto(b, destinationOffset = offset)
    }

    fun applying(
        overrides: Map<Int, Int>,
        packet: ByteArray,
        profile: GeneralStatusProfile
    ): ByteArray {
        val b = packet.copyOf()
        for ((offset, value) in overrides) {
            if (offset in b.indices) b[offset] = (value and 0xFF).toByte()
        }
        if (profile == GeneralStatusProfile.V2_89 && !overrides.containsKey(88) && b.size >= 89) {
            b[88] = sumByte(b, 88)
        }
        return b
    }

    fun parseOverrides(text: String): Map<Int, Int>? {
        val result = LinkedHashMap<Int, Int>()
        val entries = text.split(',', '\n', ';')
        for (raw in entries) {
            if (raw.isBlank()) continue
            val parts = raw.split('=').map { it.trim() }
            if (parts.size != 2) return null
            val offset = parts[0].toIntOrNull() ?: return null
            if (offset < 0) return null
            val value = parseByte(parts[1]) ?: return null
            result[offset] = value
        }
        return result
    }

    private fun parseByte(s: String): Int? {
        val lower = s.lowercase(Locale.ROOT)
        val parsed = if (lower.startsWith("0x")) {
            lower.drop(2).toIntOrNull(16)
        } else {
            lower.toIntOrNull(10)
        }
        return parsed?.takeIf { it in 0..255 }
    }

    internal fun cleaned(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            when {
                cp == '\n'.code || cp == '\r'.code || cp == '\t'.code -> sb.append(' ')
                Character.getType(cp).let {
                    it == Character.CONTROL.toInt() ||
                        it == Character.FORMAT.toInt() ||
                        it == Character.UNASSIGNED.toInt()
                } -> Unit
                else -> sb.appendCodePoint(cp)
            }
            i += Character.charCount(cp)
        }
        return sb.toString().trim { it == ' ' }
    }

    internal fun utf8Prefix(s: String, maxBytes: Int): ByteArray {
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(s)
        val out = ArrayList<Byte>(minOf(s.length, maxBytes))
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            val clusterBytes = s.substring(start, end).toByteArray(Charsets.UTF_8)
            if (out.size + clusterBytes.size > maxBytes) break
            for (byte in clusterBytes) out.add(byte)
            start = end
            end = iterator.next()
        }
        return out.toByteArray()
    }

    private fun sumByte(b: ByteArray, length: Int): Byte {
        var sum = 0
        val limit = minOf(length, b.size)
        for (i in 0 until limit) sum = (sum + (b[i].toInt() and 0xFF)) and 0xFF
        return sum.toByte()
    }
}

class HeartbeatCounter {
    var value: Int = 0
        private set

    fun next(): Int {
        value = (value + 1) and 0xFF
        return value
    }
}
