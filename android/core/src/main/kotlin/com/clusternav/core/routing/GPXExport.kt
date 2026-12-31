package com.clusternav.core.routing

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.destinations.Favourite
import com.clusternav.core.destinations.FavouritesList
import com.clusternav.core.destinations.RidePlan
import com.clusternav.core.session.Itinerary
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.util.Locale
import java.util.UUID
import javax.xml.XMLConstants
import javax.xml.parsers.SAXParserFactory

data class TrimmedRoute(
    val points: List<Coordinate>,
    val gaps: List<Int>,
    val waypoints: List<RouteWaypoint>,
    val distanceMetres: Double = 0.0
)

object GPXExport {
    fun route(
        name: String,
        points: List<Coordinate>,
        gaps: List<Int>,
        waypoints: List<RouteWaypoint>
    ): String {
        val sb = StringBuilder()
        sb.append(header(name))
        for (pin in waypoints) {
            sb.append("<wpt ").append(position(pin.at)).append('>')
            if (pin.name.isNotEmpty()) sb.append("<name>").append(escaped(pin.name)).append("</name>")
            if (pin.kind != RouteWaypoint.Kind.OTHER) {
                val sym = if (pin.kind == RouteWaypoint.Kind.SLEEP) "hotel" else pin.kind.name.lowercase(Locale.ROOT)
                sb.append("<sym>").append(sym).append("</sym>")
            }
            sb.append("</wpt>")
        }
        val breaks = gaps.toSet()
        if (name.isBlank()) {
            sb.append("<trk><trkseg>")
        } else {
            sb.append("<trk><name>").append(escaped(name)).append("</name><trkseg>")
        }
        for (i in points.indices) {
            if (i > 0 && i in breaks) sb.append("</trkseg><trkseg>")
            sb.append("<trkpt ").append(position(points[i])).append("/>")
        }
        sb.append("</trkseg></trk></gpx>")
        return sb.toString()
    }

    fun trimmedRide(points: List<Coordinate>, gaps: List<Int>): String =
        route("", points, gaps, emptyList())

    fun withoutEnds(
        points: List<Coordinate>,
        gaps: List<Int>,
        waypoints: List<RouteWaypoint>,
        id: UUID,
        metres: Double = 500.0
    ): TrimmedRoute? {
        if (points.isEmpty()) return null
        val first = points.first()
        val last = points.last()
        val (hiddenStart, hiddenEnd) = hiddenMetres(id, metres)
        fun isHidden(at: Coordinate): Boolean =
            at.distanceTo(first) <= hiddenStart || at.distanceTo(last) <= hiddenEnd

        val breaks = gaps.toSet()
        val kept = mutableListOf<Coordinate>()
        val keptGaps = mutableListOf<Int>()
        var length = 0.0
        var isBroken = false
        var leftOut = 0.0

        for (i in points.indices) {
            val point = points[i]
            if (i > 0 && kept.isEmpty()) leftOut += points[i - 1].distanceTo(point)
            if (i in breaks) isBroken = true
            if (isHidden(point)) {
                isBroken = true
                continue
            }
            val before = kept.lastOrNull()
            if (before != null) {
                if (isBroken) keptGaps.add(kept.size) else length += before.distanceTo(point)
            }
            isBroken = false
            kept.add(point)
        }
        if (kept.size <= 1 || length < metres) return null
        val keptWaypoints = waypoints.filter { !isHidden(it.at) && it.alongMetres >= leftOut }
            .map { it.copy(name = "", alongMetres = it.alongMetres - leftOut) }
        return TrimmedRoute(kept, keptGaps, keptWaypoints, distanceMetres = length)
    }

    fun hiddenMetres(id: UUID, atLeastMetres: Double): Pair<Double, Double> {
        val bytes = ByteBuffer.allocate(16)
            .putLong(id.mostSignificantBits)
            .putLong(id.leastSignificantBits)
            .array()
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        return (atLeastMetres + b0 / 255.0 * 250.0) to (atLeastMetres + b1 / 255.0 * 250.0)
    }

    fun plan(plan: RidePlan): String {
        val sb = StringBuilder()
        sb.append(header(plan.name))
        sb.append("<rte><name>").append(escaped(plan.name)).append("</name>")
        for (place in plan.cappedStops + plan.destination) {
            sb.append("<rtept ").append(position(place.coordinate)).append('>')
            sb.append("<name>").append(escaped(place.label)).append("</name></rtept>")
        }
        sb.append("</rte><extensions><cn:plan avoidTolls=\"")
            .append(plan.preferences.avoidTolls)
            .append("\" avoidHighways=\"")
            .append(plan.preferences.avoidHighways)
            .append("\" curviness=\"")
            .append(plan.preferences.curviness.wireValue)
            .append("\" prefersPaved=\"")
            .append(plan.preferences.prefersPaved)
            .append("\"/></extensions></gpx>")
        return sb.toString()
    }

    fun readPlan(data: ByteArray): RidePlan? {
        if (data.size > 64_000) return null
        val reader = PlanReader()
        try {
            val factory = SAXParserFactory.newInstance()
            factory.isNamespaceAware = true
            for (feature in listOf(
                XMLConstants.FEATURE_SECURE_PROCESSING to true,
                "http://apache.org/xml/features/disallow-doctype-decl" to true,
                "http://xml.org/sax/features/external-general-entities" to false,
                "http://xml.org/sax/features/external-parameter-entities" to false,
                "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false
            )) {
                try {
                    factory.setFeature(feature.first, feature.second)
                } catch (_: Exception) {
                }
            }
            factory.newSAXParser().parse(InputSource(ByteArrayInputStream(data)), reader)
        } catch (_: Exception) {
            return null
        }
        val prefs = reader.preferences ?: return null
        if (reader.isBroken || reader.places.isEmpty() || reader.places.size > Itinerary.MAX_STOPS + 1) return null
        val places = reader.places.map { (coord, label) ->
            Favourite(label = FavouritesList.normalised(label, coord), coordinate = coord)
        }
        val end = places.last()
        val planName = reader.name.ifEmpty { end.label }
        return RidePlan(
            name = planName,
            destination = end,
            stops = places.dropLast(1),
            preferences = prefs
        )
    }

    private fun header(name: String): String {
        val metadata = if (name.isBlank()) "" else "<metadata><name>${escaped(name)}</name></metadata>"
        return "<?xml version=\"1.0\" encoding=\"UTF-8\"?><gpx version=\"1.1\" creator=\"ClusterNav\" xmlns=\"http://www.topografix.com/GPX/1/1\" xmlns:cn=\"urn:clusternav:plan:1\">$metadata"
    }

    private fun position(at: Coordinate): String {
        val lon = if (at.longitude >= 179.99999995) -180.0 else at.longitude
        return String.format(Locale.ROOT, "lat=\"%.7f\" lon=\"%.7f\"", at.latitude, lon)
    }

    private fun escaped(text: String): String {
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            when (cp) {
                '&'.code -> sb.append("&amp;")
                '<'.code -> sb.append("&lt;")
                '>'.code -> sb.append("&gt;")
                '"'.code -> sb.append("&quot;")
                else -> {
                    if (cp >= 0x20 && cp != 0xFFFE && cp != 0xFFFF) sb.appendCodePoint(cp) else sb.append(' ')
                }
            }
            i += Character.charCount(cp)
        }
        return sb.toString()
    }

    private class PlanReader : DefaultHandler() {
        var name = ""
        val places = mutableListOf<Pair<Coordinate, String>>()
        var preferences: RoutePreferences? = null
        var isBroken = false
        private val path = mutableListOf<String>()
        private val text = StringBuilder()

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
            val elem = localName?.ifEmpty { null } ?: qName.orEmpty().substringAfterLast(':')
            path.add(elem)
            text.setLength(0)
            if (path == listOf("gpx", "rte", "rtept")) {
                val lat = attributes?.getValue("lat")?.toDoubleOrNull()
                val lon = attributes?.getValue("lon")?.toDoubleOrNull()
                val coord = if (lat != null && lon != null) Coordinate.of(lat, lon) else null
                if (coord != null) places.add(coord to "") else isBroken = true
            } else if (path == listOf("gpx", "extensions", "plan")) {
                preferences = RoutePreferences(
                    avoidTolls = attributes?.getValue("avoidTolls") == "true",
                    avoidHighways = attributes?.getValue("avoidHighways") == "true",
                    curviness = RouteCurviness.fromWire(attributes?.getValue("curviness")),
                    prefersPaved = attributes?.getValue("prefersPaved") == "true"
                )
            }
        }

        override fun characters(ch: CharArray?, start: Int, length: Int) {
            if (ch != null) text.append(ch, start, length)
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val value = text.toString().trim()
            if (path == listOf("gpx", "rte", "name")) {
                name = value.take(FavouritesList.MAX_LABEL_LENGTH).trim()
            }
            if (path == listOf("gpx", "rte", "rtept", "name") && places.isNotEmpty()) {
                val last = places.last()
                places[places.lastIndex] = last.first to value
            }
            if (path.isNotEmpty()) path.removeAt(path.lastIndex)
            text.setLength(0)
        }
    }
}
