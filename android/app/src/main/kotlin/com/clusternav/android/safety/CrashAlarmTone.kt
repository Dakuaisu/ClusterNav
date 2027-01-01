package com.clusternav.android.safety

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

object CrashAlarmTone {
    const val SAMPLE_RATE = 8_000
    const val SAMPLE_COUNT = 2_000
    const val FREQUENCY_HZ = 900.0
    const val FADE_SAMPLES = 160
    const val AMPLITUDE = 20_000.0

    fun pcmSamples(): ShortArray = ShortArray(SAMPLE_COUNT) { index ->
        val t = index.toDouble() / SAMPLE_RATE.toDouble()
        val fade = minOf(1.0, index.toDouble() / FADE_SAMPLES, (SAMPLE_COUNT - 1 - index).toDouble() / FADE_SAMPLES)
        (sin(2.0 * PI * FREQUENCY_HZ * t) * fade * AMPLITUDE).roundToInt().toShort()
    }

    fun wav(): ByteArray {
        val pcm = pcmSamples()
        val dataSize = pcm.size * 2
        val buf = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(Charsets.US_ASCII))
        buf.putInt(dataSize + 36)
        buf.put("WAVEfmt ".toByteArray(Charsets.US_ASCII))
        buf.putInt(16)
        buf.putShort(1)
        buf.putShort(1)
        buf.putInt(SAMPLE_RATE)
        buf.putInt(SAMPLE_RATE * 2)
        buf.putShort(2)
        buf.putShort(16)
        buf.put("data".toByteArray(Charsets.US_ASCII))
        buf.putInt(dataSize)
        pcm.forEach { buf.putShort(it) }
        return buf.array()
    }
}
