import Foundation
import Testing
@testable import RideCore

@Suite("Sharing routes and plans")
struct GPXExportTests {
    /// Hides exactly 500 m at both ends.
    private let plain = UUID(uuidString: "00000000-0000-4000-8000-000000000000")!

    private func at(_ metresNorth: Double, _ east: Double = 0) -> Coordinate {
        Coordinate(latitude: 12.97 + metresNorth / 111_195, longitude: 77.59 + east / 108_350)!
    }

    @Test func aSharedRouteComesBackAsItWas() throws {
        let points = (0...60).map { at(Double($0) * 50) } + (0...20).map { at(3_400 + Double($0) * 50) }
        let pins = RouteWaypoint.Kind.allCases.enumerated().map { RouteWaypoint(at: at(300 + Double($0) * 300), name: "P\($0) & <b>", kind: $1, alongMetres: 0) }
        let text = GPXExport.route(name: "Hills \"A\" & B\u{1}", points: points, gaps: [61], waypoints: pins)
        #expect(!text.contains("<time>") && GPXExport.readPlan(Data(text.utf8)) == nil)
        let file = try GPXFile.parse(Data(text.utf8))
        #expect(file.name == "Hills \"A\" & B" && file.points.count == points.count && file.gaps == [61])
        #expect(zip(file.points, points).allSatisfy { $0.distance(to: $1) < 0.1 })
        #expect(file.waypoints.map(\.kind) == RouteWaypoint.Kind.allCases && file.waypoints[0].name == "P0 & <b>")
    }

    @Test func leavingOutTheEndsLeavesNothingNearThem() throws {
        let points = (0...100).map { at(Double($0) * 50) }
        let pins = [RouteWaypoint(at: at(100, 200), name: "Home", kind: .other, alongMetres: 100), RouteWaypoint(at: at(2_500), name: "Tea", kind: .food, alongMetres: 2_500)]
        let cut = try #require(GPXExport.withoutEnds(points, gaps: [5, 50, 98], waypoints: pins, of: plain))
        #expect(cut.points.allSatisfy { $0.distance(to: points[0]) >= 499 && $0.distance(to: points[100]) >= 499 })
        #expect(cut.waypoints.map(\.name) == ["Tea"] && cut.gaps.count == 1 && cut.points[cut.gaps[0]] == points[50])
        #expect(GPXExport.withoutEnds(Array(points.prefix(30)), gaps: [], waypoints: [], of: plain) == nil)
    }

    @Test func placesOnAShortenedRouteAreMeasuredFromItsNewStart() throws {
        let points = stride(from: 0.0, through: 5_000, by: 50).map { at($0) }
        let pins = [100.0, 2_000, 3_000].map { RouteWaypoint(at: at($0), name: "\($0)", kind: .fuel, alongMetres: $0) }
        let cut = try #require(GPXExport.withoutEnds(points, gaps: [], waypoints: pins, of: UUID()))
        #expect(cut.waypoints.count == 2)
        for pin in cut.waypoints { #expect(abs(pin.alongMetres - cut.points[0].distance(to: pin.at)) < 5, "\(pin)") }
        #expect(GPXExport.withoutEnds([at(0), at(0.5)], gaps: [], waypoints: [], of: UUID(), metres: 0) == nil, "nothing is left")
    }

    @Test func twoRidesFromHomeAreNotCutAtTheSameDistance() throws {
        let points = (0...400).map { at(Double($0) * 10) }
        func cut(_ id: UUID) throws -> (Double, Double) {
            let left = try #require(GPXExport.withoutEnds(points, gaps: [], waypoints: [], of: id)).points
            return (left[0].distance(to: points[0]), left[left.count - 1].distance(to: points[400]))
        }
        let ids = (0..<20).map { _ in UUID() }, cuts = try ids.map(cut)
        #expect(cuts.allSatisfy { (500...760).contains($0.0) && (500...760).contains($0.1) })
        #expect(Set(cuts.map { Int($0.0) }).count > 5 && Set(cuts.map { Int($0.1) }).count > 5)
        #expect(try cut(ids[0]) == cuts[0], "the same every time it is shared")
    }

    @Test func aWindingStartAndAPassByHomeStayHidden() throws {
        // 1.2 km up and down the same street, away, back past home, and on.
        let street = (0..<12).flatMap { leg in (0..<4).map { at(leg.isMultiple(of: 2) ? Double($0) * 25 : 100 - Double($0) * 25) } }
        let away = (0...60).map { at(Double($0) * 50) }, back = (0...60).map { at(3_000 - Double($0) * 50, 100) }
        let on = (1...80).map { at(0, 100 + Double($0) * 50) }
        let points = street + away + back + on
        let cut = try #require(GPXExport.withoutEnds(points, gaps: [], waypoints: [], of: plain))
        #expect(cut.points.allSatisfy { $0.distance(to: points[0]) > 500 && $0.distance(to: on[79]) > 500 })
        #expect(cut.gaps.count == 1, "the way past home is a gap, not a straight line through it")
        let read = try GPXFile.parse(Data(GPXExport.route(name: "Loop", points: cut.points, gaps: cut.gaps, waypoints: []).utf8))
        #expect(read.gaps == cut.gaps)
    }

    @Test func aSharedPlanComesBackWithItsStopsAndChoices() throws {
        let plan = RidePlan(name: "Sunday & <coast>", destination: Favourite(label: "Beach", coordinate: at(90_000)),
                            stops: [Favourite(label: "Fuel \"1\"", coordinate: at(20_000)), Favourite(label: "चाय", coordinate: at(40_000))],
                            preferences: RoutePreferences(avoidTolls: true, avoidHighways: false))
        let back = try #require(GPXExport.readPlan(Data(GPXExport.plan(plan).utf8)))
        #expect(back.name == plan.name && back.summary == plan.summary && back.preferences == plan.preferences && back.id != plan.id)
        #expect(zip(back.stops + [back.destination], plan.stops + [plan.destination]).allSatisfy { $0.coordinate.distance(to: $1.coordinate) < 0.1 })
    }

    @Test func oldAndNewPlanAttributesKeepTheirRouteChoices() throws {
        let legacy = #"<?xml version="1.0"?><gpx><rte><name>Old</name><rtept lat="1" lon="2"><name>End</name></rtept></rte><extensions><plan avoidTolls="true" avoidHighways="false"/></extensions></gpx>"#
        let old = try #require(GPXExport.readPlan(Data(legacy.utf8)))
        #expect(old.preferences == RoutePreferences(avoidTolls: true))
        for style in RouteCurviness.allCases {
            let preferences = RoutePreferences(avoidHighways: true, curviness: style, prefersPaved: true)
            let plan = RidePlan(name: "New", destination: Favourite(label: "End", coordinate: at(1_000)), preferences: preferences)
            let exported = GPXExport.plan(plan)
            #expect(exported.contains("curviness=\"\(style.rawValue)\"") && exported.contains("prefersPaved=\"true\""))
            #expect(GPXExport.readPlan(Data(exported.utf8))?.preferences == preferences)
        }
    }

    @Test func namesSurviveAnotherAppSavingTheFile() throws {
        let plan = RidePlan(name: "Sunday", destination: Favourite(label: "Beach", coordinate: at(90_000)))
        let text = GPXExport.plan(plan).replacingOccurrences(of: "<name>Sunday</name>", with: "<name><![CDATA[Sunday]]></name>")
            .replacingOccurrences(of: "<name>Beach</name>", with: "<name><![CDATA[Beach]]></name>")
        let back = try #require(GPXExport.readPlan(Data(text.utf8)))
        #expect(back.name == "Sunday" && back.destination.label == "Beach")
    }

    @Test func aDamagedPlanIsNotGuessedAt() {
        let plan = RidePlan(name: "A", destination: Favourite(label: "B", coordinate: at(0)), stops: [Favourite(label: "C", coordinate: at(900))])
        let text = GPXExport.plan(plan)
        #expect(GPXExport.readPlan(Data(text.replacingOccurrences(of: "lat=\"12.97", with: "lat=\"912.97").utf8)) == nil)
        #expect(GPXExport.readPlan(Data(text.dropLast(20).utf8)) == nil && GPXExport.readPlan(Data()) == nil)
        let place = "<rtept lat=\"1\" lon=\"1\"/>"
        #expect(GPXExport.readPlan(Data(text.replacingOccurrences(of: "</rte>", with: String(repeating: place, count: 9) + "</rte>").utf8)) == nil)
    }

    @Test func aPlanKeepsItsNameUnlessThatIsTaken() {
        var list = RidePlanList()
        let place = Favourite(label: "", coordinate: at(0)), long = String(repeating: "Coorg and back ", count: 5)
        #expect(list.add(RidePlan(name: "2", destination: place)) == "2")
        #expect(list.add(RidePlan(name: " ", destination: place)) == "Ride plan" && list.add(RidePlan(name: "", destination: place)) == "Ride plan 2")
        #expect(list.items.count == 3, "the plan called 2 is still there")
        let whole = String(long.prefix(60)).trimmingCharacters(in: .whitespaces)
        #expect(list.add(RidePlan(name: long, destination: place)) == whole)
        let second = list.add(RidePlan(name: long, destination: place)) ?? ""
        #expect(second.hasSuffix(" 2") && second.count <= 60 && second != whole)
    }

    @Test func aFriendsPlanNeverReplacesMine() {
        var list = RidePlanList()
        let mine = RidePlan(name: "Commute", destination: Favourite(label: "Office", coordinate: at(0)))
        list.save(mine)
        let theirs = RidePlan(name: "commute", destination: Favourite(label: "Elsewhere", coordinate: at(9_000)))
        #expect(list.add(theirs) == "commute 2" && list.add(theirs) == "commute 3")
        #expect(list.items.contains { $0.id == mine.id && $0.destination.label == "Office" })
        list.save(RidePlan(name: "Straße", destination: mine.destination))
        for name in [" Commute ", "\tCOMMUTE\n", "STRASSE"] {
            #expect(list.add(RidePlan(name: name, destination: theirs.destination))?.hasSuffix(name.trimmingCharacters(in: .whitespacesAndNewlines)) == false, "\(name)")
        }
        #expect(list.items.filter { $0.destination.label == "Office" }.count == 2)
        #expect(list.add(RidePlan(name: " ", destination: theirs.destination)) == "Elsewhere")
        for i in 0..<30 { list.save(RidePlan(name: "P\(i)", destination: mine.destination)) }
        #expect(list.add(theirs) == nil && list.items.count == RidePlanList.maxPlans)
    }
}
