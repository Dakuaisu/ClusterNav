package com.clusternav.core.protocol

data class TbtFields(
    val frameType: FrameType,
    val icon: Int,
    val isAM: Boolean,
    val stepMetres: Int,
    val totalMetres: Int,
    val etaHour: Int,
    val etaMinute: Int,
    val roundaboutExit: Int = 0,
    val text: String? = null
) {
    enum class FrameType(val raw: Int) {
        STOP(0),
        NAVIGATION(1)
    }
}

sealed class TbtEncodingError : Exception() {
    data class UnknownIcon(val icon: Int) : TbtEncodingError()
    data class DistanceOutOfRange(val metres: Int) : TbtEncodingError()
    data class EtaHourOutOfRange(val hour: Int) : TbtEncodingError()
    data class EtaMinuteOutOfRange(val minute: Int) : TbtEncodingError()
    data class RoundaboutExitOutOfRange(val exit: Int) : TbtEncodingError()
}

data class DistanceWords(val unit: Int, val integer: Int, val hundredths: Int)

object TbtFrame {
    const val LENGTH: Int = 48
    const val MAX_TEXT_BYTES: Int = 31
    const val MAX_DISTANCE_METRES: Int = 65_535_999
    const val MAX_ROUNDABOUT_EXIT: Int = 7

    private const val GPS_ACTIVE: Int = 1

    fun encode(fields: TbtFields): ByteArray {
        if (fields.frameType == TbtFields.FrameType.NAVIGATION && !ClusterIcon.isKnown(fields.icon)) {
            throw TbtEncodingError.UnknownIcon(fields.icon)
        }
        if (fields.stepMetres !in 0..MAX_DISTANCE_METRES) {
            throw TbtEncodingError.DistanceOutOfRange(fields.stepMetres)
        }
        if (fields.totalMetres !in 0..MAX_DISTANCE_METRES) {
            throw TbtEncodingError.DistanceOutOfRange(fields.totalMetres)
        }
        if (fields.etaHour !in 0..12) {
            throw TbtEncodingError.EtaHourOutOfRange(fields.etaHour)
        }
        if (fields.etaMinute !in 0..59) {
            throw TbtEncodingError.EtaMinuteOutOfRange(fields.etaMinute)
        }
        if (fields.roundaboutExit !in 0..MAX_ROUNDABOUT_EXIT) {
            throw TbtEncodingError.RoundaboutExitOutOfRange(fields.roundaboutExit)
        }

        val step = distanceWords(fields.stepMetres)
        val total = distanceWords(fields.totalMetres)
        val text = sanitizedText(fields.text)

        val b = ByteArray(LENGTH)
        b[0] = (fields.frameType.raw or (step.unit shl 4) or ((if (fields.isAM) 0 else 1) shl 7)).toByte()
        b[1] = fields.icon.toByte()
        putDistance(step, b, 2)
        b[6] = fields.etaMinute.toByte()
        b[7] = (fields.etaHour or (fields.roundaboutExit shl 4)).toByte()
        putDistance(total, b, 8)
        b[12] = (total.unit or (GPS_ACTIVE shl 2)).toByte()
        b[13] = 0
        b[14] = text.size.toByte()
        text.copyInto(b, destinationOffset = 15)
        b[47] = checksum(b)
        return b
    }

    fun start(): ByteArray = encode(
        TbtFields(
            frameType = TbtFields.FrameType.NAVIGATION,
            icon = ClusterIcon.STRAIGHT,
            isAM = true,
            stepMetres = 0,
            totalMetres = 0,
            etaHour = 0,
            etaMinute = 0
        )
    )

    fun stop(): ByteArray = encode(
        TbtFields(
            frameType = TbtFields.FrameType.STOP,
            icon = 0,
            isAM = true,
            stepMetres = 0,
            totalMetres = 0,
            etaHour = 0,
            etaMinute = 0
        )
    )

    fun withRoundaboutNibble(frame: ByteArray, nibble: Int): ByteArray? {
        if (frame.size != LENGTH || nibble !in 0..15) return null
        val b = frame.copyOf()
        b[7] = ((b[7].toInt() and 0x0F) or (nibble shl 4)).toByte()
        b[47] = checksum(b)
        return b
    }

    fun checksum(frame: ByteArray): Byte {
        var sum = 0
        val limit = minOf(47, frame.size)
        for (i in 0 until limit) {
            sum = (sum + (frame[i].toInt() and 0xFF)) and 0xFF
        }
        return sum.toByte()
    }

    fun hasValidChecksum(frame: ByteArray): Boolean =
        frame.size == LENGTH && frame[47] == checksum(frame)

    // Matches Ride Relay's floating-point truncation (e.g. 4350 m encodes as 4.34 km).
    internal fun distanceWords(metres: Int): DistanceWords {
        val d = metres.toDouble()
        if (d < 1000.0) {
            return DistanceWords(unit = 1, integer = metres, hundredths = 0)
        }
        val v = d / 1000.0
        val integer = v.toInt()
        val hundredths = ((v - integer.toDouble()) * 100.0).toInt()
        return DistanceWords(unit = 0, integer = integer, hundredths = hundredths)
    }

    private fun putDistance(w: DistanceWords, b: ByteArray, offset: Int) {
        b[offset] = (w.hundredths and 0xFF).toByte()
        b[offset + 1] = ((w.hundredths shr 8) and 0xFF).toByte()
        b[offset + 2] = (w.integer and 0xFF).toByte()
        b[offset + 3] = ((w.integer shr 8) and 0xFF).toByte()
    }

    internal fun sanitizedText(text: String?): ByteArray {
        if (text == null) return ByteArray(0)
        val raw = ArrayList<Byte>(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val mapped = if (cp in 0x30..0x39 || cp in 0x41..0x5A || cp in 0x61..0x7A || cp == 0x2E) {
                cp.toByte()
            } else {
                0x20.toByte()
            }
            raw.add(mapped)
            i += Character.charCount(cp)
        }
        var start = 0
        var end = raw.size
        while (start < end && raw[start] == 0x20.toByte()) start++
        while (end > start && raw[end - 1] == 0x20.toByte()) end--
        val length = minOf(end - start, MAX_TEXT_BYTES)
        val out = ByteArray(length)
        for (j in 0 until length) out[j] = raw[start + j]
        return out
    }
}

data class TbtFrameSummary(
    val frameType: Int,
    val icon: Int,
    val isPM: Boolean,
    val stepText: String,
    val totalText: String,
    val etaHour: Int,
    val etaMinute: Int,
    val roundaboutExit: Int,
    val text: String,
    val checksumValid: Boolean
) {
    companion object {
        fun decode(frame: ByteArray): TbtFrameSummary? {
            if (frame.size != TbtFrame.LENGTH) return null
            val b0 = frame[0].toInt() and 0xFF
            val b12 = frame[12].toInt() and 0xFF
            val b7 = frame[7].toInt() and 0xFF
            val count = minOf(frame[14].toInt() and 0xFF, TbtFrame.MAX_TEXT_BYTES)
            return TbtFrameSummary(
                frameType = b0 and 0x03,
                icon = frame[1].toInt() and 0xFF,
                isPM = (b0 and 0x80) != 0,
                stepText = distanceText((b0 and 0x10) != 0, frame, 2),
                totalText = distanceText((b12 and 0x01) != 0, frame, 8),
                etaHour = b7 and 0x0F,
                etaMinute = frame[6].toInt() and 0xFF,
                roundaboutExit = b7 ushr 4,
                text = String(frame, 15, count, Charsets.UTF_8),
                checksumValid = TbtFrame.hasValidChecksum(frame)
            )
        }

        private fun distanceText(metresUnit: Boolean, frame: ByteArray, offset: Int): String {
            val hundredths = (frame[offset].toInt() and 0xFF) or ((frame[offset + 1].toInt() and 0xFF) shl 8)
            val integer = (frame[offset + 2].toInt() and 0xFF) or ((frame[offset + 3].toInt() and 0xFF) shl 8)
            if (metresUnit) return "$integer m"
            val padded = if (hundredths < 10) "0$hundredths" else "$hundredths"
            return "$integer.$padded km"
        }
    }
}
