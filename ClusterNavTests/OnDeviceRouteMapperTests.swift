import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct OnDeviceRouteMapperTests {
    private typealias Mapper = OnDeviceRouteMapper
    private static let origin = Coordinate(latitude: 12.97, longitude: 77.59)!

    private func at(_ x: Double, _ y: Double) -> Coordinate { FakeDirections.point(Self.origin, x: x, y: y) }

    // MARK: Hand-written answers

    private struct Turn {
        var type: Int, from: Int, to: Int
        var names: [String]? = nil, begin: [String]? = nil, exit: Int? = nil
        var metres = 0.0
        var json: [String: Any] {
            var json: [String: Any] = ["type": type, "begin_shape_index": from, "end_shape_index": to, "length": metres / 1_000]
            json["street_names"] = names
            json["begin_street_names"] = begin
            json["roundabout_exit_count"] = exit
            return json
        }
    }

    private func encoded(_ points: [Coordinate]) -> String {
        var text = "", last = (0, 0)
        for point in points {
            let now = (Int((point.latitude * 1e6).rounded()), Int((point.longitude * 1e6).rounded()))
            for change in [now.0 - last.0, now.1 - last.1] {
                var value = change < 0 ? ~(change << 1) : change << 1
                while value >= 0x20 { text.unicodeScalars.append(UnicodeScalar(UInt8((0x20 | value & 0x1F) + 63))); value >>= 5 }
                text.unicodeScalars.append(UnicodeScalar(UInt8(value + 63)))
            }
            last = now
        }
        return text
    }

    private func trip(_ legs: [([Coordinate], [Turn])], time: Double = 600, length: Double = 5, summary: [String: Any] = [:], units: String = "kilometers") -> [String: Any] {
        ["legs": legs.map { ["shape": encoded($0.0), "maneuvers": $0.1.map(\.json)] },
         "summary": ["time": time, "length": length].merging(summary) { $1 }, "units": units]
    }

    private func candidates(_ trip: [String: Any], alternates: [[String: Any]] = []) throws -> [PlannedCandidate]? {
        var answer: [String: Any] = ["trip": trip]
        if !alternates.isEmpty { answer["alternates"] = alternates.map { ["trip": $0] } }
        return Mapper.candidates(from: try JSONSerialization.data(withJSONObject: answer))
    }

    private func only(_ legs: [([Coordinate], [Turn])]) throws -> PlannedCandidate { try #require(try candidates(trip(legs))?.first) }

    /// The JSON rounds to about ten centimetres.
    private func isNear(_ a: [Coordinate], _ b: [Coordinate]) -> Bool { a.count == b.count && zip(a, b).allSatisfy { $0.distance(to: $1) < 0.3 } }

    // MARK: Tests

    @Test func polylinesAreReadWithSixDecimals() throws {
        func matches(_ text: String, _ places: [(Double, Double)]) -> Bool {
            guard let points = Mapper.decodePolyline6(text), points.count == places.count else { return false }
            return zip(points, places).allSatisfy { abs($0.latitude - $1.0) < 1e-9 && abs($0.longitude - $1.1) < 1e-9 }
        }
        #expect(matches("_dvvWo}~~rCgxG??~_F", [(12.9716, 77.5946), (12.9761, 77.5946), (12.9761, 77.5910)]))
        #expect(matches("lz}q_Awybl_HuAgEww}q_A~_cl_H_zhmcAozanZ", [(-33.865143, 151.2099), (-33.8651, 151.21), (0, 0), (35.886, 14.403)]))
        #expect(matches("_p~iF~ps|U_ulLnnqC_mqNvxq`@", [(3.85, -12.02), (4.07, -12.095), (4.3252, -12.6453)]), "a tenth of its five-decimal reading")
        for bad in ["", "_", "_dvvWo}~~rCgxG", "_dvvWo}~~rC", "\u{7F}\u{7F}", "~~~~~~~~~~~~~~~~~~", "é"] { #expect(Mapper.decodePolyline6(bad) == nil, "\(bad)") }
        let places = [at(0, 0), at(-431.7, 20.2), at(5, -900)]
        #expect(isNear(try #require(Mapper.decodePolyline6(encoded(places))), places))
    }

    @Test func eachManeuverMovesOntoTheStretchBeforeIt() throws {
        let line = [at(0, 0), at(0, 500), at(-400, 500)]
        let found = try only([(line, [Turn(type: 1, from: 0, to: 1, names: ["Start Street"]), Turn(type: 15, from: 1, to: 2, names: ["MG Road"]), Turn(type: 4, from: 2, to: 2)])])
        #expect(found.route.steps.map(\.maneuver) == [.turnLeft, .arrival] && found.route.steps.map(\.road) == ["MG Road", nil])
        #expect(isNear(found.route.steps[0].points, [line[0], line[1]]) && isNear(found.route.steps[1].points, [line[1], line[2]]))
        #expect(found.route.steps.allSatisfy(\.instructions.isEmpty) && isNear(found.line, line))
        let steps = RouteRehearsal.steps(for: found.route)
        #expect(steps.map(\.maneuver) == [.turnLeft, .arrival] && steps[0].roadText == "MG Road" && abs(steps[0].distanceMetres - 500) < 3)
    }

    @Test func everyEngineManeuverHasAnAnswer() {
        let expected: [Int: Maneuver] = [
            4: .arrival, 5: .arrival, 6: .arrival, 7: .straight, 8: .straight, 9: .slightRight, 10: .turnRight, 11: .sharpRight, 12: .uTurnRight,
            13: .uTurnLeft, 14: .sharpLeft, 15: .turnLeft, 16: .slightLeft, 17: .straight, 18: .rampRight, 19: .rampLeft, 20: .rampRight, 21: .rampLeft, 22: .straight,
            23: .keepRight, 24: .keepLeft, 25: .merge, 27: .roundaboutClockwise, 28: .ferry, 29: .straight, 37: .merge, 38: .merge,
        ]
        for type in Array(0...45) + [99, -1] {
            #expect(Mapper.maneuver(type: type) == ((1...3).contains(type) ? nil : expected[type] ?? .unsupported), "\(type)")
        }
    }

    /// In from the south, round clockwise and out to the east.
    private var ring: [Coordinate] {
        [at(0, 0), at(0, 260)] + stride(from: 270.0, through: 0, by: -15).map { degrees in
            let angle = degrees * .pi / 180
            return at(40 * cos(angle), 300 + 40 * sin(angle))
        } + [at(340, 300)]
    }

    @Test func aRoundaboutIsOneStepEndingAtItsExit() throws {
        let line = ring, out = line.count - 2
        let found = try only([(line, [Turn(type: 1, from: 0, to: 1), Turn(type: 26, from: 1, to: out, exit: 3), Turn(type: 27, from: out, to: out + 1, names: ["East Road"]),
                                      Turn(type: 5, from: out + 1, to: out + 1)])])
        #expect(found.route.steps.count == 2 && found.route.steps[0].roundaboutExit == 3 && found.route.steps[0].road == "East Road")
        #expect(isNear(found.route.steps[0].points, Array(line[0...out])) && isNear(found.line, line))
        let step = try #require(RouteRehearsal.steps(for: found.route).first)
        #expect(step.maneuver == .roundaboutClockwise && step.roundaboutExit == 3 && step.roadText == "East Road")
        #expect(step.roundaboutDirection == .right && abs(step.distanceMetres - 260) < 25, "counted down to where the ring begins: \(step)")
    }

    @Test func aRoundaboutOnlyLeftOrOnlyEnteredIsHandled() throws {
        let line = ring, out = line.count - 2
        let left = try only([(line, [Turn(type: 1, from: 0, to: out), Turn(type: 27, from: out, to: out + 1, names: ["East Road"]), Turn(type: 4, from: out + 1, to: out + 1)])])
        #expect(left.route.steps.map(\.maneuver) == [.roundaboutClockwise, .arrival] && left.route.steps[0].roundaboutExit == nil && left.route.steps[0].road == "East Road")
        let entered = try only([(line, [Turn(type: 1, from: 0, to: 1), Turn(type: 26, from: 1, to: out, exit: 0), Turn(type: 4, from: out, to: out)])])
        #expect(entered.route.steps.map(\.maneuver) == [.unsupported, .arrival])
        let unnumbered = try only([(line, [Turn(type: 1, from: 0, to: 1), Turn(type: 26, from: 1, to: out, exit: 0), Turn(type: 27, from: out, to: out + 1), Turn(type: 4, from: out + 1, to: out + 1)])])
        #expect(unnumbered.route.steps[0].roundaboutExit == nil && unnumbered.route.steps[0].maneuver == .roundaboutClockwise)
    }

    @Test func aStopOnTheWayIsNotAnArrival() throws {
        let found = try #require(Mapper.candidates(from: try Fixtures.data("two-legs.json"))?.first)
        let steps = RouteRehearsal.steps(for: found.route)
        #expect(steps.filter { $0.maneuver == .arrival }.count == 1 && steps.last?.maneuver == .arrival && !steps.contains { $0.maneuver == .unsupported })
        #expect(zip(found.line, found.line.dropFirst()).allSatisfy { $0 != $1 }, "no point twice in a row")
        let joined = try only([([at(0, 0), at(0, 500)], [Turn(type: 1, from: 0, to: 1), Turn(type: 4, from: 1, to: 1)]),
                               ([at(0, 500), at(0, 900), at(300, 900)], [Turn(type: 1, from: 0, to: 1), Turn(type: 10, from: 1, to: 2), Turn(type: 4, from: 2, to: 2)])])
        #expect(joined.route.steps.map(\.maneuver) == [.turnRight, .arrival] && isNear(joined.route.steps[0].points, [at(0, 0), at(0, 500), at(0, 900)]))
    }

    private let short: [([Coordinate], [Turn])] = [([Self.origin, FakeDirections.point(Self.origin, x: 0, y: 500)], [Turn(type: 1, from: 0, to: 1), Turn(type: 4, from: 1, to: 1)])]

    @Test func timeDistanceTollsAndHighwaysComeFromTheSummary() throws {
        let plain = try #require(try candidates(trip(short, time: 321, length: 4.5))?.first)
        #expect(plain.route.expectedTravelSeconds == 321 && plain.option.expectedSeconds == 321 && plain.option.distanceMetres == 4_500)
        #expect(!plain.option.hasTolls && !plain.option.hasHighways && plain.option.source == .onDevice && !plain.isAppleDerived && plain.option.twistiness != nil)
        let other = try #require(try candidates(trip(short, length: 2, summary: ["has_toll": true, "has_highway": true], units: "miles"))?.first)
        #expect(other.option.hasTolls && other.option.hasHighways && abs(other.option.distanceMetres - 3_218.688) < 0.001)
    }

    @Test func alternativesComeSortedWithTheirOwnIDs() throws {
        let mixed = try candidates(trip(short), alternates: [[:], trip([]), trip(short)])
        #expect(mixed?.count == 2)
        let found = try #require(try candidates(trip(short, time: 700), alternates: [trip(short, time: 900), trip(short, time: 650), trip(short, time: 1)]))
        #expect(found.map(\.option.id) == [2, 0, 1] && found.map(\.option.expectedSeconds) == [650, 700, 900], "three at most")
        let real = try #require(Mapper.candidates(from: try Fixtures.data("alternates.json")))
        #expect(real.count == 3 && real.map(\.option.id) == [0, 1, 2] && Set(real.map(\.option.name)).count > 1)
    }

    @Test func namesTheVoiceCannotReadAreLeftOut() {
        #expect(Mapper.roadName(["  MG Road "]) == "MG Road" && Mapper.roadName(["NH 44", "Other"]) == "NH 44" && Mapper.roadName(["Triq l-Imġarr"]) == "Triq l-Imġarr")
        #expect(Mapper.roadName(["महात्मा गांधी मार्ग", "NH 44"]) == "NH 44")
        for names in [nil, [], [""], ["ಮಹಾತ್ಮ ಗಾಂಧಿ ರಸ್ತೆ"], ["१२"]] as [[String]?] { #expect(Mapper.roadName(names) == nil) }
    }

    @Test func theViaNameIsTheLongestNamedStretch() throws {
        let line = [at(0, 0), at(0, 900), at(300, 900), at(300, 1_500)]
        let found = try only([(line, [Turn(type: 1, from: 0, to: 1, metres: 900), Turn(type: 10, from: 1, to: 2, names: ["Lane"], metres: 300),
                                      Turn(type: 15, from: 2, to: 3, names: ["Ring Road"], begin: ["Service Road"], metres: 600), Turn(type: 4, from: 3, to: 3)])])
        #expect(found.option.name == "Ring Road" && found.route.steps.map(\.road) == ["Lane", "Service Road", nil], "the turn is into the service road")
        #expect(try only(short).option.name.isEmpty)
    }

    @Test func anAnswerThatMakesNoSenseIsRefused() throws {
        let line = [at(0, 0), at(0, 500), at(-400, 500)]
        func refuses(_ turns: [Turn]) throws -> Bool { try candidates(trip([(line, turns)])) == nil }
        #expect(try refuses([Turn(type: 1, from: 0, to: 1), Turn(type: 4, from: 3, to: 3)]), "past the end")
        #expect(try refuses([Turn(type: 1, from: 1, to: 0), Turn(type: 4, from: 2, to: 2)]) && refuses([Turn(type: 1, from: 1, to: 2), Turn(type: 4, from: 0, to: 0)]), "out of order")
        #expect(try refuses([Turn(type: 1, from: -1, to: 0), Turn(type: 4, from: 2, to: 2)]) && refuses([Turn(type: 4, from: 0, to: 2)]) && refuses([]))
        #expect(try candidates(trip([])) == nil && candidates(trip(short, time: -1)) == nil)
        for text in ["", "{}", "[]", #"{"code":171,"message":"x"}"#] {
            #expect((try? Mapper.result(.success(text)).get()) == nil)
            guard case .failure(.other("on-device answer unreadable")) = Mapper.result(.success(text)) else { Issue.record("\(text)"); continue }
        }
    }

    @Test func engineCodesBecomeTheAppsFailures() {
        func failure(_ code: Int) -> RouteRequestFailure? { if case .failure(let failure) = Mapper.result(.failure(.engine(code: code))) { failure } else { nil } }
        let nowhere = RouteRequestFailure.unreachable("The offline map has no road near the start or the end of this trip.")
        #expect(failure(171) == nowhere && failure(441) == nowhere && failure(442) == .noRoute && failure(170) == .noOfflineMap)
        #expect(failure(154) == .other("route too long") && failure(-1) == .other("on-device -1") && failure(500) == .other("on-device 500"))
        guard case .failure(.noOfflineMap) = Mapper.result(.failure(.notReady)) else { Issue.record("not ready"); return }
    }

    @Test func aMissingOfflineMapHasItsOwnWordsAndIsLoggedAsANetworkFailure() {
        #expect(RouteRequestFailure.noOfflineMap.message.contains("offline maps on this phone don't cover this trip"))
        #expect(AppModel.summary(for: .noOfflineMap) == .failedNetwork)
    }

    /// Gozo: left-hand traffic, three roundabouts, an exit and a fork.
    @Test func aRealAnswerIsARouteGuidanceCanRide() throws {
        let json = try Fixtures.data("turns.json")
        let found = try #require(Mapper.candidates(from: json)?.first)
        #expect(GuidanceEngine(route: found.route, session: SessionID(), generation: RouteGeneration(0)) != nil)
        let line = try #require(RouteLine(points: found.line))
        #expect(abs(line.length / found.option.distanceMetres - 1) < 0.01, "\(line.length) of \(found.option.distanceMetres)")
        let steps = RouteRehearsal.steps(for: found.route)
        #expect(steps.last?.maneuver == .arrival && !steps.contains { $0.maneuver == .unsupported })
        #expect(steps.contains { $0.maneuver == .roundaboutClockwise && $0.roundaboutExit != nil && $0.roundaboutDirection != nil })
        #expect(!found.option.name.isEmpty)
        print("on-device route: \(try JSONEncoder().encode(found).count / Int(line.length / 1_000)) bytes for each kilometre")
    }
}
