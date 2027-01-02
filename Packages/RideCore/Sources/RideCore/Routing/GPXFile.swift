import Foundation

/// Heights along a line, in metres.
public struct ElevationProfile: Sendable, Equatable, Codable {
    static let sampleCount = 80

    public let ascent: Double
    public let descent: Double
    /// Evenly spaced by distance, rounded to a metre.
    public let samples: [Double]
    public var highest: Double { samples.max() ?? 0 }

    init(ascent: Double, descent: Double, samples: [Double]) {
        self.ascent = ascent
        self.descent = descent
        self.samples = samples
    }

    /// Heights wander by a few metres; a change smaller than `noiseMetres` is not a climb.
    /// Nil when too few points have a height to say anything about the whole line.
    public init?(_ points: [(coordinate: Coordinate, elevation: Double?)], noiseMetres: Double = 5) {
        var known: [(along: Double, height: Double)] = []
        var along = 0.0
        for (i, point) in points.enumerated() {
            if i > 0 { along += points[i - 1].coordinate.distance(to: point.coordinate) }
            if let height = point.elevation { known.append((along, height)) }
        }
        guard along > 0, known.count >= 2, Double(known.count) >= 0.8 * Double(points.count) else { return nil }
        var ascent = 0.0, descent = 0.0, reference = known[0].height
        for (_, height) in known where abs(height - reference) >= noiseMetres {
            if height > reference { ascent += height - reference } else { descent += reference - height }
            reference = height
        }
        var next = 1
        let samples = (0..<Self.sampleCount).map { i -> Double in
            let at = along * Double(i) / Double(Self.sampleCount - 1)
            while next < known.count - 1, known[next].along < at { next += 1 }
            let a = known[next - 1], b = known[next]
            let t = b.along > a.along ? min(max((at - a.along) / (b.along - a.along), 0), 1) : 0
            return (a.height + (b.height - a.height) * t).rounded()
        }
        self.init(ascent: ascent.rounded(), descent: descent.rounded(), samples: samples)
    }

    public var reversed: ElevationProfile {
        ElevationProfile(ascent: descent, descent: ascent, samples: samples.reversed())
    }
}

/// A line to ride, read from a GPX file.
public struct GPXFile: Sendable, Equatable {
    public enum Problem: Error, Sendable, Equatable {
        case tooLarge
        case unreadable
        case noLine
        /// A list of waypoints: lines between them would not follow any road.
        case tooSparse
    }

    /// A day of riding recorded with ClusterNav is about 1 KB a point.
    public static let maxBytes = 40_000_000
    public static let maxPoints = 10_000
    static let minimumSpacingMetres = 5.0
    static let maxAverageSpacingMetres = 200.0
    /// Recordings often split where nothing is missing.
    static let minimumGapMetres = 100.0

    public let name: String?
    public let points: [Coordinate]
    public let distanceMetres: Double
    /// Indices of points that don't continue the road from the point before, because the
    /// recording stopped there and carried on elsewhere.
    public let gaps: [Int]
    /// The longest straight jump between two points, e.g. where a recording was paused.
    public let longestGapMetres: Double
    /// From the recorded times, when every point has a believable one.
    public let recordedSeconds: Double?
    public let elevation: ElevationProfile?
    public let waypoints: [RouteWaypoint]

    public static func generated(points: [Coordinate], name: String? = nil, seconds: Double? = nil) throws(Problem) -> GPXFile {
        let line = thinned([densified(points)]).first ?? []
        guard line.count >= 2 else { throw .noLine }
        let distances = zip(line, line.dropFirst()).map { $0.distance(to: $1) }
        let distance = distances.reduce(0, +)
        guard distance >= 100 else { throw .noLine }
        let duration = seconds.flatMap { $0.isFinite && $0 > 0 ? $0 : nil }
        return GPXFile(name: name.map { String($0.prefix(FavouritesList.maxLabelLength)) }, points: line,
                       distanceMetres: distance, gaps: [], longestGapMetres: distances.max() ?? 0,
                       recordedSeconds: duration, elevation: nil, waypoints: [])
    }

    private static func densified(_ points: [Coordinate]) -> [Coordinate] {
        let total = zip(points, points.dropFirst()).reduce(0.0) { $0 + $1.0.distance(to: $1.1) }
        guard total.isFinite, let last = points.last else { return points }
        let spacing = max(100, total / 8_000)
        var dense: [Coordinate] = []
        for (a, b) in zip(points, points.dropFirst()) {
            dense.append(a)
            let count = max(1, Int((a.distance(to: b) / spacing).rounded(.up)))
            let longitude = RoutePolyline.turn(from: a.longitude, to: b.longitude)
            for i in 1..<count {
                let fraction = Double(i) / Double(count)
                if let point = Coordinate(latitude: a.latitude + (b.latitude - a.latitude) * fraction,
                                          longitude: RoutePolyline.turn(from: 0, to: a.longitude + longitude * fraction)) {
                    dense.append(point)
                }
            }
        }
        dense.append(last)
        return dense
    }

    public static func parse(_ data: Data) throws(Problem) -> GPXFile {
        guard data.count <= maxBytes else { throw .tooLarge }
        let reader = Reader()
        let parser = XMLParser(data: data)
        parser.shouldResolveExternalEntities = false
        parser.delegate = reader
        guard parser.parse(), reader.sawGPX else { throw .unreadable }
        // A planned route's own track is denser than its route points, so it wins.
        let segments = reader.track.reduce(0) { $0 + $1.count } >= 2 ? reader.track.filter { !$0.isEmpty } : [reader.route]
        let raw = segments.flatMap { $0 }
        let parts = thinned(segments.map { $0.map(\.coordinate) })
        let line = parts.flatMap { $0 }
        guard line.count >= 2 else { throw .noLine }
        var starts: [Int] = []
        for part in parts.dropLast() { starts.append((starts.last ?? 0) + part.count) }
        let steps = zip(line, line.dropFirst()).map { $0.distance(to: $1) }
        let distance = steps.reduce(0, +)
        // Where the recording was paused there is no road to draw, however far the next part is.
        let jumps = starts.reduce(0) { $0 + steps[$1 - 1] }
        guard distance - jumps >= 100 else { throw .noLine }
        guard distance - jumps <= maxAverageSpacingMetres * Double(max(steps.count - starts.count, 1)) else { throw .tooSparse }
        var seconds: Double?
        let times = raw.compactMap(\.time)
        if times.count == raw.count, let first = times.first, let last = times.last {
            let elapsed = last.timeIntervalSince(first)
            if elapsed > 0, (1.5...50).contains(distance / elapsed) { seconds = elapsed }
        }
        return GPXFile(name: reader.name.map { String($0.prefix(FavouritesList.maxLabelLength)) },
                       points: line, distanceMetres: distance,
                       gaps: starts.filter { steps[$0 - 1] > minimumGapMetres }, longestGapMetres: steps.max() ?? 0, recordedSeconds: seconds,
                       elevation: ElevationProfile(raw.map { ($0.coordinate, $0.elevation) }),
                       waypoints: RouteWaypoint.along(line, metres: distance, reader.waypoints))
    }

    /// Drops the jitter of a recording standing still, and enough detail to stay under the cap.
    static func thinned(_ segments: [[Coordinate]]) -> [[Coordinate]] {
        var spacing = minimumSpacingMetres
        while true {
            let thin = segments.map { points in
                var kept: [Coordinate] = []
                for point in points where kept.last.map({ $0.distance(to: point) >= spacing }) ?? true { kept.append(point) }
                // The end counts, but not instead of the last bend before it.
                if let end = points.last, let last = kept.last, last != end,
                   kept.count > 1 || last.distance(to: end) >= minimumSpacingMetres {
                    if last.distance(to: end) < minimumSpacingMetres { kept[kept.count - 1] = end } else { kept.append(end) }
                }
                return kept
            }
            // More segments than points allowed can't be thinned within them.
            if thin.reduce(0, { $0 + $1.count }) <= maxPoints { return thin }
            if thin.allSatisfy({ $0.count <= 2 }) { return thinned([thin.flatMap { $0 }]) }
            spacing *= 1.5
        }
    }

    private final class Reader: NSObject, XMLParserDelegate {
        var sawGPX = false
        var name: String?
        typealias Point = (coordinate: Coordinate, time: Date?, elevation: Double?)
        var track: [[Point]] = []
        var route: [Point] = []
        var waypoints: [(at: Coordinate, name: String, symbol: String)] = []
        private var pin: (at: Coordinate, name: String, symbol: String)?
        private static let maxWaypoints = 2_000
        private var path: [String] = []
        private var text = ""
        private var pending: Point?
        private let plain = ISO8601DateFormatter()
        private let fractional = ISO8601DateFormatter()

        override init() {
            fractional.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        }

        private func local(_ element: String) -> String {
            element.split(separator: ":").last.map(String.init) ?? element
        }

        func parser(_ parser: XMLParser, didStartElement element: String, namespaceURI: String?, qualifiedName: String?,
                    attributes: [String: String]) {
            let element = local(element)
            path.append(element)
            text = ""
            if element == "trkseg" { track.append([]) }
            if path.count == 1 { sawGPX = element == "gpx" }
            if element == "trkpt" || element == "rtept" {
                pending = place(attributes).map { ($0, nil, nil) }
            } else if element == "wpt", waypoints.count < Self.maxWaypoints {
                pin = place(attributes).map { ($0, "", "") }
            }
        }

        private func place(_ attributes: [String: String]) -> Coordinate? {
            attributes["lat"].flatMap(Double.init).flatMap { lat in
                attributes["lon"].flatMap(Double.init).flatMap { Coordinate(latitude: lat, longitude: $0) }
            }
        }

        func parser(_ parser: XMLParser, foundCharacters string: String) {
            text += string
        }

        func parser(_ parser: XMLParser, foundCDATA block: Data) {
            text += String(decoding: block, as: UTF8.self)
        }

        func parser(_ parser: XMLParser, didEndElement element: String, namespaceURI: String?, qualifiedName: String?) {
            let parent = path.dropLast().last
            switch path.last {
            case "name" where name == nil && ["trk", "rte", "metadata"].contains(parent):
                let written = text.trimmingCharacters(in: .whitespacesAndNewlines)
                if !written.isEmpty { name = written }
            case "time" where parent == "trkpt" || parent == "rtept":
                let value = text.trimmingCharacters(in: .whitespacesAndNewlines)
                pending?.time = plain.date(from: value) ?? fractional.date(from: value)
            case "ele" where parent == "trkpt" || parent == "rtept":
                pending?.elevation = Double(text.trimmingCharacters(in: .whitespacesAndNewlines))
                    .flatMap { (-500...9_000).contains($0) ? $0 : nil }
            case "name" where parent == "wpt":
                pin?.name = text
            case "sym" where parent == "wpt", "type" where parent == "wpt":
                pin?.symbol += " " + text
            case "wpt":
                if let pin { waypoints.append(pin) }
                pin = nil
            case "trkpt":
                if let pending, !track.isEmpty { track[track.count - 1].append(pending) }
                pending = nil
            case "rtept":
                if let pending { route.append(pending) }
                pending = nil
            default: break
            }
            path.removeLast()
            text = ""
        }
    }
}
