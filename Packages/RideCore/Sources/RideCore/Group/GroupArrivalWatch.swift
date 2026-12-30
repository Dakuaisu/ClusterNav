import Foundation

/// Finds fresh, slow riders who have reached a place, once until they leave it.
public struct GroupArrivalWatch: Sendable {
    public struct Place: Hashable, Sendable {
        public let at: Coordinate
        public let label: String

        public init(at: Coordinate, label: String) {
            self.at = at
            self.label = label
        }
    }

    private struct Key: Hashable {
        let rider: UUID
        let place: Place
    }

    private var announced: Set<Key> = []
    private var awaitingReturn: Set<Key> = []

    public init() {}

    public mutating func check(riders: [GroupRider], places: [Place], now: MonotonicInstant) -> [(rider: String, place: String)] {
        let keys = Set(riders.flatMap { rider in places.map { Key(rider: rider.id, place: $0) } })
        announced.formIntersection(keys)
        awaitingReturn.formIntersection(keys)
        var arrivals: [(rider: String, place: String)] = []
        for rider in riders {
            guard !rider.isStale(at: now), let position = rider.position else { continue }
            for place in places {
                let key = Key(rider: rider.id, place: place)
                let distance = position.at.distance(to: place.at)
                if distance >= 300 {
                    if announced.remove(key) != nil { awaitingReturn.insert(key) }
                    if awaitingReturn.contains(key) { continue }
                } else {
                    awaitingReturn.remove(key)
                }
                guard let speed = position.speed, speed >= 0, speed < 3,
                      distance <= max(80, position.accuracy), announced.insert(key).inserted else { continue }
                arrivals.append((rider.name, place.label))
            }
        }
        return arrivals
    }
}
