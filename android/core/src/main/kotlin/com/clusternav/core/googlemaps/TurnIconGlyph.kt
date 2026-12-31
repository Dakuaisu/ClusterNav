package com.clusternav.core.googlemaps

import java.security.MessageDigest
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * Normalised 24x24 single-colour glyph extracted from a navigation notification icon.
 * Built cleanly from pixel luminance/alpha geometry with zero external icon tables.
 */
class TurnIconGlyph(
    val bits: ByteArray,
    val hash: String
) {
    init {
        require(bits.size == BYTE_COUNT) { "Expected $BYTE_COUNT bytes for ${SIZE}x$SIZE glyph, got ${bits.size}" }
    }

    private val rows: IntArray = IntArray(SIZE) { y ->
        var mask = 0
        for (x in 0 until SIZE) {
            val index = y * SIZE + x
            if ((bits[index ushr 3].toInt() and (1 shl (index and 7))) != 0) {
                mask = mask or (1 shl x)
            }
        }
        mask
    }

    fun get(x: Int, y: Int): Boolean {
        if (x !in 0 until SIZE || y !in 0 until SIZE) return false
        return (rows[y] and (1 shl x)) != 0
    }

    val onCount: Int
        get() {
            var count = 0
            for (r in rows) count += Integer.bitCount(r)
            return count
        }

    /**
     * Shift-tolerant intersection-over-union. Never mirrors horizontally so left and right
     * arrows cannot match one another.
     */
    fun iou(other: TurnIconGlyph, maxShift: Int = 1): Double {
        var best = 0.0
        val otherRows = other.rows
        for (dy in -maxShift..maxShift) {
            for (dx in -maxShift..maxShift) {
                var inter = 0
                var union = 0
                for (y in 0 until SIZE) {
                    val aRow = rows[y]
                    val by = y - dy
                    val bRow = if (by !in 0 until SIZE || dx >= SIZE || dx <= -SIZE) {
                        0
                    } else if (dx >= 0) {
                        (otherRows[by] shl dx) and ROW_MASK
                    } else {
                        otherRows[by] ushr (-dx)
                    }
                    inter += Integer.bitCount(aRow and bRow)
                    union += Integer.bitCount(aRow or bRow)
                }
                if (union > 0) {
                    val score = inter.toDouble() / union.toDouble()
                    if (score > best) best = score
                }
            }
        }
        return best
    }

    fun toHexBits(): String {
        val sb = StringBuilder(BYTE_COUNT * 2)
        for (b in bits) {
            sb.append(String.format(Locale.ROOT, "%02x", b.toInt() and 0xFF))
        }
        return sb.toString()
    }

    fun mirroredHorizontally(): TurnIconGlyph {
        val out = ByteArray(BYTE_COUNT)
        for (y in 0 until SIZE) {
            for (x in 0 until SIZE) {
                if (get(x, y)) {
                    val mx = SIZE - 1 - x
                    val idx = y * SIZE + mx
                    out[idx ushr 3] = (out[idx ushr 3].toInt() or (1 shl (idx and 7))).toByte()
                }
            }
        }
        return TurnIconGlyph(out, sha256ShortHex(out))
    }

    override fun equals(other: Any?): Boolean =
        other is TurnIconGlyph && bits.contentEquals(other.bits)

    override fun hashCode(): Int = bits.contentHashCode()

    companion object {
        const val SIZE = 24
        const val BYTE_COUNT = (SIZE * SIZE) / 8
        private const val ROW_MASK = (1 shl SIZE) - 1
        private const val INNER_SIZE = 22

        fun fromBits(bits: ByteArray, hash: String? = null): TurnIconGlyph? {
            if (bits.size != BYTE_COUNT) return null
            val copy = bits.copyOf()
            var count = 0
            for (b in copy) count += Integer.bitCount(b.toInt() and 0xFF)
            if (count == 0 || count == SIZE * SIZE) return null
            return TurnIconGlyph(copy, hash ?: sha256ShortHex(copy))
        }

        fun fromHexBits(hex: String, hash: String? = null): TurnIconGlyph? {
            if (hex.length != BYTE_COUNT * 2) return null
            val out = ByteArray(BYTE_COUNT)
            for (i in 0 until BYTE_COUNT) {
                val byteVal = hex.substring(i * 2, i * 2 + 2).toIntOrNull(16) ?: return null
                out[i] = byteVal.toByte()
            }
            return fromBits(out, hash)
        }

        fun fromArgb(width: Int, height: Int, pixels: IntArray): TurnIconGlyph? {
            if (width <= 0 || height <= 0 || pixels.size < width * height) return null
            val total = width * height
            var transparentCount = 0
            var opaqueCount = 0
            for (i in 0 until total) {
                val a = (pixels[i] ushr 24) and 0xFF
                if (a < 128) transparentCount++ else opaqueCount++
            }
            val mask = BooleanArray(total)
            var fgCount = 0
            if (transparentCount >= 4 && opaqueCount >= 4) {
                val badgeMask = extractBadgeForeground(width, height, pixels, opaqueCount)
                if (badgeMask != null) {
                    badgeMask.first.copyInto(mask)
                    fgCount = badgeMask.second
                } else {
                    for (i in 0 until total) {
                        if (((pixels[i] ushr 24) and 0xFF) >= 128) {
                            mask[i] = true
                            fgCount++
                        }
                    }
                }
            } else {
                var sumR = 0.0
                var sumG = 0.0
                var sumB = 0.0
                var borderCount = 0
                for (x in 0 until width) {
                    val top = pixels[x]
                    sumR += (top ushr 16) and 0xFF
                    sumG += (top ushr 8) and 0xFF
                    sumB += top and 0xFF
                    borderCount++
                    if (height > 1) {
                        val bot = pixels[(height - 1) * width + x]
                        sumR += (bot ushr 16) and 0xFF
                        sumG += (bot ushr 8) and 0xFF
                        sumB += bot and 0xFF
                        borderCount++
                    }
                }
                for (y in 1 until height - 1) {
                    val left = pixels[y * width]
                    sumR += (left ushr 16) and 0xFF
                    sumG += (left ushr 8) and 0xFF
                    sumB += left and 0xFF
                    borderCount++
                    if (width > 1) {
                        val right = pixels[y * width + (width - 1)]
                        sumR += (right ushr 16) and 0xFF
                        sumG += (right ushr 8) and 0xFF
                        sumB += right and 0xFF
                        borderCount++
                    }
                }
                if (borderCount == 0) return null
                val bgR = sumR / borderCount
                val bgG = sumG / borderCount
                val bgB = sumB / borderCount
                val bgLum = 0.299 * bgR + 0.587 * bgG + 0.114 * bgB
                for (i in 0 until total) {
                    val c = pixels[i]
                    val r = ((c ushr 16) and 0xFF).toDouble()
                    val g = ((c ushr 8) and 0xFF).toDouble()
                    val b = (c and 0xFF).toDouble()
                    val lum = 0.299 * r + 0.587 * g + 0.114 * b
                    val dist = sqrt((r - bgR) * (r - bgR) + (g - bgG) * (g - bgG) + (b - bgB) * (b - bgB))
                    if (kotlin.math.abs(lum - bgLum) >= 40.0 || dist >= 50.0) {
                        mask[i] = true
                        fgCount++
                    }
                }
            }
            if (fgCount < 4) return null

            var minX = width
            var minY = height
            var maxX = -1
            var maxY = -1
            for (y in 0 until height) {
                for (x in 0 until width) {
                    if (mask[y * width + x]) {
                        if (x < minX) minX = x
                        if (y < minY) minY = y
                        if (x > maxX) maxX = x
                        if (y > maxY) maxY = y
                    }
                }
            }
            if (maxX < minX || maxY < minY) return null
            val bboxW = (maxX - minX + 1).toDouble()
            val bboxH = (maxY - minY + 1).toDouble()
            val scale = minOf(INNER_SIZE / bboxW, INNER_SIZE / bboxH)
            val destW = bboxW * scale
            val destH = bboxH * scale
            val offsetX = (SIZE - destW) / 2.0
            val offsetY = (SIZE - destH) / 2.0

            val bits = ByteArray(BYTE_COUNT)
            var onCount = 0
            for (dy in 0 until SIZE) {
                for (dx in 0 until SIZE) {
                    val sx0 = minX + (dx - offsetX) / scale
                    val sx1 = minX + (dx + 1 - offsetX) / scale
                    val sy0 = minY + (dy - offsetY) / scale
                    val sy1 = minY + (dy + 1 - offsetY) / scale
                    if (sx1 <= minX || sx0 >= maxX + 1 || sy1 <= minY || sy0 >= maxY + 1) continue

                    val ix0 = floor(sx0).toInt().coerceIn(minX, maxX)
                    val ix1 = ceil(sx1).toInt().coerceIn(ix0 + 1, maxX + 1)
                    val iy0 = floor(sy0).toInt().coerceIn(minY, maxY)
                    val iy1 = ceil(sy1).toInt().coerceIn(iy0 + 1, maxY + 1)
                    var hit = 0
                    var samples = 0
                    for (sy in iy0 until iy1) {
                        for (sx in ix0 until ix1) {
                            if (mask[sy * width + sx]) hit++
                            samples++
                        }
                    }
                    if (samples > 0 && hit.toDouble() / samples.toDouble() >= 0.35) {
                        val idx = dy * SIZE + dx
                        bits[idx ushr 3] = (bits[idx ushr 3].toInt() or (1 shl (idx and 7))).toByte()
                        onCount++
                    }
                }
            }
            if (onCount == 0 || onCount == SIZE * SIZE) return null
            return TurnIconGlyph(bits, sha256ShortHex(bits))
        }

        private fun extractBadgeForeground(
            width: Int,
            height: Int,
            pixels: IntArray,
            opaqueCount: Int
        ): Pair<BooleanArray, Int>? {
            var opMinX = width
            var opMinY = height
            var opMaxX = -1
            var opMaxY = -1
            for (y in 0 until height) {
                for (x in 0 until width) {
                    if (((pixels[y * width + x] ushr 24) and 0xFF) >= 128) {
                        if (x < opMinX) opMinX = x
                        if (y < opMinY) opMinY = y
                        if (x > opMaxX) opMaxX = x
                        if (y > opMaxY) opMaxY = y
                    }
                }
            }
            if (opMaxX < opMinX || opMaxY < opMinY) return null
            val boxArea = (opMaxX - opMinX + 1).toDouble() * (opMaxY - opMinY + 1).toDouble()
            if (opaqueCount.toDouble() / boxArea < 0.65) return null

            val rs = ArrayList<Int>()
            val gs = ArrayList<Int>()
            val bs = ArrayList<Int>()
            for (y in opMinY..opMaxY) {
                for (x in opMinX..opMaxX) {
                    val idx = y * width + x
                    if (((pixels[idx] ushr 24) and 0xFF) < 128) continue
                    val onEdge = x == 0 || y == 0 || x == width - 1 || y == height - 1 ||
                        ((pixels[idx - 1] ushr 24) and 0xFF) < 128 ||
                        ((pixels[idx + 1] ushr 24) and 0xFF) < 128 ||
                        ((pixels[idx - width] ushr 24) and 0xFF) < 128 ||
                        ((pixels[idx + width] ushr 24) and 0xFF) < 128
                    if (onEdge) {
                        val c = pixels[idx]
                        rs.add((c ushr 16) and 0xFF)
                        gs.add((c ushr 8) and 0xFF)
                        bs.add(c and 0xFF)
                    }
                }
            }
            if (rs.isEmpty()) return null
            rs.sort()
            gs.sort()
            bs.sort()
            val bgR = rs[rs.size / 2].toDouble()
            val bgG = gs[gs.size / 2].toDouble()
            val bgB = bs[bs.size / 2].toDouble()
            val bgLum = 0.299 * bgR + 0.587 * bgG + 0.114 * bgB

            val badgeMask = BooleanArray(width * height)
            var count = 0
            for (i in 0 until width * height) {
                val c = pixels[i]
                if (((c ushr 24) and 0xFF) < 128) continue
                val r = ((c ushr 16) and 0xFF).toDouble()
                val g = ((c ushr 8) and 0xFF).toDouble()
                val b = (c and 0xFF).toDouble()
                val lum = 0.299 * r + 0.587 * g + 0.114 * b
                val dist = sqrt((r - bgR) * (r - bgR) + (g - bgG) * (g - bgG) + (b - bgB) * (b - bgB))
                if (kotlin.math.abs(lum - bgLum) >= 40.0 || dist >= 50.0) {
                    badgeMask[i] = true
                    count++
                }
            }
            if (count < 4 || count > (opaqueCount * 0.70).toInt()) return null
            return badgeMask to count
        }

        fun sha256ShortHex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val sb = StringBuilder(16)
            for (i in 0 until 8) {
                sb.append(String.format(Locale.ROOT, "%02x", digest[i].toInt() and 0xFF))
            }
            return sb.toString()
        }
    }
}
