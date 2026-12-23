import Foundation
import RideCore
import Testing
@testable import ClusterNav

/// The app model with the real provider: which of Apple's answers is ridden after leaving the route.
@MainActor
struct ReroutingTests {
    let r = AppReplayRunner()

    func at(_ x: Double, _ y: Double) -> Coordinate { FakeDirections.point(r.origin, x: x, y: y) }

    func planned(_ points: [Coordinate], _ seconds: Double, id: Int = 0, _ instructions: String = "Turn right") -> PlannedCandidate {
        PlannedCandidate(route: PlannedRoute(steps: zip(points, points.dropFirst()).map { PlannedStep(points: [$0, $1], instructions: instructions) },
                                             expectedTravelSeconds: seconds), line: points,
                         option: RouteOption(id: id, name: "", distanceMetres: 5_000, expectedSeconds: seconds, hasTolls: false, hasHighways: false))
    }

    func ride(_ points: [Coordinate], seconds: Double = 900) {
        _ = r.run([.fix(x: 0, y: 0, speed: 10), .confirm])
        r.directions.answer(.success([planned(points, seconds)]))
        _ = r.run([.start, .advance(milliseconds: 3_000)])
    }

    @Test(arguments: [(10.0, true), (3.0, false)]) func atSpeedTheRiderIsNotTurnedRound(_ speed: Double, _ goesOn: Bool) {
        ride([at(0, 0), at(0, 500), at(-2_000, 500)])
        r.location.deliver(at(0, 700), speed: speed, course: 0, clock: r.timers.clock)
        r.model.requestReroute(.manual)
        #expect(r.directions.queries.last?.alternatives == goesOn)
        r.directions.answer(.success([planned([at(0, 700), at(0, 500), at(-2_000, 500)], 300),
                                      planned([at(0, 700), at(0, 1_500), at(-2_000, 1_500), at(-2_000, 500)], 380, id: 1)]))
        r.timers.advance(by: .seconds(1))
        r.location.deliver(at(0, 710), speed: speed, course: 0, clock: r.timers.clock)
        let length = r.provider.riddenLine?.line.length ?? 0
        #expect((length > 3_000) == goesOn, "\(length)")
    }
}
