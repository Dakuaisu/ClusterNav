package com.clusternav.core.protocol

enum class ClusterCallState(val raw: Int) {
    NONE(0),
    INCOMING(1),
    OUTGOING(2),
    ACTIVE(3),
    ENDED(4);

    val showsCaller: Boolean
        get() = this == INCOMING || this == OUTGOING || this == ACTIVE
}

object PhonePackets {
    const val MISSED_CALL_CHARACTERISTIC = "0310676E-6972-6565-6E69-676E4543544F"
    const val ALERT_CHARACTERISTIC = "0410676E-6972-6565-6E69-676E4543544F"

    enum class AlertKind(val raw: Int) {
        SMS(1),
        WHATS_APP(2)
    }

    fun epochSeconds(epochMs: Long): Long =
        (epochMs / 1000L).coerceIn(0L, 0xFFFF_FFFFL)

    fun missedCall(name: String, number: String, epochSeconds: Long): ByteArray {
        val b = ByteArray(63)
        b[0] = 1
        val nameBytes = GeneralStatusEncoder.utf8Prefix(GeneralStatusEncoder.cleaned(name), 32)
        val numberBytes = GeneralStatusEncoder.utf8Prefix(GeneralStatusEncoder.cleaned(number), 18)
        val showName = nameBytes.isNotEmpty() && name != number
        b[1] = if (showName) nameBytes.size.toByte() else 0
        if (showName) nameBytes.copyInto(b, destinationOffset = 2)
        b[34] = numberBytes.size.toByte()
        numberBytes.copyInto(b, destinationOffset = 35)
        putBigEndian(epochSeconds, b, 53)
        return b
    }

    fun alert(kind: AlertKind, sender: String, epochSeconds: Long): ByteArray {
        val b = ByteArray(44)
        b[0] = kind.raw.toByte()
        val senderBytes = GeneralStatusEncoder.utf8Prefix(GeneralStatusEncoder.cleaned(sender), 32)
        b[1] = senderBytes.size.toByte()
        senderBytes.copyInto(b, destinationOffset = 2)
        putBigEndian(epochSeconds, b, 34)
        return b
    }

    private fun putBigEndian(value: Long, b: ByteArray, offset: Int) {
        b[offset] = ((value ushr 24) and 0xFF).toByte()
        b[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        b[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        b[offset + 3] = (value and 0xFF).toByte()
    }
}
