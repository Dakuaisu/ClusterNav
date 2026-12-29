import Foundation

/// One place on the route and the estimated time the rider reaches it.
public struct WeatherSample: Sendable, Equatable {
    public let coordinate: Coordinate
    public let arrival: Date

    public init(coordinate: Coordinate, arrival: Date) {
        self.coordinate = coordinate
        self.arrival = arrival
    }
}

public enum WeatherSampler {
    /// The ends, a midpoint or the highest point, and up to two planned stops.
    /// Arrival times do not include time spent at a stop.
    public static func samples(along line: RouteLine, departing: Date, stops: [Coordinate] = [],
                               elevation: ElevationProfile? = nil, elevationLine: RouteLine? = nil) -> [WeatherSample] {
        guard line.length.isFinite, line.length > 0, line.seconds.isFinite, line.seconds >= 0 else { return [] }
        var middle = 0.5
        if let heights = elevation?.samples, heights.count > 2,
           let highest = heights.indices.filter({ heights[$0].isFinite }).max(by: { heights[$0] < heights[$1] }),
           highest > 0, highest < heights.count - 1 {
            let saved = elevationLine ?? line
            let peak = saved.point(at: saved.length * Double(highest) / Double(heights.count - 1))
            if let projected = line.nearest(to: peak, from: 0, to: line.length), projected.offset < 50,
               projected.along > 50, projected.along < line.length - 50 {
                middle = projected.along / line.length
            }
        }

        let anchors = [0.0, line.length * middle, line.length]
        let onRoute = stops.compactMap { stop in
            line.nearest(to: stop, from: 0, to: line.length).map { (coordinate: stop, along: $0.along) }
        }.sorted { $0.along < $1.along }
        var distinct: [(coordinate: Coordinate, along: Double)] = []
        for stop in onRoute where !anchors.contains(where: { abs($0 - stop.along) < 50 })
            && !distinct.contains(where: { abs($0.along - stop.along) < 50 }) {
            distinct.append(stop)
        }
        let selected = distinct.count > 2 ? [distinct[0], distinct[distinct.count - 1]] : distinct
        let positions = [(coordinate: line.point(at: 0), along: 0.0),
                         (coordinate: line.point(at: line.length * middle), along: line.length * middle)]
            + selected + [(coordinate: line.point(at: line.length), along: line.length)]
        return positions.sorted { $0.along < $1.along }.map {
            WeatherSample(coordinate: $0.coordinate, arrival: departing.addingTimeInterval(line.seconds * $0.along / line.length))
        }
    }
}
