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

    public struct Check: Sendable, Equatable {
        public let faster: Find?
        /// What the road being ridden takes now; nil when it isn't among the candidates.
        public let secondsLeft: Double?
    }

    static let sameRoadMetres = 50.0
    /// Further to the side than two drawings of the same road are, for this long: a flyover or a service road.
    static let besideMetres = 12.0
    static let besideForMetres = 200.0
    static let leastForkMetres = 300.0
    /// Enough to hear about it, look and tap.
    static let warningSeconds = 30.0

    /// `secondsLeft` is only the ride's own estimate, which knows nothing of traffic since the
    /// route was calculated. It counts only when none of the candidates is the road being ridden.
    public static func check(_ candidates: [PlannedRoute], riding line: RouteLine, along: Double,
                            secondsLeft: Double, speed: Double) -> Check {
        guard let rest = RouteLine(points: line.ahead(from: along, metres: line.length)) else { return Check(faster: nil, secondsLeft: nil) }
        let forks = candidates.map { RouteLine($0).map { fork(of: $0, from: rest) } }
        let same = candidates.indices.filter { forks[$0] == .some(.none) }.map { candidates[$0].expectedTravelSeconds }.min()
        let current = same ?? secondsLeft
        let least = max(leastForkMetres, speed * warningSeconds)
        let finds = candidates.indices.compactMap { index -> Find? in
            guard case .some(.some(let fork)) = forks[index], fork >= least else { return nil }
            return Find(index: index, savedSeconds: current - candidates[index].expectedTravelSeconds, forkMetres: fork)
        }
        let best = finds.max { $0.savedSeconds < $1.savedSeconds }
        return Check(faster: best.flatMap { $0.savedSeconds >= worthwhile(current) ? $0 : nil }, secondsLeft: same)
    }

    /// A tenth of the time left, but between two and five minutes.
    static func worthwhile(_ seconds: Double) -> Double { min(max(seconds / 10, 120), 300) }

    /// The last place still on the road, or nil when it is the same one all the way. Followed step by step, because a
    /// way that leaves out a loop is never far from some part of the road.
    private static func fork(of candidate: RouteLine, from rest: RouteLine) -> Double? {
        let step = sameRoadMetres
        var reached = 0.0, besideSince: Double?
        // A jump may skip a loop; compare the road's lead before and after it.
        var lead = 0.0, jump: (at: Double, before: Double, checkAt: Double)?
        for at in stride(from: 0, to: candidate.length, by: step) {
            guard let place = rest.nearest(to: candidate.point(at: at), from: reached - step, to: reached + 3 * step),
                  place.offset <= sameRoadMetres else { return max(at - step, 0) }
            if jump == nil, place.along - reached > 2 * step { jump = (at, lead, at + 3 * step) }
            reached = place.along
            lead = reached - at
            if let pending = jump, at >= pending.checkAt {
                if lead - pending.before > sameRoadMetres { return max(pending.at - step, 0) }
                jump = nil
            }
            // The position may be nearer to the road beside this one, so the first stretch says nothing.
            guard at >= leastForkMetres, place.offset > besideMetres else {
                besideSince = nil
                continue
            }
            let since = besideSince ?? at
            besideSince = since
            if at - since >= besideForMetres { return max(since - step, 0) }
        }
        if let pending = jump, lead - pending.before > sameRoadMetres { return max(pending.at - step, 0) }
        return rest.length - reached > 4 * step ? max(candidate.length - step, 0) : nil
    }
}
