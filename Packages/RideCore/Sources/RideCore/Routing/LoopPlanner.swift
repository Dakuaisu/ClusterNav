import Foundation

public enum LoopDirection: String, CaseIterable, Sendable, Identifiable {
    case north = "North", northEast = "North-east", east = "East", southEast = "South-east"
    case south = "South", southWest = "South-west", west = "West", northWest = "North-west"

    public var id: String { rawValue }
    public var bearing: Double {
        switch self {
        case .north: 0
        case .northEast: 45
        case .east: 90
        case .southEast: 135
        case .south: 180
        case .southWest: 225
        case .west: 270
        case .northWest: 315
        }
    }
}

public enum LoopPlanner {
    public struct Rating: Sendable, Equatable {
        public let distanceMetres: Double
        public let twistiness: Double
        public let repeatedMetres: Double
        public let value: Double
    }

    /// Each ring starts and ends at `start`; its three interior points are routed in order.
    public static func rings(from start: Coordinate, distanceMetres: Double, direction: LoopDirection) -> [[Coordinate]] {
        guard distanceMetres.isFinite, distanceMetres > 0 else { return [] }
        let radius = distanceMetres / (1.3 * 4 * 2.0.squareRoot())
        let variants = [(-25.0, 1.0), (0.0, -1.0), (25.0, 1.0)]
        return variants.compactMap { rotation, turn in
            let bearing = direction.bearing + rotation
            guard let centre = start.moved(radius, towards: bearing) else { return nil }
            let via = (1...3).compactMap { centre.moved(radius, towards: bearing + 180 + turn * 90 * Double($0)) }
            return via.count == 3 ? [start] + via + [start] : nil
        }
    }

    public static func rating(_ route: PlannedRoute, targetMetres: Double) -> Rating? {
        guard targetMetres.isFinite, targetMetres > 0, let line = RouteLine(route), line.length.isFinite else { return nil }
        let twistiness = Twistiness.score(route), repeated = repeatedMetres(on: line)
        let error = abs(line.length - targetMetres) / targetMetres
        let value = min(twistiness, 600) / 100 - 8 * error - 8 * repeated / line.length
        return Rating(distanceMetres: line.length, twistiness: twistiness, repeatedMetres: repeated, value: value)
    }

    public static func ranked(_ routes: [PlannedRoute], targetMetres: Double) -> [Int] {
        let ratings = routes.map { rating($0, targetMetres: targetMetres) }
        return routes.indices.filter { ratings[$0] != nil }.sorted {
            let a = ratings[$0]!.value, b = ratings[$1]!.value
            return a == b ? $0 < $1 : a > b
        }
    }

    private struct Cell: Hashable { let x: Int; let y: Int }

    private static func repeatedMetres(on line: RouteLine) -> Double {
        let spacing = 50.0, near = 30.0, origin = line.points[0]
        var cells: [Cell: [(index: Int, point: Coordinate)]] = [:]
        var repeated = 0.0
        for (index, along) in stride(from: 0.0, through: line.length, by: spacing).enumerated() {
            let point = line.point(at: along)
            let x = RoutePolyline.turn(from: origin.longitude, to: point.longitude) * 111_320 * cos(origin.latitude * .pi / 180)
            let y = (point.latitude - origin.latitude) * 110_574
            let cell = Cell(x: Int(floor(x / spacing)), y: Int(floor(y / spacing)))
            var seen = false
            for dx in -1...1 {
                for dy in -1...1 where !seen {
                    seen = (cells[Cell(x: cell.x + dx, y: cell.y + dy)] ?? []).contains {
                        index - $0.index > 2 && point.distance(to: $0.point) <= near
                    }
                }
            }
            if seen { repeated += spacing }
            cells[cell, default: []].append((index, point))
        }
        return min(repeated, line.length)
    }
}
