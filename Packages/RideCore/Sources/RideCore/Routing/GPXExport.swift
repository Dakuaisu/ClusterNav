import Foundation

/// Routes and plans as GPX files to hand to somebody else.
public enum GPXExport {
    /// The line and its pins. `gaps` as in `GPXFile`. No times and nothing about who rode it.
    public static func route(name: String, points: [Coordinate], gaps: [Int], waypoints: [RouteWaypoint]) -> String {
        var xml = header(name)
        for pin in waypoints {
            xml += "<wpt \(position(pin.at))>" + (pin.name.isEmpty ? "" : "<name>\(escaped(pin.name))</name>")
            xml += (pin.kind == .other ? "" : "<sym>\(pin.kind == .sleep ? "hotel" : pin.kind.rawValue)</sym>") + "</wpt>"
        }
        let breaks = Set(gaps)
        xml += "<trk><name>\(escaped(name))</name><trkseg>"
        for (i, point) in points.enumerated() {
            if i > 0, breaks.contains(i) { xml += "</trkseg><trkseg>" }
            xml += "<trkpt \(position(point))/>"
        }
        return xml + "</trkseg></trk></gpx>"
    }

    /// Without what lies within `metres` of either end, wherever the line passes there: on winding streets the
    /// first 500 m of road can still end next door. Nil when too little would be left. For `id` see `hiddenMetres`.
    public static func withoutEnds(_ points: [Coordinate], gaps: [Int], waypoints: [RouteWaypoint], of id: UUID,
                                   metres: Double = 500) -> (points: [Coordinate], gaps: [Int], waypoints: [RouteWaypoint])? {
        guard let first = points.first, let last = points.last else { return nil }
        let hidden = hiddenMetres(id, atLeast: metres)
        func isHidden(_ at: Coordinate) -> Bool { at.distance(to: first) <= hidden.start || at.distance(to: last) <= hidden.end }
        let breaks = Set(gaps)
        var kept: [Coordinate] = [], keptGaps: [Int] = [], length = 0.0, isBroken = false, leftOut = 0.0
        for (i, point) in points.enumerated() {
            if i > 0, kept.isEmpty { leftOut += points[i - 1].distance(to: point) }
            if breaks.contains(i) { isBroken = true }
            guard !isHidden(point) else {
                isBroken = true
                continue
            }
            if let before = kept.last {
                if isBroken { keptGaps.append(kept.count) } else { length += before.distance(to: point) }
            }
            isBroken = false
            kept.append(point)
        }
        guard kept.count > 1, length >= metres else { return nil }
        return (kept, keptGaps, waypoints.filter { !isHidden($0.at) && $0.alongMetres >= leftOut }.map {
            RouteWaypoint(at: $0.at, name: $0.name, kind: $0.kind, alongMetres: $0.alongMetres - leftOut)
        })
    }

    /// Up to 250 m more at each end. A ride home cut off at exactly the same distance twice would show where home is.
    /// It comes from the number a ride or route has on this phone, which isn't shared, so sharing it again shows no more.
    public static func hiddenMetres(_ id: UUID, atLeast metres: Double) -> (start: Double, end: Double) {
        (metres + Double(id.uuid.0) / 255 * 250, metres + Double(id.uuid.1) / 255 * 250)
    }

    /// The places in riding order, which other apps can read too, and the route choices.
    public static func plan(_ plan: RidePlan) -> String {
        var xml = header(plan.name) + "<rte><name>\(escaped(plan.name))</name>"
        for place in plan.stops + [plan.destination] {
            xml += "<rtept \(position(place.coordinate))><name>\(escaped(place.label))</name></rtept>"
        }
        return xml + "</rte><extensions><cn:plan avoidTolls=\"\(plan.preferences.avoidTolls)\" avoidHighways=\"\(plan.preferences.avoidHighways)\" curviness=\"\(plan.preferences.curviness.rawValue)\" prefersPaved=\"\(plan.preferences.prefersPaved)\"/></extensions></gpx>"
    }

    /// Nil for any GPX file that isn't a plan from ClusterNav.
    public static func readPlan(_ data: Data) -> RidePlan? {
        guard data.count <= 64_000 else { return nil }
        let reader = PlanReader()
        let parser = XMLParser(data: data)
        parser.shouldResolveExternalEntities = false
        parser.delegate = reader
        guard parser.parse(), let preferences = reader.preferences, !reader.isBroken, let end = reader.places.last,
              reader.places.count <= Itinerary.maxStops + 1 else { return nil }
        let places = reader.places.map { Favourite(label: FavouritesList.normalised($0.name, fallback: $0.at), coordinate: $0.at) }
        return RidePlan(name: reader.name.isEmpty ? FavouritesList.normalised(end.name, fallback: end.at) : reader.name,
                        destination: places[places.count - 1], stops: Array(places.dropLast()), preferences: preferences)
    }

    private static func header(_ name: String) -> String {
        """
        <?xml version="1.0" encoding="UTF-8"?><gpx version="1.1" creator="ClusterNav" xmlns="http://www.topografix.com/GPX/1/1" xmlns:cn="urn:clusternav:plan:1"><metadata><name>\(escaped(name))</name></metadata>
        """
    }

    private static func position(_ at: Coordinate) -> String {
        // GPX longitude excludes +180, which is the same meridian as -180.
        String(format: "lat=\"%.7f\" lon=\"%.7f\"", at.latitude, at.longitude >= 179.99999995 ? -180 : at.longitude)
    }

    private static func escaped(_ text: String) -> String {
        var out = ""
        for scalar in text.unicodeScalars {
            switch scalar {
            case "&": out += "&amp;"
            case "<": out += "&lt;"
            case ">": out += "&gt;"
            case "\"": out += "&quot;"
            default:
                let isAllowed = scalar.value >= 0x20 && scalar.value != 0xFFFE && scalar.value != 0xFFFF
                out.unicodeScalars.append(isAllowed ? scalar : " ")
            }
        }
        return out
    }

    private final class PlanReader: NSObject, XMLParserDelegate {
        var name = ""
        var places: [(at: Coordinate, name: String)] = []
        var preferences: RoutePreferences?
        /// A place that can't be read would silently change where the plan leads.
        var isBroken = false
        private var path: [String] = []
        private var text = ""

        func parser(_ parser: XMLParser, didStartElement element: String, namespaceURI: String?, qualifiedName: String?,
                    attributes: [String: String]) {
            path.append(element.split(separator: ":").last.map(String.init) ?? element)
            text = ""
            if path == ["gpx", "rte", "rtept"] {
                if let at = attributes["lat"].flatMap(Double.init).flatMap({ lat in
                    attributes["lon"].flatMap(Double.init).flatMap { Coordinate(latitude: lat, longitude: $0) }
                }) { places.append((at, "")) } else { isBroken = true }
            } else if path == ["gpx", "extensions", "plan"] {
                preferences = RoutePreferences(avoidTolls: attributes["avoidTolls"] == "true", avoidHighways: attributes["avoidHighways"] == "true",
                                               curviness: attributes["curviness"].flatMap(RouteCurviness.init(rawValue:)) ?? .fast,
                                               prefersPaved: attributes["prefersPaved"] == "true")
            }
        }

        func parser(_ parser: XMLParser, foundCharacters string: String) { text += string }
        func parser(_ parser: XMLParser, foundCDATA block: Data) { text += String(decoding: block, as: UTF8.self) }

        func parser(_ parser: XMLParser, didEndElement element: String, namespaceURI: String?, qualifiedName: String?) {
            let value = text.trimmingCharacters(in: .whitespacesAndNewlines)
            if path == ["gpx", "rte", "name"] { name = String(value.prefix(FavouritesList.maxLabelLength)) }
            if path == ["gpx", "rte", "rtept", "name"], !places.isEmpty { places[places.count - 1].name = value }
            path.removeLast()
            text = ""
        }
    }
}
