import Foundation
import RideCore

extension RideTrack {
    struct SpeedSummary: Sendable {
        let averageKmh: Double?
        let maximumKmh: Double?
    }

    /// Averages valid recorded samples across all segments, including stops.
    var speedSummary: SpeedSummary {
        var speeds = RideSpeedAccumulator()
        for segment in segments {
            for point in segment {
                speeds.add(point.speed)
            }
        }
        return SpeedSummary(averageKmh: speeds.averageMetresPerSecond.map { $0 * 3.6 },
                            maximumKmh: speeds.maximumMetresPerSecond.map { $0 * 3.6 })
    }
}

private struct RideSpeedAccumulator {
    private var count = 0
    private var mean = 0.0
    private(set) var maximumMetresPerSecond: Double?

    var averageMetresPerSecond: Double? { count == 0 ? nil : mean }

    mutating func add(_ sample: Double?) {
        guard let speed = nonnegative(sample) else { return }
        count += 1
        mean += (speed - mean) / Double(count)
        maximumMetresPerSecond = max(maximumMetresPerSecond ?? speed, speed)
    }
}

private func nonnegative(_ value: Double?) -> Double? {
    guard let value, value.isFinite, value >= 0 else { return nil }
    return value
}

enum RideGPX {
    /// Encodes the supplied snapshot (already trimmed if requested), not the original ride metadata.
    static func encode(_ track: RideTrack) -> String {
        let summary = Summary(segments: track.segments)
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]

        var xml = ""
        xml.reserveCapacity(512 + 240 * summary.pointCount)
        xml += """
        <?xml version="1.0" encoding="UTF-8"?><gpx version="1.1" creator="ClusterNav" xmlns="http://www.topografix.com/GPX/1/1" xmlns:pv="urn:clusternav:gpx:1"><trk>
        """
        summary.append(to: &xml)
        for segment in track.segments where !segment.isEmpty {
            xml += "<trkseg>"
            for point in segment {
                append(point, formatter: formatter, to: &xml)
            }
            xml += "</trkseg>"
        }
        xml += "</trk></gpx>"
        return xml
    }

    private static func append(_ point: RideTrackPoint, formatter: ISO8601DateFormatter, to xml: inout String) {
        let latitude = decimal(point.coordinate.latitude)
        // GPX longitude includes -180 but excludes +180; these are the same meridian.
        let longitude = decimal(point.coordinate.longitude == 180 ? -180 : point.coordinate.longitude)
        xml += "<trkpt lat=\"\(latitude)\" lon=\"\(longitude)\">"
        if let altitude = point.altitude, altitude.isFinite {
            xml += "<ele>\(decimal(altitude))</ele>"
        }
        if point.timestamp.timeIntervalSinceReferenceDate.isFinite {
            xml += "<time>\(formatter.string(from: point.timestamp))</time>"
        }
        xml += "<extensions>"
        number("horizontalAccuracy", nonnegative(point.horizontalAccuracy), to: &xml) // Legacy tag; metres.
        number("verticalAccuracyMetres", nonnegative(point.verticalAccuracy), to: &xml)
        number("speedMetresPerSecond", nonnegative(point.speed), to: &xml)
        number("speedAccuracyMetresPerSecond", nonnegative(point.speedAccuracy), to: &xml)
        number("courseDegrees", nonnegative(point.course).flatMap { $0 < 360 ? $0 : nil }, to: &xml)
        number("courseAccuracyDegrees", nonnegative(point.courseAccuracy), to: &xml)
        if let navigation = point.navigation {
            xml += "<pv:navigation>"
            text("state", navigation.state, to: &xml)
            integer("sequence", navigation.sequence, to: &xml)
            integer("generation", navigation.generation, to: &xml)
            text("maneuver", navigation.maneuver, to: &xml)
            integer("stepMetres", navigation.stepMetres, to: &xml)
            integer("roundaboutExit", navigation.roundaboutExit, to: &xml)
            text("roundaboutDirection", navigation.roundaboutDirection, to: &xml)
            number("roundaboutAngleDegrees", navigation.roundaboutAngleDegrees, to: &xml)
            text("roundaboutPhase", navigation.roundaboutPhase, to: &xml)
            integer("remainingMetres", navigation.remainingMetres, to: &xml)
            integer("remainingSeconds", navigation.remainingSeconds, to: &xml)
            text("dashboardIntent", navigation.dashboardIntent, to: &xml)
            text("clearReason", navigation.clearReason, to: &xml)
            integer("dashboardIcon", navigation.dashboardIcon, to: &xml)
            integer("dashboardExit", navigation.dashboardExit, to: &xml)
            text("delivery", navigation.delivery, to: &xml)
            xml += "<pv:linkReady>\(navigation.linkReady)</pv:linkReady></pv:navigation>"
        }
        xml += "</extensions></trkpt>"
    }

    private struct Summary {
        private(set) var pointCount = 0
        private var segmentCount = 0
        private var earliest: Date?
        private var latest: Date?
        private var recordedSeconds = 0.0
        private var distanceMetres = 0.0
        private var speeds = RideSpeedAccumulator()
        private var minElevation: Double?
        private var maxElevation: Double?
        private var elevationGain: Double?
        private var elevationLoss: Double?
        /// Where the climb or descent going on in this segment is measured from.
        private var level: Double?
        /// Readings wander by a few metres. Counted second by second that would add up to a mountain.
        private static let noiseMetres = 5.0

        init(segments: [[RideTrackPoint]]) {
            for segment in segments where !segment.isEmpty {
                pointCount += segment.count
                segmentCount += 1
                level = nil
                var previous: RideTrackPoint?
                for point in segment {
                    add(point, after: previous)
                    previous = point
                }
            }
        }

        private mutating func add(_ point: RideTrackPoint, after previous: RideTrackPoint?) {
            if point.timestamp.timeIntervalSinceReferenceDate.isFinite {
                earliest = min(earliest ?? point.timestamp, point.timestamp)
                latest = max(latest ?? point.timestamp, point.timestamp)
                if let previous {
                    let interval = point.timestamp.timeIntervalSince(previous.timestamp)
                    if interval.isFinite, interval > 0 { recordedSeconds += interval }
                }
            }
            if let previous {
                distanceMetres += previous.coordinate.distance(to: point.coordinate)
            }
            speeds.add(point.speed)
            if let altitude = point.reliableAltitude {
                minElevation = min(minElevation ?? altitude, altitude)
                maxElevation = max(maxElevation ?? altitude, altitude)
                let change = altitude - (level ?? altitude), counts = abs(change) >= Self.noiseMetres
                if level != nil {
                    elevationGain = (elevationGain ?? 0) + (counts ? max(0, change) : 0)
                    elevationLoss = (elevationLoss ?? 0) + (counts ? max(0, -change) : 0)
                }
                if level == nil || counts { level = altitude }
            }
        }

        func append(to xml: inout String) {
            xml += "<extensions><pv:summary>"
            integer("pointCount", pointCount, to: &xml)
            integer("segmentCount", segmentCount, to: &xml)
            // Elapsed includes visible gaps; recorded only sums intervals inside segments.
            let elapsed = earliest.flatMap { start in latest?.timeIntervalSince(start) } ?? 0
            number("elapsedSeconds", elapsed, to: &xml)
            number("recordedSeconds", recordedSeconds, to: &xml)
            number("distanceMetres", distanceMetres, to: &xml)
            number("averageSpeedMetresPerSecond", speeds.averageMetresPerSecond, to: &xml)
            number("maxSpeedMetresPerSecond", speeds.maximumMetresPerSecond, to: &xml)
            number("minElevationMetres", minElevation, to: &xml)
            number("maxElevationMetres", maxElevation, to: &xml)
            number("elevationGainMetres", elevationGain, to: &xml)
            number("elevationLossMetres", elevationLoss, to: &xml)
            xml += "</pv:summary></extensions>"
        }
    }

    private static func integer<T: BinaryInteger>(_ tag: String, _ value: T?, to xml: inout String) {
        guard let value else { return }
        xml += "<pv:\(tag)>\(value)</pv:\(tag)>"
    }

    private static func number(_ tag: String, _ value: Double?, to xml: inout String) {
        guard let value, value.isFinite else { return }
        xml += "<pv:\(tag)>\(decimal(value))</pv:\(tag)>"
    }

    private static func decimal(_ value: Double) -> String {
        if value == 0 { return "0.0" }
        let raw = String(value)
        guard let e = raw.firstIndex(of: "e"), let exponent = Int(raw[raw.index(after: e)...]) else { return raw }
        let mantissa = raw[..<e]
        let negative = mantissa.first == "-"
        let unsigned = negative ? mantissa.dropFirst() : mantissa
        let wholeDigits = unsigned.prefix { $0 != "." }.count
        let digits = unsigned.filter { $0 != "." }
        let position = wholeDigits + exponent
        let sign = negative ? "-" : ""
        if position <= 0 {
            return sign + "0." + String(repeating: "0", count: -position) + digits
        }
        if position >= digits.count {
            return sign + digits + String(repeating: "0", count: position - digits.count)
        }
        return sign + String(digits.prefix(position)) + "." + String(digits.dropFirst(position))
    }

    private static func text(_ tag: String, _ value: String?, to xml: inout String) {
        guard let value else { return }
        xml += "<pv:\(tag)>"
        for scalar in value.unicodeScalars {
            switch scalar.value {
            case 0x26: xml += "&amp;"
            case 0x3C: xml += "&lt;"
            case 0x3E: xml += "&gt;"
            case 0x22: xml += "&quot;"
            case 0x27: xml += "&apos;"
            case 0xD: xml += "&#xD;"
            case 0x9, 0xA, 0x20...0xD7FF, 0xE000...0xFFFD, 0x10000...0x10FFFF:
                xml.unicodeScalars.append(scalar)
            default: break
            }
        }
        xml += "</pv:\(tag)>"
    }
}
