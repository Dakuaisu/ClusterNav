import Foundation

public enum Twistiness {
    static let clearlyMore = 1.3
    /// Ghat roads score 300 and more, highways about 20 and city streets up to 85.
    static let least = 100.0
    static let mostExtraTime = 1.6
    private static let piece = 20.0
    private static let junctionMetres = 40.0

    /// Degrees of bend in each kilometre. Turns at junctions don't count: a city grid isn't a twisty road.
    public static func score(_ route: PlannedRoute) -> Double {
        guard let line = RoutePolyline(route.steps.flatMap(\.points)) else { return 0 }
        var junctions: [Double] = [], end = 0.0
        for step in route.steps {
            end += zip(step.points, step.points.dropFirst()).reduce(0) { $0 + $1.0.distance(to: $1.1) }
            junctions.append(end)
        }
        var total = 0.0, next = 0
        for at in stride(from: piece, to: line.length - piece, by: piece) {
            while next < junctions.count, junctions[next] < at - junctionMetres { next += 1 }
            if next < junctions.count, junctions[next] <= at + junctionMetres { continue }
            let turn = abs(line.turn(at: at, arm: piece) ?? 0)
            if turn > 3 { total += turn }
        }
        return total / max(line.length / 1_000, 0.001)
    }

    /// Among routes found later, one clearly twistier than all `known` ones that doesn't take much longer.
    public static func better(_ found: [(score: Double, seconds: Double)], than known: [(score: Double, seconds: Double)]) -> Int? {
        let score = known.map(\.score).max() ?? 0, seconds = known.map(\.seconds).min() ?? .infinity
        return found.indices.filter {
            found[$0].score >= max(least, score * clearlyMore) && found[$0].seconds <= seconds * mostExtraTime
        }.max { found[$0].score < found[$1].score }
    }

    /// The one that is clearly twistier than every other, if there is one.
    public static func standout(_ scores: [Double]) -> Int? {
        guard scores.count > 1, let best = scores.indices.max(by: { scores[$0] < scores[$1] }), scores[best] >= least,
              scores.indices.allSatisfy({ $0 == best || scores[best] >= scores[$0] * clearlyMore }) else { return nil }
        return best
    }
}
