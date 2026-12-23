import Foundation

/// Whether one of several routes calculated just now beats the one being ridden.
public enum FasterRoute {
    public struct Find: Sendable, Equatable {
        /// Which of the candidates.
        public let index: Int
        public let savedSeconds: Double
        /// How far ahead it leaves the road being ridden.
        public let forkMetres: Double
    }

    static let sameRoadMetres = 50.0
    static let leastForkMetres = 300.0
    /// Enough to hear about it, look and tap.
    static let warningSeconds = 30.0

    /// `secondsLeft` is only the ride's own estimate, which knows nothing of traffic since the
    /// route was calculated. It counts only when none of the candidates is the road being ridden.
    public static func find(among candidates: [PlannedRoute], riding line: RouteLine, along: Double,
                            secondsLeft: Double, speed: Double) -> Find? {
        guard let rest = RouteLine(points: line.ahead(from: along, metres: line.length)) else { return nil }
        let forks = candidates.map { RouteLine($0).map { fork(of: $0, from: rest) } }
        var current = secondsLeft
        if let same = candidates.indices.filter({ forks[$0] == .some(.none) }).map({ candidates[$0].expectedTravelSeconds }).min() {
            current = same
        }
        let least = max(leastForkMetres, speed * warningSeconds)
        let finds = candidates.indices.compactMap { index -> Find? in
            guard case .some(.some(let fork)) = forks[index], fork >= least else { return nil }
            return Find(index: index, savedSeconds: current - candidates[index].expectedTravelSeconds, forkMetres: fork)
        }
        guard let best = finds.max(by: { $0.savedSeconds < $1.savedSeconds }),
              best.savedSeconds >= worthwhile(current) else { return nil }
        return best
    }

    /// A tenth of the time left, but between two and five minutes.
    static func worthwhile(_ seconds: Double) -> Double { min(max(seconds / 10, 120), 300) }

    /// Nil when it is the same road all the way.
    private static func fork(of candidate: RouteLine, from rest: RouteLine) -> Double? {
        stride(from: 0, to: candidate.length, by: sameRoadMetres).first {
            rest.along(candidate.point(at: $0), near: $0, within: sameRoadMetres) == nil
        }
    }
}
