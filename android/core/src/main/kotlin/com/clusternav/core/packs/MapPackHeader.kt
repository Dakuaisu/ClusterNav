package com.clusternav.core.packs

data class MapPackHeader(
    val minZoom: Int,
    val maxZoom: Int,
    val dataEnd: Long
) {
    companion object {
        const val LENGTH = 127
        private val MAGIC = "PMTiles".encodeToByteArray()

        fun parse(bytes: ByteArray): MapPackHeader? {
            if (bytes.size < LENGTH) return null
            for (i in MAGIC.indices) {
                if (bytes[i] != MAGIC[i]) return null
            }
            if ((bytes[7].toInt() and 0xFF) != 3) return null

            fun readU64Le(offset: Int): Long {
                var value = 0L
                for (i in 0 until 8) {
                    value = value or ((bytes[offset + i].toLong() and 0xFFL) shl (8 * i))
                }
                return value
            }

            val internalCompression = bytes[97].toInt() and 0xFF
            val tileCompression = bytes[98].toInt() and 0xFF
            val tileType = bytes[99].toInt() and 0xFF
            val minZoom = bytes[100].toInt() and 0xFF
            val maxZoom = bytes[101].toInt() and 0xFF
            if (internalCompression !in 1..2 || tileCompression !in 1..2 || tileType != 1) return null
            if (minZoom > maxZoom || maxZoom > 15) return null

            fun validSection(offsetAt: Int, lengthAt: Int): Long? {
                val offset = readU64Le(offsetAt)
                val length = readU64Le(lengthAt)
                if (offset < 0L || length < 0L) return null
                if (offset > Long.MAX_VALUE - length) return null
                if (length > 0L && offset < LENGTH.toLong()) return null
                return offset + length
            }

            val rootEnd = validSection(8, 16) ?: return null
            val metaEnd = validSection(24, 32) ?: return null
            val leafEnd = validSection(40, 48) ?: return null
            val tileEnd = validSection(56, 64) ?: return null
            return MapPackHeader(
                minZoom = minZoom,
                maxZoom = maxZoom,
                dataEnd = maxOf(rootEnd, metaEnd, leafEnd, tileEnd)
            )
        }
    }
}
