import Foundation
import Testing
@testable import RideCore

@Suite("A blocked road")
struct BlockedRoadTests {
    let line = RouteLine(points: [at(0, 0), at(0, 5_000)])!
    var blocked: BlockedRoad { BlockedRoad(on: line, from: 1_000, metres: 500, speed: 0)! }

    @Test func itStartsJustPastTheRider() throws {
        #expect(throws: DecodingError.self) { try JSONDecoder().decode(BlockedRoad.self, from: Data(#"{"points":[]}"#.utf8)) }
        #expect(blocked.points.first!.distance(to: at(0, 1_050)) < 2 && blocked.points.last!.distance(to: at(0, 1_550)) < 2)
        let fast = try #require(BlockedRoad(on: line, from: 1_000, metres: 2_000, speed: 25))
        #expect(fast.points.first!.distance(to: at(0, 1_125)) < 2)
        #expect(BlockedRoad(on: line, from: 4_990, metres: 500, speed: 0) == nil)
    }

    @Test func ridingAlongItCountsButCrossingItDoesNot() {
        #expect(blocked.isUsed(by: [at(0, 1_000), at(0, 5_000)]))
        #expect(blocked.isUsed(by: [at(0, 5_000), at(0, 0)]), "the other way too")
        #expect(!blocked.isUsed(by: [at(-900, 1_300), at(900, 1_300)]), "straight across")
        #expect(!blocked.isUsed(by: [at(0, 1_000), at(0, 1_060), at(600, 1_060), at(600, 5_000)]), "off at the first corner")
        #expect(blocked.isUsed(by: [at(600, 1_000), at(600, 1_300), at(0, 1_300), at(0, 5_000)]), "back onto the middle of it")
        #expect(!blocked.isUsed(by: [at(40, 1_000), at(40, 5_000)]), "a road beside it")
    }

    @Test(arguments: [15.0, 30, 55, 80])
    func aShortBlockNearTheEndCountsToo(metres: Double) throws {
        let short = try #require(BlockedRoad(on: line, from: 4_950 - metres, metres: 500, speed: 0))
        #expect(abs(short.points.first!.distance(to: short.points.last!) - metres) < 2)
        #expect(short.isUsed(by: [at(0, 4_000), at(0, 5_000)]) && short.isUsed(by: [at(0, 5_000), at(0, 4_000)]))
        #expect(!short.isUsed(by: [at(-900, 5_000 - metres / 2), at(900, 5_000 - metres / 2)]), "straight across")
        #expect(!short.isUsed(by: [at(0, 4_000), at(0, 4_990 - metres), at(600, 4_990 - metres)]), "off before it")
    }

    @Test func waysRoundStartFromTheRoadItselfNotFromWhereItLeads() throws {
        let bent = try #require(BlockedRoad([at(0, 0), at(0, 60), at(440, 60)]))
        #expect(bent.waysRound[0][0].distance(to: at(400, 0)) < 5 && bent.waysRound[0][1].distance(to: at(-400, 0)) < 5)
    }

    @Test func aFollowedLineIsPickedUpPastIt() {
        #expect(abs((blocked.end(on: line, after: 1_000) ?? 0) - 1_600) < 3)
        #expect(blocked.end(on: line, after: 1_700) == nil, "already behind")
        #expect(blocked.end(on: RouteLine(points: [at(900, 0), at(900, 5_000)])!, after: 0) == nil)
    }

    @Test func waysRoundAreOnBothSides() {
        let ways = blocked.waysRound
        #expect(ways.count == 3 && ways[0][0].distance(to: at(400, 1_050)) < 5 && ways[0][1].distance(to: at(-400, 1_050)) < 5)
    }

    @Test func twoPartsBecomeOneRouteWithoutArrivingBetween() throws {
        let one = PlannedRoute(steps: [PlannedStep(points: [at(0, 0), at(0, 500)], instructions: "Arrive at the destination")], expectedTravelSeconds: 60)
        let two = PlannedRoute(steps: [PlannedStep(points: [at(0, 500), at(700, 500)], instructions: "Arrive at the destination")], expectedTravelSeconds: 90)
        let both = one.joined(to: two, drivingSide: .left)
        #expect(both.expectedTravelSeconds == 150)
        let engine = try #require(GuidanceEngine(route: both, session: SessionID(), generation: RouteGeneration(0)))
        #expect(engine.maneuvers.map(\.maneuver) == [.turnRight, .arrival])
    }

    @Test func aKnownArrivalBetweenTheTwoPartsIsForgotten() throws {
        let one = PlannedRoute(steps: [PlannedStep(points: [at(0, 0), at(0, 500)], instructions: "", maneuver: .arrival)], expectedTravelSeconds: 60)
        let two = PlannedRoute(steps: [PlannedStep(points: [at(0, 500), at(0, 900)], instructions: "", maneuver: .arrival)], expectedTravelSeconds: 60)
        let engine = try #require(GuidanceEngine(route: one.joined(to: two, drivingSide: .left), session: SessionID(), generation: RouteGeneration(0)))
        #expect(engine.maneuvers.filter { $0.maneuver == .arrival }.map { Int($0.along.rounded()) } == [900])
    }

    @Test func joiningForgetsTheRoadOfTheFirstArrival() {
        let one = PlannedRoute(steps: [PlannedStep(points: [at(0, 0), at(0, 500)], instructions: "", maneuver: .arrival, road: "Side Street", roundaboutExit: 1)], expectedTravelSeconds: 60)
        let two = PlannedRoute(steps: [PlannedStep(points: [at(0, 500), at(700, 500)], instructions: "", maneuver: .arrival, road: "Main Road")], expectedTravelSeconds: 90)
        let steps = one.joined(to: two, drivingSide: .left).steps
        #expect(steps[0].maneuver == .turnRight && steps[0].road == nil && steps[0].roundaboutExit == nil && steps[1].road == "Main Road")
    }

    /// The crossings at its ends stay open to an engine that is told to keep away from them.
    @Test func samplesKeepClearOfBothEnds() throws {
        let samples = blocked.samples()
        #expect(samples.count == 8, "500 m: at 30, 90 and on to 450")
        #expect(try #require(samples.first).distance(to: at(0, 1_080)) < 2 && #require(samples.last).distance(to: at(0, 1_500)) < 2)
        #expect(zip(samples, samples.dropFirst()).allSatisfy { abs($0.distance(to: $1) - 60) < 1 })
        let short = try #require(BlockedRoad([at(0, 0), at(0, 40)]))
        #expect(try short.samples().count == 1 && #require(short.samples().first).distance(to: at(0, 20)) < 1, "only its middle")
        #expect(blocked.samples(spacing: 0).count == 1 && blocked.samples(spacing: .nan).count == 1, "no endless list")
    }

    @Test func aSideRoadIsNotRiddenOnlyToTurnRound() throws {
        // Up the main road, right into a lane, out of it again and on.
        let one = PlannedRoute(steps: [PlannedStep(points: [at(0, 0), at(0, 500)], instructions: "Turn right"),
                                       PlannedStep(points: [at(0, 500), at(400, 500)], instructions: "Arrive")], expectedTravelSeconds: 90)
        let two = PlannedRoute(steps: [PlannedStep(points: [at(400, 500), at(0, 500)], instructions: "Turn right"),
                                       PlannedStep(points: [at(0, 500), at(0, 2_000)], instructions: "Arrive")], expectedTravelSeconds: 190)
        let both = one.joined(to: two, drivingSide: .left)
        let line = try #require(RouteLine(both))
        #expect(abs(line.length - 2_000) <= 100, "\(line.length)")
        #expect(abs(both.expectedTravelSeconds - 200) <= 10)
        let ahead = RouteLine(points: [at(0, 0), at(0, 2_000)])!
        #expect(stride(from: 0, to: line.length, by: 50).allSatisfy { ahead.along(line.point(at: $0), near: $0, within: 60) != nil })
    }
}
