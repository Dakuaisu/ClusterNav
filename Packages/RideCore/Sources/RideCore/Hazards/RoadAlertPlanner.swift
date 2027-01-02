import Foundation

/// Decides which road alerts are ahead and close enough to mention once per pass.
public struct RoadAlertPlanner<ID: Hashable & Sendable>: Sendable {
    public struct Candidate: Sendable {
        public let id: ID
        public let at: Coordinate
        public let bearing: Double?
        public let oneway: Bool

        public init(id: ID, at: Coordinate, bearing: Double? = nil, oneway: Bool = false) {
            self.id = id
            self.at = at
            self.bearing = bearing
            self.oneway = oneway
        }
    }

    public struct Alert: Sendable {
        public let id: ID
        public let metres: Int
    }

    private let leastLead: Double
    private let mostLead: Double
    private let seconds: Double
    private var alerted: Set<ID> = []

    public init(leastLead: Double, mostLead: Double = 400, seconds: Double = 12) {
        self.leastLead = leastLead
        self.mostLead = mostLead
        self.seconds = seconds
    }

    public mutating func check(_ candidates: [Candidate], from sample: LocationSample,
                               route: (line: RouteLine, along: Double)?) -> [Alert] {
        for candidate in candidates where sample.coordinate.distance(to: candidate.at) > 1_000 { alerted.remove(candidate.id) }
        guard let speed = sample.speed, speed >= 3, let course = sample.course else { return [] }
        let lead = min(max(speed * seconds, leastLead), mostLead)
        var result: [Alert] = []
        for candidate in candidates {
            let distance = sample.coordinate.distance(to: candidate.at)
            let angle = RoutePolyline.turn(from: course, to: sample.coordinate.bearing(to: candidate.at))
            let routeDistance: Double? = route.flatMap { current in
                current.line.along(candidate.at, near: current.along, within: 40).map { $0 - current.along }
            }
            let forward = routeDistance ?? distance * cos(angle * .pi / 180)
            if forward < -100 { alerted.remove(candidate.id) }
            guard !alerted.contains(candidate.id), forward > 0 else { continue }
            let metres: Double
            if let routeDistance {
                metres = routeDistance
            } else {
                guard route == nil, abs(angle) <= 45, distance * abs(sin(angle * .pi / 180)) <= 30 else { continue }
                metres = distance
            }
            guard metres <= lead else { continue }
            if let bearing = candidate.bearing {
                let difference = abs(RoutePolyline.turn(from: course, to: bearing))
                guard difference <= 45 || (!candidate.oneway && difference >= 135) else { continue }
            }
            alerted.insert(candidate.id)
            result.append(Alert(id: candidate.id, metres: Int(metres.rounded())))
        }
        return result
    }
}
