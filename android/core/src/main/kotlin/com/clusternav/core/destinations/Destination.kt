package com.clusternav.core.destinations

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.descriptors.element
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.encoding.decodeStructure
import kotlinx.serialization.encoding.encodeStructure
import java.util.Locale
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

@ConsistentCopyVisibility
@Serializable(with = CoordinateSerializer::class)
data class Coordinate internal constructor(
    val latitude: Double,
    val longitude: Double
) {
    fun distanceTo(other: Coordinate): Double {
        val r = 6_371_000.0
        val p1 = latitude * PI / 180.0
        val p2 = other.latitude * PI / 180.0
        val dp = p2 - p1
        val dl = (other.longitude - longitude) * PI / 180.0
        val a = sin(dp / 2.0) * sin(dp / 2.0) +
            cos(p1) * cos(p2) * sin(dl / 2.0) * sin(dl / 2.0)
        val clamped = a.coerceIn(0.0, 1.0)
        return 2.0 * r * atan2(sqrt(clamped), sqrt(1.0 - clamped))
    }

    fun moved(metres: Double, towardsBearing: Double): Coordinate? {
        if (!metres.isFinite() || !towardsBearing.isFinite()) return null
        val cosLat = cos(latitude * PI / 180.0)
        if (abs(cosLat) < 1e-6) return null
        val angle = towardsBearing * PI / 180.0
        val lat = latitude + metres * cos(angle) / 110_574.0
        val lon = wrapTurn(0.0, longitude + metres * sin(angle) / (111_320.0 * cosLat))
        return of(lat, lon)
    }

    companion object {
        fun of(latitude: Double, longitude: Double): Coordinate? {
            if (!latitude.isFinite() || !longitude.isFinite()) return null
            if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
            return Coordinate(latitude, longitude)
        }

        private fun wrapTurn(incoming: Double, outgoing: Double): Double {
            var d = (outgoing - incoming) % 360.0
            if (d <= -180.0) d += 360.0
            if (d > 180.0) d -= 360.0
            return d
        }
    }
}

object CoordinateSerializer : KSerializer<Coordinate> {
    override val descriptor = buildClassSerialDescriptor("Coordinate") {
        element<Double>("latitude")
        element<Double>("longitude")
    }

    override fun serialize(encoder: Encoder, value: Coordinate) {
        encoder.encodeStructure(descriptor) {
            encodeDoubleElement(descriptor, 0, value.latitude)
            encodeDoubleElement(descriptor, 1, value.longitude)
        }
    }

    override fun deserialize(decoder: Decoder): Coordinate {
        var lat = Double.NaN
        var lon = Double.NaN
        decoder.decodeStructure(descriptor) {
            while (true) {
                when (val index = decodeElementIndex(descriptor)) {
                    0 -> lat = decodeDoubleElement(descriptor, 0)
                    1 -> lon = decodeDoubleElement(descriptor, 1)
                    CompositeDecoder.DECODE_DONE -> break
                    else -> error("Unexpected index $index")
                }
            }
        }
        return Coordinate.of(lat, lon) ?: throw IllegalArgumentException("coordinate out of range")
    }
}

sealed class DestinationParseError {
    data object Empty : DestinationParseError()
    data object Malformed : DestinationParseError()
    data object LatitudeOutOfRange : DestinationParseError()
    data object LongitudeOutOfRange : DestinationParseError()
    data object ShortPlusCode : DestinationParseError()
    data object InvalidPlusCode : DestinationParseError()
}

sealed class DestinationParseResult {
    data class Success(val coordinate: Coordinate) : DestinationParseResult()
    data class Failure(val error: DestinationParseError) : DestinationParseResult()
}

object DestinationInputParser {
    private val decimalRegex = Regex("[+-]?(\\d+(\\.\\d*)?|\\.\\d+)")

    fun parse(input: String): DestinationParseResult {
        val text = input.trim()
        if (text.isEmpty()) return DestinationParseResult.Failure(DestinationParseError.Empty)
        val latLng = parseLatLng(text)
        return if (latLng is DestinationParseResult.Failure &&
            latLng.error == DestinationParseError.Malformed &&
            '+' in text
        ) {
            parsePlusCode(text)
        } else {
            latLng
        }
    }

    private fun parseLatLng(text: String): DestinationParseResult {
        val parts = text.split(',').map { it.trim() }
        if (parts.size != 2) return DestinationParseResult.Failure(DestinationParseError.Malformed)
        val lat = parseDecimal(parts[0]) ?: return DestinationParseResult.Failure(DestinationParseError.Malformed)
        val lon = parseDecimal(parts[1]) ?: return DestinationParseResult.Failure(DestinationParseError.Malformed)
        if (lat !in -90.0..90.0) return DestinationParseResult.Failure(DestinationParseError.LatitudeOutOfRange)
        if (lon !in -180.0..180.0) return DestinationParseResult.Failure(DestinationParseError.LongitudeOutOfRange)
        val coordinate = Coordinate.of(lat, lon) ?: return DestinationParseResult.Failure(DestinationParseError.Malformed)
        return DestinationParseResult.Success(coordinate)
    }

    private fun parseDecimal(s: String): Double? {
        if (!decimalRegex.matches(s)) return null
        return s.toDoubleOrNull()
    }

    private fun parsePlusCode(input: String): DestinationParseResult {
        val text = input.takeWhile { !it.isWhitespace() && it != ',' }
        if (!OpenLocationCode.isValid(text)) return DestinationParseResult.Failure(DestinationParseError.InvalidPlusCode)
        if (!OpenLocationCode.isFull(text)) return DestinationParseResult.Failure(DestinationParseError.ShortPlusCode)
        val area = OpenLocationCode.decode(text) ?: return DestinationParseResult.Failure(DestinationParseError.InvalidPlusCode)
        val centre = Coordinate.of(min(area.centerLatitude, 90.0), area.centerLongitude)
            ?: return DestinationParseResult.Failure(DestinationParseError.InvalidPlusCode)
        return DestinationParseResult.Success(centre)
    }
}

// Port of google/open-location-code reference decoder (Apache-2.0, Java implementation).
object OpenLocationCode {
    data class CodeArea(
        val latitudeLo: Double,
        val longitudeLo: Double,
        val latitudeHi: Double,
        val longitudeHi: Double,
        val length: Int
    ) {
        val centerLatitude: Double get() = (latitudeLo + latitudeHi) / 2.0
        val centerLongitude: Double get() = (longitudeLo + longitudeHi) / 2.0
    }

    private const val ALPHABET = "23456789CFGHJMPQRVWX"
    private const val SEPARATOR = '+'
    private const val PADDING = '0'
    private const val SEPARATOR_POSITION = 8
    private const val PAIR_CODE_LENGTH = 10
    private const val MAX_DIGIT_COUNT = 15
    private const val BASE = 20L
    private const val GRID_COLUMNS = 4L
    private const val GRID_ROWS = 5L
    private const val LAT_INTEGER_MULTIPLIER = 8000L * 3125L
    private const val LNG_INTEGER_MULTIPLIER = 8000L * 1024L

    private fun digit(c: Char): Int = ALPHABET.indexOf(c)

    fun isValid(input: String): Boolean {
        val code = input.uppercase(Locale.ROOT)
        if (code.length < 2) return false
        val sep = code.indexOf(SEPARATOR)
        if (sep < 0 || sep != code.lastIndexOf(SEPARATOR) || sep % 2 != 0 || sep > SEPARATOR_POSITION) return false

        if (sep == SEPARATOR_POSITION) {
            val first = digit(code[0])
            val second = digit(code[1])
            if (first < 0 || first > 8 || second < 0 || second > 17) return false
        }

        var paddingStarted = false
        for (i in 0 until sep) {
            val c = code[i]
            if (digit(c) < 0 && c != PADDING) return false
            if (paddingStarted) {
                if (c != PADDING) return false
            } else if (c == PADDING) {
                paddingStarted = true
                if (sep != SEPARATOR_POSITION || (i != 2 && i != 4 && i != 6)) return false
            }
        }

        if (code.length > sep + 1) {
            if (paddingStarted || code.length == sep + 2) return false
            for (i in sep + 1 until code.length) {
                if (digit(code[i]) < 0) return false
            }
        }
        return true
    }

    fun isFull(code: String): Boolean = isValid(code) && code.indexOf(SEPARATOR) == SEPARATOR_POSITION

    fun isShort(code: String): Boolean = isValid(code) && !isFull(code)

    fun decode(code: String): CodeArea? {
        if (!isFull(code)) return null
        val clean = code.uppercase(Locale.ROOT)
            .filter { it != SEPARATOR && it != PADDING }
            .map { digit(it).coerceAtLeast(0) }

        var latVal = -90L * LAT_INTEGER_MULTIPLIER
        var lngVal = -180L * LNG_INTEGER_MULTIPLIER
        var latPlace = LAT_INTEGER_MULTIPLIER * BASE * BASE
        var lngPlace = LNG_INTEGER_MULTIPLIER * BASE * BASE

        val pairLimit = min(clean.size, PAIR_CODE_LENGTH)
        var i = 0
        while (i < pairLimit) {
            latPlace /= BASE
            lngPlace /= BASE
            latVal += clean[i].toLong() * latPlace
            lngVal += clean[i + 1].toLong() * lngPlace
            i += 2
        }
        val effectiveLength = min(clean.size, MAX_DIGIT_COUNT)
        if (clean.size > PAIR_CODE_LENGTH) {
            for (j in PAIR_CODE_LENGTH until effectiveLength) {
                latPlace /= GRID_ROWS
                lngPlace /= GRID_COLUMNS
                val d = clean[j].toLong()
                latVal += (d / GRID_COLUMNS) * latPlace
                lngVal += (d % GRID_COLUMNS) * lngPlace
            }
        }
        return CodeArea(
            latitudeLo = latVal.toDouble() / LAT_INTEGER_MULTIPLIER.toDouble(),
            longitudeLo = lngVal.toDouble() / LNG_INTEGER_MULTIPLIER.toDouble(),
            latitudeHi = (latVal + latPlace).toDouble() / LAT_INTEGER_MULTIPLIER.toDouble(),
            longitudeHi = (lngVal + lngPlace).toDouble() / LNG_INTEGER_MULTIPLIER.toDouble(),
            length = effectiveLength
        )
    }
}

@Serializable
data class Favourite(
    val id: String = UUID.randomUUID().toString(),
    val label: String,
    val coordinate: Coordinate
)

@Serializable
data class FavouritesList(
    val items: List<Favourite> = emptyList()
) {
    fun matching(coordinate: Coordinate): Favourite? =
        items.filter { it.coordinate.distanceTo(coordinate) < SAME_PLACE_METRES }
            .minByOrNull { it.coordinate.distanceTo(coordinate) }

    fun add(label: String, coordinate: Coordinate): Pair<FavouritesList, Favourite> {
        matching(coordinate)?.let { return this to it }
        val favourite = Favourite(label = normalised(label, coordinate), coordinate = coordinate)
        return copy(items = items + favourite) to favourite
    }

    fun rename(id: String, to: String): FavouritesList = copy(
        items = items.map { item ->
            if (item.id == id) item.copy(label = normalised(to, item.coordinate)) else item
        }
    )

    fun delete(id: String): FavouritesList = copy(items = items.filterNot { it.id == id })

    fun deleteAt(coordinate: Coordinate): FavouritesList = copy(
        items = items.filterNot { it.coordinate.distanceTo(coordinate) < SAME_PLACE_METRES }
    )

    companion object {
        const val MAX_LABEL_LENGTH = 60
        const val SAME_PLACE_METRES = 25.0

        fun normalised(label: String, fallback: Coordinate): String {
            val trimmed = label.trim()
            if (trimmed.isEmpty()) {
                return String.format(Locale.ROOT, "%.5f, %.5f", fallback.latitude, fallback.longitude)
            }
            return trimmed.take(MAX_LABEL_LENGTH)
        }
    }
}
