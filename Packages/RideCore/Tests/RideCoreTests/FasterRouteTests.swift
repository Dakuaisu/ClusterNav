import Foundation
import Testing
@testable import RideCore

@Suite("Finding a faster route")
struct FasterRouteTests {
    /// North 10 km. The other way leaves it at `fork` and comes back 1 km to the east.
    let riding = RouteLine(points: [at(0, 0), at(0, 10_000)])!

    private func route(_ points: [Coordinate], seconds: Double) -> PlannedRoute {
        PlannedRoute(steps: [PlannedStep(points: points, instructions: "")], expectedTravelSeconds: seconds)
    }

    private func same(from y: Double = 1_000, _ seconds: Double) -> PlannedRoute { route([at(0, y), at(0, 10_000)], seconds: seconds) }

    private func other(fork: Double, _ seconds: Double) -> PlannedRoute {
        route([at(0, 1_000), at(0, fork), at(1_000, fork), at(1_000, 9_000), at(0, 9_000), at(0, 10_000)], seconds: seconds)
    }

    private func find(_ candidates: [PlannedRoute], left: Double = 1_200, speed: Double = 10) -> FasterRoute.Find? {
        FasterRoute.check(candidates, riding: riding, along: 1_000, secondsLeft: left, speed: speed).faster
    }

    @Test func aQuickerWayIsMeasuredAgainstTodaysTimeForTheSameRoad() throws {
        let found = try #require(find([other(fork: 3_000, 1_100), same(1_500)]))
        #expect(found.index == 0 && found.savedSeconds == 400, "the ride's own 1,200 s is out of date")
        #expect(abs(found.forkMetres - 2_000) <= 100)
        #expect(find([other(fork: 3_000, 900), same(950)]) == nil, "less traffic everywhere is no reason to switch")
    }

    @Test func withoutTheSameRoadTheRidesOwnEstimateCounts() {
        #expect(find([other(fork: 3_000, 1_000)])?.savedSeconds == 200)
        #expect(find([other(fork: 3_000, 1_100)]) == nil, "under two minutes")
    }

    @Test func aTurnTooCloseToTakeIsNotOffered() {
        #expect(find([other(fork: 1_200, 600), same(1_500)]) == nil)
        #expect(find([other(fork: 1_600, 600), same(1_500)]) != nil)
        #expect(find([other(fork: 1_600, 600), same(1_500)], speed: 28) == nil, "600 m is little at 100 km/h")
        #expect(find([route([at(0, 1_000), at(0, 0), at(2_000, 0), at(0, 10_000)], seconds: 600), same(1_500)]) == nil, "a U-turn")
    }

    /// The road being ridden goes round a block; the other cuts straight across and is never far from it.
    @Test func aShortcutPastALoopIsAnotherRoad() throws {
        let loop = RouteLine(points: [at(0, 0), at(0, 4_000), at(700, 4_000), at(700, 4_040), at(0, 4_040), at(0, 10_000)])!
        func check(_ candidates: [PlannedRoute]) -> FasterRoute.Check {
            FasterRoute.check(candidates, riding: loop, along: 1_000, secondsLeft: 1_200, speed: 10)
        }
        let past = route([at(0, 1_000), at(0, 10_000)], seconds: 900)
        let along = route([at(0, 1_000), at(0, 4_000), at(700, 4_000), at(700, 4_040), at(0, 4_040), at(0, 10_000)], seconds: 1_300)
        #expect(check([past]).secondsLeft == nil, "its time is not the time for this road")
        #expect(check([along]).secondsLeft == 1_300)
        let found = try #require(check([past, along]).faster)
        #expect(found.index == 0 && found.savedSeconds == 400 && abs(found.forkMetres - 3_000) <= 100, "\(found)")
    }

    /// Even a short loop omitted by a candidate makes it a different road.
    @Test(arguments: [60.0, 100.0, 140.0])
    func aShortcutPastAShortLoopIsAnotherRoad(_ omitted: Double) {
        let width = omitted / 2
        let points = [at(0, 0), at(0, 4_000), at(width, 4_000), at(width, 4_020), at(0, 4_020), at(0, 10_000)]
        let line = RouteLine(points: points)!
        let shortcut = route([at(0, 1_000), at(0, 10_000)], seconds: 900)
        let same = route([at(0, 1_000)] + points.dropFirst(), seconds: 1_300)
        let alone = FasterRoute.check([shortcut], riding: line, along: 1_000, secondsLeft: 1_200, speed: 10)
        let together = FasterRoute.check([shortcut, same], riding: line, along: 1_000, secondsLeft: 1_200, speed: 10)
        #expect(alone.secondsLeft == nil)
        #expect(together.secondsLeft == 1_300 && together.faster?.index == 0)
    }

    /// Closely spaced hairpins are still the same road when drawn a few metres aside.
    @Test func offsetHairpinsAreNotOfferedAsAnotherRoad() {
        let bends: [(Double, Double)] = [(0, 0), (0, 1_000), (20, 1_000), (20, 300), (40, 300),
                                         (40, 1_000), (60, 1_000), (60, 300), (80, 300), (80, 1_800)]
        let line = RouteLine(points: bends.map { at($0.0, $0.1) })!
        for offset in [0.0, 8.0] {
            let candidate = route(bends.map { at($0.0 + offset, $0.1) }, seconds: 1_300)
            let check = FasterRoute.check([candidate], riding: line, along: 0, secondsLeft: 1_200, speed: 10)
            #expect(check.secondsLeft == 1_300 && check.faster == nil, "offset \(offset): \(check)")
        }
    }

    @Test func aFlyoverBesideTheRoadIsAnotherRoad() throws {
        let beside = route([at(0, 1_000), at(0, 3_000), at(22, 3_150), at(22, 7_000), at(0, 7_150), at(0, 10_000)], seconds: 1_000)
        let found = FasterRoute.check([beside, same(1_500)], riding: riding, along: 1_000, secondsLeft: 1_200, speed: 10)
        #expect(found.secondsLeft == 1_500 && found.faster?.index == 0 && abs((found.faster?.forkMetres ?? 0) - 2_050) <= 100, "\(found)")
    }

    /// Both lines are simplified in their own way, and a long ride adds up the difference.
    @Test func theSameLongRoadIsRecognisedDespiteSmallDifferences() {
        let bends = (0...1_500).map { i in at(18 * sin(Double(i) / 3), Double(i) * 40) }
        let coarse = bends.enumerated().filter { $0.offset.isMultiple(of: 2) || $0.offset == 1_500 }.map(\.element)
        let check = FasterRoute.check([route(coarse, seconds: 4_000)], riding: RouteLine(points: bends)!, along: 0, secondsLeft: 3_600, speed: 10)
        #expect(check.secondsLeft == 4_000 && check.faster == nil, "\(check)")
    }

    @Test func theRoadBesideTheStartDoesNotHideTheSameRoad() {
        let check = FasterRoute.check([route([at(20, 1_000), at(20, 1_200), at(0, 1_250), at(0, 10_000)], seconds: 1_500)],
                                      riding: riding, along: 1_000, secondsLeft: 1_200, speed: 10)
        #expect(check.secondsLeft == 1_500, "the position may be nearer to the service road")
    }

    @Test func longRidesNeedAtMostFiveMinutes() {
        #expect(find([other(fork: 3_000, 10_500), same(10_800)]) != nil)
        #expect(find([other(fork: 3_000, 10_510), same(10_800)]) == nil)
    }

    @Test func todaysTimeForTheRoadBeingRiddenIsReported() {
        func left(_ candidates: [PlannedRoute]) -> Double? {
            FasterRoute.check(candidates, riding: riding, along: 1_000, secondsLeft: 1_200, speed: 10).secondsLeft
        }
        #expect(left([other(fork: 3_000, 1_490), same(1_500)]) == 1_500)
        #expect(left([other(fork: 3_000, 1_100)]) == nil, "another road says nothing about this one")
    }

    // MARK: Delays

    private func alerts(_ checks: [(minute: Double, left: Double, metres: Double)]) -> [Double?] {
        var watch = TrafficWatch()
        return checks.map { check in
            watch.update(secondsLeft: check.left * 60, metresLeft: check.metres,
                         at: MonotonicInstant(offset: .seconds(check.minute * 60))).map { ($0 / 60).rounded() }
        }
    }

    @Test func aSlowlyGrowingJamIsMentionedOnce() {
        // Two minutes worse at every check of a 60 km, 60 minute ride.
        let checks: [(minute: Double, left: Double, metres: Double)] = (0..<7).map { index in
            let i = Double(index)
            return (i * 5, 60 - i * 3, 60_000 - i * 5_000)
        }
        let said = alerts(checks).compactMap { $0 }
        #expect(said.count == 2 && said.allSatisfy { (5...8).contains($0) }, "\(said)")
    }

    @Test func aSuddenJamIsMentionedAndNotRepeated() {
        #expect(alerts([(0, 60, 60_000), (5, 64, 55_000), (10, 59, 50_000), (15, 54, 45_000)]) == [nil, 9, nil, nil])
    }

    @Test func aCheckWithoutATimeIsSkipped() {
        #expect(alerts([(0, 60, 60_000), (3, .nan, 57_000), (4, 60, .infinity), (5, 64, 55_000)]) == [nil, nil, nil, 9])
    }

    @Test func aBreakOrAnUnevenRoadIsNoTraffic() {
        #expect(alerts([(0, 60, 60_000), (25, 60, 60_000), (30, 55, 55_000)]) == [nil, nil, nil], "25 minutes of tea")
        #expect(alerts([(0, 60, 60_000), (10, 50, 40_000), (20, 40, 20_000)]) == [nil, nil, nil], "a fast road first, then a town")
    }

    @Test func delayThatEasesIsForgotten() {
        #expect(alerts([(0, 60, 60_000), (5, 59, 55_000), (10, 50, 50_000), (15, 48, 45_000), (20, 40, 40_000)]).allSatisfy { $0 == nil })
    }
}
