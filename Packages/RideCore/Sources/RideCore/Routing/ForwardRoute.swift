import Foundation

/// On the move, a new route that begins by turning round is only worth it when going on
/// costs a good deal more.
public enum ForwardRoute {
    /// Slower than this, turning round is easy.
    public static let leastSpeed = 20 / 3.6
    static let worthTurningSeconds = 120.0
    static let watchedMetres = 150.0
    static let reversalDegrees = 150.0

    /// The quickest candidate, or a slightly slower one that carries on in the direction of `course`.
    public static func best(_ candidates: [PlannedRoute], course: Double) -> Int? {
        let quickest = candidates.indices.min { candidates[$0].expectedTravelSeconds < candidates[$1].expectedTravelSeconds }
        guard let quickest, turnsBack(candidates[quickest], from: course) else { return quickest }
        return candidates.indices.filter {
            candidates[$0].expectedTravelSeconds <= candidates[quickest].expectedTravelSeconds + worthTurningSeconds
                && !turnsBack(candidates[$0], from: course)
        }.min { candidates[$0].expectedTravelSeconds < candidates[$1].expectedTravelSeconds } ?? quickest
    }

    static func turnsBack(_ route: PlannedRoute, from course: Double) -> Bool {
        guard let line = RoutePolyline(route.steps.flatMap(\.points)) else { return false }
        return stride(from: 0, to: min(watchedMetres, line.length - 20), by: 20).contains { along in
            line.bearing(from: along, to: along + 20).map { abs(RoutePolyline.turn(from: course, to: $0)) > reversalDegrees } ?? false
        }
    }
}
