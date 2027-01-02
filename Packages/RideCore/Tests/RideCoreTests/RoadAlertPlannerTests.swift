import Foundation
import Testing
@testable import RideCore

@Suite("Road alerts")
struct RoadAlertPlannerTests {
    typealias Planner = RoadAlertPlanner<Int>

    private func sample(_ x: Double = 0, _ y: Double = 0, speed: Double? = 12.5, course: Double? = 0) -> LocationSample {
        LocationSample(coordinate: at(x, y), horizontalAccuracy: 5, timestamp: Date(timeIntervalSince1970: 0), speed: speed, course: course)
    }

    private func candidate(_ id: Int, _ x: Double, _ y: Double, bearing: Double? = nil, oneway: Bool = false) -> Planner.Candidate {
        .init(id: id, at: at(x, y), bearing: bearing, oneway: oneway)
    }

    /// A nearby alert ahead is spoken once; behind and off to the side are not.
    @Test func alertsAheadOnlyOnce() {
        var planner = Planner(leastLead: 100)
        let candidates = [candidate(1, 0, 100), candidate(2, 0, -100), candidate(3, 40, 100)]
        #expect(planner.check(candidates, from: sample(), route: nil).map(\.id) == [1])
        #expect(planner.check(candidates, from: sample(), route: nil).isEmpty)
    }

    /// A crossing street and the wrong direction of a one-way road are not this road.
    @Test func roadDirectionFiltersCrossingsAndOppositeCarriageways() {
        var planner = Planner(leastLead: 100)
        let candidates = [candidate(1, 0, 100, bearing: 90), candidate(2, 0, 100, bearing: 180, oneway: true),
                          candidate(3, 0, 100, bearing: 180)]
        #expect(planner.check(candidates, from: sample(), route: nil).map(\.id) == [3])
    }

    /// A faster rider needs more warning, but no warning is given while nearly stopped.
    @Test func leadGrowsWithSpeedAndNeedsACourse() {
        let pin = candidate(1, 0, 250)
        var planner = Planner(leastLead: 100)
        #expect(planner.check([pin], from: sample(speed: 12.5), route: nil).isEmpty)
        #expect(planner.check([pin], from: sample(speed: 2), route: nil).isEmpty)
        #expect(planner.check([pin], from: sample(speed: 25, course: nil), route: nil).isEmpty)
        #expect(planner.check([pin], from: sample(speed: 25), route: nil).map(\.id) == [1])
    }

    /// A place passed by over 100 m can alert again on a later pass.
    @Test func aPassedPlaceCanAlertAgain() {
        let pin = candidate(1, 0, 100)
        var planner = Planner(leastLead: 100)
        #expect(planner.check([pin], from: sample(), route: nil).count == 1)
        #expect(planner.check([pin], from: sample(0, 250), route: nil).isEmpty)
        #expect(planner.check([pin], from: sample(), route: nil).count == 1)
    }

    /// Along a hairpin the route, rather than the compass bearing, decides what is ahead.
    @Test func nothingStraightAheadAfterATurn() throws {
        var planner = Planner(leastLead: 150)
        let line = try #require(RouteLine(points: [at(0, 0), at(0, 50), at(200, 50)]))
        #expect(planner.check([candidate(1, 0, 120)], from: sample(), route: (line, 0)).isEmpty)
    }

    @Test func aHairpinUsesDistanceAlongTheRoute() throws {
        let line = try #require(RouteLine(points: [at(0, 0), at(0, 400), at(30, 400), at(30, 0)]))
        let pin = candidate(1, 30, 300)
        var planner = Planner(leastLead: 250)
        let alerts = planner.check([pin], from: sample(0, 300), route: (line, 300))
        #expect(alerts.count == 1 && abs((alerts.first?.metres ?? 0) - 230) < 10)
    }
}
