import Foundation
import Testing
@testable import RideCore

private func leg(_ from: (Double, Double), _ to: (Double, Double), every step: Double = 20) -> [Coordinate] {
    let length = hypot(to.0 - from.0, to.1 - from.1)
    return stride(from: 0, to: length, by: step).map {
        at(from.0 + (to.0 - from.0) * $0 / length, from.1 + (to.1 - from.1) * $0 / length)
    } + [at(to.0, to.1)]
}

private func gpx(_ body: String) -> Data {
    Data(#"<?xml version="1.0"?><gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">\#(body)</gpx>"#.utf8)
}

private func points(_ tag: String, _ line: [Coordinate], time: ((Int) -> String)? = nil) -> String {
    line.enumerated().map { i, c in
        "<\(tag) lat=\"\(c.latitude)\" lon=\"\(c.longitude)\">\(time.map { "<time>\($0(i))</time>" } ?? "")</\(tag)>"
    }.joined()
}

private extension RouteLine {
    func route(from along: Double, leadIn: PlannedRoute? = nil) -> PlannedRoute { route(from: along, leadIn: leadIn, drivingSide: .left) }
}

@Suite("Following a saved line")
struct RouteLineTests {
    /// North 1 km, right for 1 km, left for 1 km.
    let line = RouteLine(points: leg((0, 0), (0, 1_000)) + leg((0, 1_000), (1_000, 1_000)).dropFirst()
                         + leg((1_000, 1_000), (1_000, 2_000)).dropFirst())!

    @Test func aNegativeStartIsTheStart() throws {
        let line = try #require(RouteLine(points: [at(0, 0), at(0, 500)]))
        let route = line.route(from: 0, drivingSide: .left)
        #expect(line.route(from: -100, drivingSide: .left) == route)
        #expect(line.remainder(of: route, from: -100) == line.remainder(of: route, from: 0))
    }

    private func maneuvers(_ route: PlannedRoute) -> [Maneuver] {
        GuidanceEngine(route: route, session: SessionID(), generation: RouteGeneration(0))?.maneuvers.map(\.maneuver) ?? []
    }

    /// Its name would be spoken with the first turn of the line.
    @Test func aLeadInForgetsItsRoadWithItsArrival() {
        let lead = PlannedRoute(steps: [PlannedStep(points: [at(-300, 0), at(0, 0)], instructions: "", maneuver: .arrival, road: "Home Street", roundaboutExit: 2)],
                                expectedTravelSeconds: 30)
        let joint = line.route(from: 0, leadIn: lead, drivingSide: .left).steps[0]
        #expect(joint.maneuver == nil && joint.road == nil && joint.roundaboutExit == nil && joint.instructions.isEmpty)
    }

    @Test func turnsComeFromTheShapeOfTheLine() throws {
        #expect(maneuvers(line.route(from: 0)) == [.turnRight, .turnLeft, .arrival])
        #expect(maneuvers(line.reversed().route(from: 0)) == [.turnRight, .turnLeft, .arrival])
        let corners = line.corners(drivingSide: .left)
        #expect(abs(corners[0].along - 1_000) < 10 && abs(corners[1].along - 2_000) < 10)
        #expect(maneuvers(line.route(from: 1_500)) == [.turnLeft, .arrival])
    }

    @Test func aLongBendIsNotATurn() throws {
        let bend = (0...30).map { i -> Coordinate in
            let a = Double(i) / 30 * .pi / 2
            return at(150 - 150 * cos(a), 500 + 150 * sin(a))
        }
        let road = try #require(RouteLine(points: leg((0, 0), (0, 480)) + bend + leg((170, 650), (700, 650))))
        #expect(maneuvers(road.route(from: 0)) == [.arrival])
    }

    @Test func aRoundaboutIsOneInstruction() throws {
        // Clockwise from the south side of a 30 m ring to the north side.
        let ring = (0...12).map { i -> Coordinate in
            let a = Double(i) / 12 * .pi
            return at(-30 * sin(a), 530 - 30 * cos(a))
        }
        let road = try #require(RouteLine(points: leg((0, 0), (0, 500)) + ring.dropFirst() + leg((0, 560), (0, 1_000)).dropFirst()))
        #expect(maneuvers(road.route(from: 0)) == [.roundaboutClockwise, .arrival])
    }

    /// Round a ring of this radius, with a point every five or ten metres as recordings have them.
    private func ring(_ radius: Double, _ degrees: Double, every spacing: Double, _ side: DrivingSide) throws -> RouteLine {
        let mirror = side == .left ? 1.0 : -1, end = degrees * .pi / 180, count = max(Int((radius * end / spacing).rounded()), 2)
        let arc = (0...count).map { i -> (Double, Double) in
            let a = end * Double(i) / Double(count)
            return (-radius * sin(a), 300 + radius - radius * cos(a))
        }
        let out = (arc[count].0 - sin(end) * 300, arc[count].1 - cos(end) * 300)
        return try #require(RouteLine(points: leg((0, 0), (0, 300), every: spacing) + arc.dropFirst().map { at($0.0 * mirror, $0.1) }
                                      + leg((arc[count].0 * mirror, arc[count].1), (out.0 * mirror, out.1), every: spacing).dropFirst()))
    }

    @Test(arguments: [10.0, 12, 15, 20, 30], [DrivingSide.left, .right])
    func smallRoundaboutsAreRecognisedToo(radius: Double, side: DrivingSide) throws {
        for spacing in [5.0, 10] {
            for (degrees, left, right) in [(180.0, RoundaboutDirection.straight, RoundaboutDirection.straight), (270, .right, .left)] {
                let route = try ring(radius, degrees, every: spacing, side).route(from: 0, drivingSide: side)
                let engine = try #require(GuidanceEngine(route: route, session: SessionID(), generation: RouteGeneration(0),
                                                         configuration: GuidanceEngineConfiguration(drivingSide: side)))
                #expect(engine.maneuvers.map(\.maneuver) == [side == .left ? .roundaboutClockwise : .roundaboutCounterClockwise, .arrival],
                        "\(degrees)°, a point every \(spacing) m: \(engine.maneuvers)")
                #expect(engine.maneuvers[0].roundaboutDirection == (side == .left ? left : right))
            }
        }
        // Off at the first exit it is one turn, whichever way it is named.
        #expect(try ring(radius, 90, every: 5, side).corners(drivingSide: side).count == 1)
    }

    /// Round an island on the side where nobody circulates.
    @Test func aRoadThatSwingsAsideAndCarriesOnIsNoTurn() throws {
        for spacing in [5.0, 10] { #expect(maneuvers(try ring(12, 180, every: spacing, .right).route(from: 0)) == [.arrival]) }
    }

    @Test func theWayToTheVeryEndOfTheLineDoesNotGoBack() throws {
        let way = PlannedRoute(steps: [PlannedStep(points: [at(1_000, 1_500), at(1_000, 2_000)], instructions: "Arrive", maneuver: .arrival)],
                               expectedTravelSeconds: 60)
        let route = line.route(from: line.length, leadIn: way)
        #expect(route.steps.flatMap(\.points).map { $0.distance(to: at(1_000, 2_000)) }.last ?? 9 < 1)
        #expect(maneuvers(route) == [.arrival] && abs((RouteLine(route)?.length ?? 0) - 500) < 1)
        let further = line.route(from: 1_500, leadIn: PlannedRoute(steps: [PlannedStep(points: [at(500, 700), at(500, 1_000)], instructions: "", maneuver: .arrival)],
                                                                   expectedTravelSeconds: 30))
        #expect(maneuvers(further) == [.turnRight, .turnLeft, .arrival], "no arrival where the line is met")
    }

    @Test func aStaircaseOfCornersIsNotARoundabout() throws {
        let road = try #require(RouteLine(points: leg((0, 0), (0, 500)) + leg((0, 500), (-70, 500)).dropFirst()
                                          + leg((-70, 500), (-70, 570)).dropFirst() + leg((-70, 570), (-500, 570)).dropFirst()))
        #expect(maneuvers(road.route(from: 0)) == [.turnLeft, .turnRight, .turnLeft, .arrival])
    }

    @Test func anInterruptedRidePicksTheLineUpWhereTheRiderIs() {
        guard case .reach(_, let along) = line.join(from: at(1_200, 1_600), progress: nil, resuming: true) else {
            Issue.record("off the line")
            return
        }
        #expect(abs(along - 2_750) < 3)
    }

    @Test func joiningDependsOnWhereTheRiderIs() {
        #expect(line.join(from: at(20, -50), progress: nil) == .onLine(0))
        guard case .onLine(let along) = line.join(from: at(10, 600), progress: nil) else { Issue.record("on the line"); return }
        #expect(abs(along - 600) < 2)
        #expect(line.join(from: at(5_000, 0), progress: nil) == .reach(line.points[0], along: 0))
        guard case .reach(_, let rejoin) = line.join(from: at(300, 600), progress: 400) else { Issue.record("off the line"); return }
        #expect(abs(rejoin - 750) < 2, "ahead of the nearest point")
        guard case .reach(_, let ahead) = line.join(from: at(200, 100), progress: 500) else { Issue.record("off the line"); return }
        #expect(ahead >= 500, "never sent back to a part already ridden")
    }

    @Test(arguments: [0.0, 0.5, 1, 3])
    func theVeryEndOfTheLineIsStillARoute(left: Double) {
        #expect(maneuvers(line.route(from: line.length - left)) == [.arrival])
    }

    @Test func aWayToTheLineDoesNotEndTheRide() throws {
        let lead = PlannedRoute(steps: [PlannedStep(points: leg((-500, 0), (0, 0)), instructions: "Arrive at the destination")],
                                expectedTravelSeconds: 60)
        let route = line.route(from: 0, leadIn: lead)
        #expect(maneuvers(route) == [.turnLeft, .turnRight, .turnLeft, .arrival])
        #expect(abs(route.expectedTravelSeconds - 60 - line.seconds) < 1)
    }

    @Test func readsATrackWithItsNameAndTime() throws {
        let track = leg((0, 0), (0, 1_000))
        let formatter = ISO8601DateFormatter()
        let start = Date(timeIntervalSince1970: 1_800_000_000)
        let file = try GPXFile.parse(gpx("<trk><name>Nandi &amp; back</name><trkseg>"
            + points("trkpt", track) { formatter.string(from: start + Double($0) * 2) } + "</trkseg></trk>"))
        #expect(file.name == "Nandi & back" && file.recordedSeconds == 100)
        let untitled = try GPXFile.parse(gpx("<metadata><name> </name></metadata><trk><name>Ghats</name><trkseg>" + points("trkpt", track) + "</trkseg></trk>"))
        #expect(untitled.name == "Ghats", "a blank title doesn't hide the track's name")
        #expect(abs(file.distanceMetres - 1_000) < 10 && file.points.count == track.count)
    }

    @Test func refusesWhatCannotBeFollowed() {
        let a = points("trkpt", [at(0, 0)]), b = points("trkpt", [at(0, 500)])
        #expect(throws: GPXFile.Problem.noLine) {
            try GPXFile.parse(gpx("<trk><trkseg>\(a)</trkseg><trkseg>\(b)</trkseg></trk>"))
        }
        #expect(throws: GPXFile.Problem.unreadable) { try GPXFile.parse(Data("not xml".utf8)) }
        #expect(throws: GPXFile.Problem.unreadable) { try GPXFile.parse(Data("<kml></kml>".utf8)) }
        #expect(throws: GPXFile.Problem.noLine) { try GPXFile.parse(gpx(#"<wpt lat="1" lon="2"/>"#)) }
        #expect(throws: GPXFile.Problem.tooSparse) {
            try GPXFile.parse(gpx("<rte>" + points("rtept", [at(0, 0), at(0, 3_000), at(4_000, 3_000)]) + "</rte>"))
        }
    }

    /// Two parts with a transfer between them, each drawn closely.
    @Test func aPauseInTheRecordingDoesNotMakeItTooSparse() throws {
        let file = try GPXFile.parse(gpx("<trk><trkseg>\(points("trkpt", leg((0, 0), (0, 300), every: 100)))</trkseg><trkseg>"
                                         + "\(points("trkpt", leg((0, 40_000), (0, 40_300), every: 100)))</trkseg></trk>"))
        #expect(file.gaps == [4] && file.longestGapMetres > 39_000)
        #expect(throws: GPXFile.Problem.tooSparse) {
            try GPXFile.parse(gpx("<trk><trkseg>\(points("trkpt", [at(0, 0), at(0, 30_000), at(9_000, 40_000)]))</trkseg></trk>"))
        }
    }

    @Test func theLastBendBeforeTheEndIsKept() {
        let short = [at(0, 0), at(0, 10)]
        let dense = leg((0, 0), (0, Double(GPXFile.maxPoints) * 20), every: 10)
        #expect(GPXFile.thinned([dense, short]).last == short)
        let road = leg((0, 0), (0, 200_000), every: 10) + [at(6, 200_000)]
        let thin = GPXFile.thinned([road])[0]
        #expect(thin.count <= GPXFile.maxPoints && thin.last == road.last)
        #expect(thin.contains { $0.distance(to: at(0, 200_000)) < 40 && $0 != road.last })
        // Thousands of tiny parts still end up within the limit.
        let many = GPXFile.thinned((0..<7_000).map { i in [at(0, Double(i) * 40), at(0, Double(i) * 40 + 20)] })
        #expect(many.reduce(0) { $0 + $1.count } <= GPXFile.maxPoints)
    }

    @Test func thinningKeepsTheEndAndTheCap() {
        let dense = leg((0, 0), (0, 200_000), every: 10)
        let thin = GPXFile.thinned([dense])[0]
        #expect(thin.count <= GPXFile.maxPoints && thin.first == dense.first && thin.last == dense.last)
        #expect(GPXFile.thinned([Array(repeating: at(0, 0), count: 50)])[0].count == 1)
    }

    /// North 1 km, then the recording carries on 2 km east.
    private func broken() throws -> GPXFile {
        try GPXFile.parse(gpx("<trk><trkseg>" + points("trkpt", leg((0, 0), (0, 600))) + "</trkseg><trkseg></trkseg><trkseg>"
            + points("trkpt", leg((0, 610), (0, 1_000))) + "</trkseg><trkseg>"
            + points("trkpt", leg((2_000, 1_000), (2_000, 2_000))) + "</trkseg></trk>"))
    }

    @Test func aBreakInTheRecordingIsKeptButASplitWithNothingMissingIsNot() throws {
        let file = try broken()
        #expect(file.gaps.count == 1 && file.points[file.gaps[0]].distance(to: at(2_000, 1_000)) < 1)
    }

    @Test func theWayAcrossABreakIsCalculatedToItsFarEnd() throws {
        let file = try broken()
        let line = try #require(RouteLine(points: file.points, gaps: file.gaps))
        for (position, progress) in [(at(700, 1_000), 1_000.0), (at(500, 1_400), 990), (at(-60, 980), 900)] {
            guard case .reach(let place, let along) = line.join(from: position, progress: progress) else {
                Issue.record("there is no road to join at \(position)")
                continue
            }
            #expect(place.distance(to: at(2_000, 1_000)) < 2 && abs(along - 3_000) < 5)
        }
        #expect(maneuvers(line.route(from: 0)) == [.arrival], "no turns are invented at the break")
        guard case .reach(let place, _) = line.reversed().join(from: at(1_000, 1_000), progress: 1_000) else {
            Issue.record("the break is there in reverse too")
            return
        }
        #expect(place.distance(to: at(0, 1_000)) < 2)
    }

    @Test func climbsIgnoreNoiseAndNeedHeightsThroughout() throws {
        let line = leg((0, 0), (0, 2_000))
        func file(_ height: (Int) -> String) throws -> GPXFile {
            try GPXFile.parse(gpx("<trk><trkseg>" + line.enumerated().map { i, c in
                "<trkpt lat=\"\(c.latitude)\" lon=\"\(c.longitude)\">\(height(i))</trkpt>"
            }.joined() + "</trkseg></trk>"))
        }
        func upAndDown(_ i: Int) -> String {
            let climbed = i <= 50 ? i * 4 : 400 - i * 4
            return "<ele>\(900 + climbed + i % 2 * 2)</ele>"
        }
        let hill = try #require(try file(upAndDown).elevation)
        #expect(abs(hill.ascent - 200) <= 8 && abs(hill.descent - 200) <= 8 && abs(hill.highest - 1_100) <= 6)
        #expect(hill.samples.count == 80 && hill.samples[0] == 900)
        let flat = try #require(try file { "<ele>\(900 + $0 % 2 * 3)</ele>" }.elevation)
        #expect(flat.ascent == 0 && flat.descent == 0)
        #expect(try file { $0 < 50 ? "<ele>900</ele>" : "" }.elevation == nil)
        let up = try #require(try file { "<ele>\(900 + $0)</ele>" }.elevation)
        #expect(up.reversed.descent == up.ascent && up.reversed.samples.first == up.samples.last)
    }

    @Test func theStretchAheadStopsAtTheEnd() {
        #expect(line.ahead(from: 500, metres: 1_000).last!.distance(to: at(500, 1_000)) < 2)
        #expect(line.ahead(from: 2_900, metres: 1_000).last == line.points.last && line.ahead(from: 3_000, metres: 100).isEmpty)
    }

    @Test func theRemainderOfARouteKeepsOnlyWhatIsAhead() throws {
        let route = PlannedRoute(steps: [
            PlannedStep(points: [at(0, 0)], instructions: ""),
            PlannedStep(points: leg((0, 0), (0, 1_000)), instructions: "Turn right onto First Road"),
            PlannedStep(points: leg((0, 1_000), (1_000, 1_000)), instructions: "Turn left onto Second Road"),
            PlannedStep(points: leg((1_000, 1_000), (1_000, 2_000)), instructions: "Arrive at the destination"),
        ], expectedTravelSeconds: 300)
        let whole = try #require(RouteLine(route))
        #expect(maneuvers(whole.remainder(of: route, from: 0)) == [.turnRight, .turnLeft, .arrival])
        let rest = whole.remainder(of: route, from: 1_500)
        #expect(maneuvers(rest) == [.turnLeft, .arrival] && abs(rest.expectedTravelSeconds - 150) < 1)
        #expect(rest.steps[0].points[0].distance(to: at(500, 1_000)) < 1)
        for back in [0.0, 0.5, 3, 20] {
            #expect(maneuvers(whole.remainder(of: route, from: whole.length - back)) == [.arrival], "\(back) m from the end")
        }
        #expect(try JSONDecoder().decode(PlannedRoute.self, from: JSONEncoder().encode(route)) == route)
    }

    @Test func aNewStopGoesWhereItFits() {
        let stops = [at(0, 1_000), at(0, 2_000)]
        func position(_ y: Double) -> Int { StopPlanner.bestPosition(for: at(50, y), among: stops, from: at(0, 0), to: at(0, 3_000)) }
        #expect([500, 1_500, 2_500].map(position) == [0, 1, 2])
        #expect(StopPlanner.bestPosition(for: at(0, 10), among: [], from: at(0, 0), to: at(0, 3_000)) == 0)
    }

    @Test func pinsNearTheLineAreKeptInRidingOrder() throws {
        func wpt(_ x: Double, _ y: Double, _ body: String) -> String {
            let c = at(x, y)
            return "<wpt lat=\"\(c.latitude)\" lon=\"\(c.longitude)\">\(body)</wpt>"
        }
        let line = leg((0, 0), (0, 10_000))
        let file = try GPXFile.parse(gpx(
            wpt(100, 8_000, "<name>Top &amp; view</name><sym>Summit</sym>")
            + wpt(50, 2_000, "<name>HP pump</name><type>user</type><sym>Gas Station</sym><extensions><x><name>inner</name></x></extensions>")
            + wpt(9_000, 5_000, "<name>Other trip</name>") + wpt(-300, 4_000, "<name>Gasthof\nPost</name>")
            + "<wpt lat=\"x\" lon=\"1\"><name>Broken</name></wpt>"
            + "<trk><name>Ghats</name><trkseg>" + points("trkpt", line) + "</trkseg></trk>"))
        #expect(file.name == "Ghats", "a pin's name is not the route's")
        #expect(file.waypoints.map(\.name) == ["HP pump", "Gasthof Post", "Top & view"])
        #expect(file.waypoints.map(\.kind) == [.fuel, .other, .pass])
        #expect(abs(file.waypoints[0].alongMetres - file.distanceMetres / 5) < 1)
        let many = try GPXFile.parse(gpx((0..<500).map { wpt(0, Double($0) * 20, "") }.joined()
            + "<trk><trkseg>" + points("trkpt", line) + "</trkseg></trk>"))
        #expect(many.waypoints.count == RouteWaypoint.maxCount && many.waypoints[0].name.isEmpty)
        #expect(RouteWaypoint.kind(symbol: "", name: "Chai at the bend") == .food)
    }
}
