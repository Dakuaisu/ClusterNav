import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct DrivingSideSettingTests {
    /// Up 500 m, round a 40 m ring the way it goes on `side`, and out on the far side.
    private func ring(_ origin: Coordinate, _ side: DrivingSide) -> [Coordinate] {
        let way = side == .left ? -1.0 : 1.0
        func at(_ x: Double, _ y: Double) -> Coordinate { FakeDirections.point(origin, x: x, y: y) }
        return stride(from: 0.0, through: 500, by: 20).map { at(0, $0) }
            + (1...18).map { at(way * 40 * sin(Double($0) / 18 * .pi), 540 - 40 * cos(Double($0) / 18 * .pi)) }
            + stride(from: 600.0, through: 1_200, by: 20).map { at(0, $0) }
    }

    private func saveRing(_ r: AppReplayRunner, _ side: DrivingSide) throws -> SavedRouteRef {
        let points = ring(r.origin, side).map { "<trkpt lat=\"\($0.latitude)\" lon=\"\($0.longitude)\"/>" }.joined()
        let file = try GPXFile.parse(Data("<gpx><trk><trkseg>\(points)</trkseg></trk></gpx>".utf8))
        #expect(r.model.routes.add(file, fallbackName: "Ring", now: r.timers.clock.wallNow) == nil)
        return SavedRouteRef(id: try #require(r.model.routes.routes.first?.id))
    }

    @Test func theChoiceIsKeptAndReachesTheRoutes() {
        let h = RideHarness()
        #expect(h.model.drivingSidePreference == .automatic && h.spy.drivingSide == DrivingSidePreference.automatic.resolved())
        for (choice, side) in [(DrivingSidePreference.right, DrivingSide.right), (.left, .left)] {
            h.model.drivingSidePreference = choice
            #expect(h.spy.drivingSide == side && h.model.activeDrivingSide == side)
            let later = RideHarness(storage: h.storage, defaults: h.defaults)
            #expect(later.model.drivingSidePreference == choice && later.spy.drivingSide == side)
        }
    }

    @Test func aCalculatedRouteNeedsNoNewRequest() {
        let h = RideHarness()
        h.model.drivingSidePreference = .left
        h.startRide()
        h.wait()
        h.model.drivingSidePreference = .right
        h.wait()
        #expect(h.spy.requests.count == 1 && h.spy.drivingSide == .right && h.model.isRiding)
    }

    @Test func aSavedLineIsWorkedOutAgainForTheOtherSide() throws {
        let r = AppReplayRunner()
        r.model.drivingSidePreference = .left
        let ref = try saveRing(r, .right)
        _ = r.run([.fix(x: 0, y: 0, speed: 5)])
        r.model.rideRoute(ref)
        #expect(r.model.rehearsalSteps.map(\.maneuver).contains(.roundaboutCounterClockwise) == false)
        r.model.drivingSidePreference = .right
        r.timers.advance(by: .seconds(3))
        #expect(r.model.rehearsalSteps.map(\.maneuver) == [.roundaboutCounterClockwise, .arrival])
        #expect(r.model.rehearsalSteps.first?.roundaboutDirection == .straight)
        _ = r.run([.fix(x: 0, y: 0, speed: 5), .start, .fix(x: 0, y: 20, speed: 5)])
        #expect(r.model.isRiding && r.model.guidance?.step?.maneuver == .roundaboutCounterClockwise)
        r.timers.advance(by: .seconds(3))
        r.model.drivingSidePreference = .left
        r.timers.advance(by: .seconds(3))
        _ = r.run([.fix(x: 0, y: 40, speed: 5)])
        #expect(r.model.isRiding && r.model.guidance?.step?.maneuver != .roundaboutCounterClockwise)
        #expect(r.directions.queries.isEmpty, "on the line, Apple is asked for nothing")
    }

    @Test func theSimulationGoesTheSameWayRound() {
        let h = RideHarness()
        h.model.drivingSidePreference = .right
        h.model.setSimulationMode(true)
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: false)
        let steps = h.model.rehearsalSteps.map(\.maneuver)
        #expect(steps.contains(.roundaboutCounterClockwise) && steps.contains(.uTurnLeft) && !steps.contains(.uTurnRight))
    }
}
