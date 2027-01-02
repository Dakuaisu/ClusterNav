import Foundation
import RideCore

/// Turns the answer of the routing engine on the phone (Valhalla 3.9.2) into routes that the app can guide along.
/// Pure, and the only place that knows what the engine's numbers mean.
enum OnDeviceRouteMapper {
    static func result(_ answer: Result<String, OnDeviceEngineFailure>) -> Result<[PlannedCandidate], RouteRequestFailure> {
        switch answer {
        case .success(let json): candidates(from: Data(json.utf8)).map(Result.success) ?? .failure(.other("on-device answer unreadable"))
        case .failure(.notReady): .failure(.noOfflineMap)
        case .failure(.engine(let code)): .failure(failure(code: code))
        }
    }

    static func failure(code: Int) -> RouteRequestFailure {
        switch code {
        case 171, 441: .unreachable("The offline map has no road near the start or the end of this trip.")
        case 442: .noRoute
        case 170: .noOfflineMap
        case 154: .other("route too long")
        default: .other("on-device \(code)")
        }
    }

    // MARK: The answer

    private struct Answer: Decodable {
        struct Alternate: Decodable {
            private struct Entry: Decodable { let trip: Trip }
            let trip: Trip?
            init(from decoder: Decoder) { trip = try? Entry(from: decoder).trip }
        }
        let trip: Trip
        let alternates: [Alternate]?
    }

    private struct Trip: Decodable {
        struct Summary: Decodable {
            let time, length: Double
            let has_toll, has_highway: Bool?
        }
        let legs: [Leg]
        let summary: Summary
        let units: String?
    }

    private struct Leg: Decodable {
        let shape: String
        let maneuvers: [Turn]
    }

    private struct Turn: Decodable {
        let type: Int
        let begin_shape_index, end_shape_index: Int
        let length: Double?
        let street_names, begin_street_names: [String]?
        let roundabout_exit_count: Int?

        var road: String? { roadName(begin_street_names) ?? roadName(street_names) }
    }

    /// Nil when any part of it makes no sense: half a route is worse than none.
    static func candidates(from json: Data) -> [PlannedCandidate]? {
        guard let answer = try? JSONDecoder().decode(Answer.self, from: json) else { return nil }
        guard let first = candidate(answer.trip, id: 0) else { return nil }
        var found = [first]
        for alternate in answer.alternates ?? [] {
            if let trip = alternate.trip, let route = candidate(trip, id: found.count) { found.append(route) }
            if found.count == 3 { break }
        }
        return found.sorted { $0.option.expectedSeconds < $1.option.expectedSeconds }
    }

    private static func candidate(_ trip: Trip, id: Int) -> PlannedCandidate? {
        guard let turns = turns(trip.legs), trip.summary.time.isFinite, trip.summary.time >= 0, trip.summary.length.isFinite else { return nil }
        let route = PlannedRoute(steps: steps(turns), expectedTravelSeconds: trip.summary.time)
        let named = turns.filter { $0.turn.road != nil }.max { ($0.turn.length ?? 0) < ($1.turn.length ?? 0) }
        let option = RouteOption(id: id, name: named.flatMap { roadName($0.turn.street_names) ?? $0.turn.road } ?? "",
                                 distanceMetres: trip.summary.length * (trip.units == "miles" ? 1_609.344 : 1_000),
                                 expectedSeconds: trip.summary.time, hasTolls: trip.summary.has_toll ?? false,
                                 hasHighways: trip.summary.has_highway ?? false, twistiness: Twistiness.score(route), source: .onDevice)
        return PlannedCandidate(route: route, line: turns.reduce(into: []) { join(&$0, $1.after) }, option: option)
    }

    // MARK: Turns and steps

    /// A maneuver, and the road from it to the next one.
    private struct Placed {
        let turn: Turn
        var after: [Coordinate]
    }

    /// All legs as one ride: a stop on the way is neither an arrival nor a new start.
    private static func turns(_ legs: [Leg]) -> [Placed]? {
        var all: [Placed] = []
        for leg in legs {
            guard let points = decodePolyline6(leg.shape), leg.maneuvers.count >= 2 else { return nil }
            var reached = 0
            var placed: [Placed] = []
            for turn in leg.maneuvers {
                guard turn.begin_shape_index >= reached, turn.end_shape_index >= turn.begin_shape_index,
                      turn.end_shape_index < points.count else { return nil }
                reached = turn.begin_shape_index
                placed.append(Placed(turn: turn, after: Array(points[turn.begin_shape_index...turn.end_shape_index])))
            }
            if all.isEmpty {
                all = placed
            } else {
                all.removeLast()
                join(&all[all.count - 1].after, placed[0].after)
                all += placed.dropFirst()
            }
        }
        return all.isEmpty ? nil : all
    }

    /// The engine says what to do at the beginning of each stretch; a step of the app's says it at the end. So every
    /// maneuver moves onto the stretch before it. Going into a roundabout and out of it are two for the engine and one here.
    private static func steps(_ turns: [Placed]) -> [PlannedStep] {
        var steps: [PlannedStep] = []
        var road = turns[0].after
        var next = 1
        while next < turns.count {
            let turn = turns[next].turn
            if turn.type == enterRoundabout, next + 1 < turns.count, turns[next + 1].turn.type == leaveRoundabout {
                join(&road, turns[next].after)
                steps.append(PlannedStep(points: road, instructions: "", maneuver: .roundaboutClockwise, road: turns[next + 1].turn.road,
                                         roundaboutExit: turn.roundabout_exit_count.flatMap { $0 >= 1 ? $0 : nil }))
                next += 1
            } else {
                // Leaving a ring that the route began on has no number to say.
                steps.append(PlannedStep(points: road, instructions: "", maneuver: maneuver(type: turn.type) ?? .unsupported, road: turn.road))
            }
            road = turns[next].after
            next += 1
        }
        return steps
    }

    private static func join(_ points: inout [Coordinate], _ more: [Coordinate]) {
        points += points.last != nil && points.last == more.first ? more.dropFirst() : more[...]
    }

    private static let enterRoundabout = 26, leaveRoundabout = 27

    /// Nil for the start of a route. Complete for 3.9.2; what isn't named has no sign that would be right.
    static func maneuver(type: Int) -> Maneuver? {
        switch type {
        case 1, 2, 3: nil
        case 4, 5, 6: .arrival
        // The road changes its name, goes on, or leaves a ferry.
        case 7, 8, 17, 22, 29: .straight
        case 9: .slightRight
        case 10: .turnRight
        case 11: .sharpRight
        case 12: .uTurnRight
        case 13: .uTurnLeft
        case 14: .sharpLeft
        case 15: .turnLeft
        case 16: .slightLeft
        case 18, 20: .rampRight
        case 19, 21: .rampLeft
        case 23: .keepRight
        case 24: .keepLeft
        case 25, 37, 38: .merge
        // Which way round follows from the side of the road, as with every roundabout.
        case leaveRoundabout: .roundaboutClockwise
        case 28: .ferry
        default: .unsupported
        }
    }

    // MARK: Text

    /// The voices are English or Spanish and most dashboards print ASCII, so a name without a Latin letter or digit is left out.
    static func roadName(_ names: [String]?) -> String? {
        names?.lazy.map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }.first { name in
            name.unicodeScalars.contains { $0.isASCII && $0.properties.isAlphabetic || ("0"..."9").contains($0) }
        }
    }

    /// Google's polyline encoding, with six decimals and not the usual five.
    static func decodePolyline6(_ text: String) -> [Coordinate]? {
        var points: [Coordinate] = [], latitude = 0, longitude = 0
        var bytes = text.utf8.makeIterator()
        func number(first: UInt8) -> Int? {
            var result = 0, shift = 0, byte = first
            while true {
                guard (63...126).contains(byte), shift <= 35 else { return nil }
                let bits = byte - 63
                result |= Int(bits & 0x1F) << shift
                shift += 5
                if bits < 0x20 { return result & 1 == 1 ? ~(result >> 1) : result >> 1 }
                guard let more = bytes.next() else { return nil }
                byte = more
            }
        }
        while let first = bytes.next() {
            guard let up = number(first: first), let second = bytes.next(), let across = number(first: second) else { return nil }
            latitude += up
            longitude += across
            guard let point = Coordinate(latitude: Double(latitude) / 1e6, longitude: Double(longitude) / 1e6) else { return nil }
            points.append(point)
        }
        return points.count >= 2 ? points : nil
    }
}
