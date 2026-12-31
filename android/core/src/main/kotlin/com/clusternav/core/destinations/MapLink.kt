package com.clusternav.core.destinations

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

sealed class MapLinkResult {
    data class Place(val coordinate: Coordinate, val name: String? = null) : MapLinkResult()
    data class NeedsExpansion(val url: String) : MapLinkResult()
}

object MapLinkParser {
    const val MAX_INPUT_BYTES = 4 * 1_024
    private val shortLinkHosts = setOf("maps.app.goo.gl", "goo.gl", "g.co", "maps.apple")
    private val googleHostRegex = Regex("([a-z0-9-]+\\.)*google\\.(com|[a-z]{2}|co\\.[a-z]{2}|com\\.[a-z]{2})")
    private val plainCoordRegex = Regex("(?:^|[^\\d.])(-?\\d{1,2}\\.\\d{3,})\\s*,\\s*([+-]?\\d{1,3}\\.\\d{3,})")
    private val pathPinRegex = Regex("[+\\s]*(-?\\d{1,2}\\.\\d+),[+\\s]*(-?\\d{1,3}\\.\\d+)")
    private val bangCoordRegex = Regex("!3d(-?\\d+(?:\\.\\d+)?)!4d(-?\\d+(?:\\.\\d+)?)")
    private val atCoordRegex = Regex("@(-?\\d+\\.\\d+),(-?\\d+\\.\\d+)")
    private val coordTextRegex = Regex("^[+\\s]*(-?\\d+(?:\\.\\d+)?)\\s*,[+\\s]*(-?\\d+(?:\\.\\d+)?)(?:\\s*\\([^)]*\\))?\\s*$")
    private val geoLabelRegex = Regex("\\(([^)]+)\\)")

    fun isGoogleHost(host: String): Boolean = googleHostRegex.matches(host.lowercase(Locale.ROOT))

    fun isAppleMapsHost(host: String): Boolean {
        val h = host.lowercase(Locale.ROOT)
        return h == "maps.apple.com" || h.endsWith(".maps.apple.com") || h == "maps.apple"
    }

    fun isShortLinkHost(host: String): Boolean = host.lowercase(Locale.ROOT) in shortLinkHosts

    fun boundedShareText(text: String): String {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        if (bytes.size <= MAX_INPUT_BYTES) return text
        var end = MAX_INPUT_BYTES
        while (end > 0 && (bytes[end].toInt() and 0xC0) == 0x80) end--
        return String(bytes, 0, end, StandardCharsets.UTF_8)
    }

    fun parse(text: String): MapLinkResult? {
        if (text.toByteArray(StandardCharsets.UTF_8).size > MAX_INPUT_BYTES) return null
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val tokens = trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
        for (token in tokens) {
            val url = extractUrl(token) ?: continue
            parseUrl(url)?.let { return it }
        }
        val plain = tokens.filter { extractUrl(it) == null }.joinToString(" ")
        val direct = DestinationInputParser.parse(plain)
        if (direct is DestinationParseResult.Success) {
            return MapLinkResult.Place(direct.coordinate, name = null)
        }
        val match = plainCoordRegex.find(plain)
        if (match != null) {
            coordOf(match.groupValues[1], match.groupValues[2])?.let {
                return MapLinkResult.Place(it, name = null)
            }
        }
        for (word in tokens) {
            if ('+' !in word) continue
            val code = word.trim('.', ',', ';', ':', '!', '?', '(', ')', '"', '\'')
            if (OpenLocationCode.isFull(code)) {
                val res = DestinationInputParser.parse(code)
                if (res is DestinationParseResult.Success) {
                    return MapLinkResult.Place(res.coordinate, name = null)
                }
            }
        }
        return null
    }

    fun parseUrl(rawUrl: String): MapLinkResult? {
        if (rawUrl.lowercase(Locale.ROOT).startsWith("geo:")) return parseGeo(rawUrl)
        val uri = runCatching { URI(rawUrl) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        val query = parseQuery(uri.rawQuery)

        if (isAppleMapsHost(host)) {
            val name = query["q"]?.takeIf { coordinateText(it) == null }
            query["daddr"]?.let { daddr ->
                return coordinateText(daddr)?.let { MapLinkResult.Place(it, name) }
            }
            for (key in listOf("coordinate", "ll", "q")) {
                val value = query[key] ?: continue
                coordinateText(value)?.let { return MapLinkResult.Place(it, name) }
            }
            if (isShortLinkHost(host)) {
                return if (scheme == "https") MapLinkResult.NeedsExpansion(rawUrl) else null
            }
            return null
        }

        if (isShortLinkHost(host)) {
            return if (scheme == "https") MapLinkResult.NeedsExpansion(rawUrl) else null
        }

        if (isGoogleHost(host)) {
            (query["destination"] ?: query["daddr"])?.let { dest ->
                return coordinateText(dest)?.let { MapLinkResult.Place(it, null) }
            }
            val rawPath = uri.rawPath.orEmpty()
            val segments = rawPath.split('/')
            val dirIndex = segments.indexOf("dir")
            if (dirIndex >= 0) {
                val stops = segments.drop(dirIndex + 1)
                    .filter { !it.startsWith("@") && !it.startsWith("data=") }
                    .toMutableList()
                while (stops.isNotEmpty() && stops.last().isEmpty()) stops.removeAt(stops.lastIndex)
                return if (stops.size >= 2) {
                    coordinateText(decode(stops.last()))?.let { MapLinkResult.Place(it, null) }
                } else {
                    null
                }
            }
            val placeIdx = segments.indexOfFirst { it == "search" || it == "place" }
            if (placeIdx >= 0 && placeIdx + 1 < segments.size) {
                val pin = pathPinRegex.matchEntire(decode(segments[placeIdx + 1]))
                if (pin != null) {
                    return coordOf(pin.groupValues[1], pin.groupValues[2])?.let {
                        MapLinkResult.Place(it, null)
                    }
                }
            }
            if ("search" in segments && query["query"]?.let(::coordinateText) == null) {
                return null
            }
            val bang = bangCoordRegex.findAll(rawUrl).lastOrNull()
            if (bang != null) {
                coordOf(bang.groupValues[1], bang.groupValues[2])?.let {
                    return MapLinkResult.Place(it, googlePlaceName(segments))
                }
            }
            for (key in listOf("q", "query", "ll", "center")) {
                val value = query[key] ?: continue
                coordinateText(value)?.let {
                    return MapLinkResult.Place(it, googlePlaceName(segments))
                }
            }
            val at = atCoordRegex.find(rawUrl)
            if (at != null) {
                coordOf(at.groupValues[1], at.groupValues[2])?.let {
                    return MapLinkResult.Place(it, googlePlaceName(segments))
                }
            }
        }
        return null
    }

    private fun parseGeo(rawUrl: String): MapLinkResult? {
        val body = rawUrl.substring(4)
        val parts = body.split('?', limit = 2)
        val qValue = if (parts.size > 1) parseQuery(parts[1])["q"] else null
        val name = qValue?.let { geoLabelRegex.find(it)?.groupValues?.get(1) }
        val point = decode(parts[0]).substringBefore(';')
        val parsedPoint = coordinateText(point)
        if (parsedPoint != null && (parsedPoint.latitude != 0.0 || parsedPoint.longitude != 0.0)) {
            return MapLinkResult.Place(parsedPoint, name)
        }
        if (qValue != null) {
            coordinateText(qValue)?.let { return MapLinkResult.Place(it, name) }
        }
        return null
    }

    private fun googlePlaceName(segments: List<String>): String? {
        val idx = segments.indexOf("place")
        if (idx < 0 || idx + 1 >= segments.size) return null
        val raw = decode(segments[idx + 1].replace("+", " "))
        return raw.takeIf { it.isNotBlank() && coordinateText(it) == null }
    }

    fun coordinateText(value: String): Coordinate? {
        val match = coordTextRegex.find(value) ?: return null
        return coordOf(match.groupValues[1], match.groupValues[2])
    }

    private fun coordOf(lat: String, lon: String): Coordinate? {
        val la = lat.toDoubleOrNull() ?: return null
        val lo = lon.toDoubleOrNull() ?: return null
        return Coordinate.of(la, lo)
    }

    private fun parseQuery(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrEmpty()) return emptyMap()
        val map = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            val key = decode(if (eq >= 0) pair.substring(0, eq) else pair).lowercase(Locale.ROOT)
            val rawVal = if (eq >= 0) pair.substring(eq + 1) else ""
            val value = decode(rawVal.replace("+", "%20"))
            if (key !in map) map[key] = value
        }
        return map
    }

    private fun decode(s: String): String = try {
        URLDecoder.decode(s, StandardCharsets.UTF_8.name())
    } catch (_: Exception) {
        s
    }

    private fun extractUrl(token: String): String? {
        var candidate = token
        while (true) {
            val next = unwrap(candidate.trimEnd('.', ',', ';', ':', '!', '?'))
                .trimEnd('.', ',', ';', ':', '!', '?')
            if (next == candidate) break
            candidate = next
        }
        val lower = candidate.lowercase(Locale.ROOT)
        if (!lower.startsWith("http") && !lower.startsWith("geo:")) return null
        return candidate
    }

    private fun unwrap(token: String): String {
        var c = token.trim('<', '>', '"', '\'')
        if (c.startsWith('(')) c = c.substring(1)
        if (c.endsWith(')') && c.count { it == ')' } > c.count { it == '(' }) c = c.substring(0, c.length - 1)
        return c
    }
}
