import Foundation
import Testing
@testable import RideCore

@Suite("Round-trip loops")
struct LoopPlannerTests {
    private func route(_ points: [Coordinate]) -> PlannedRoute {
        PlannedRoute(steps: [PlannedStep(points: points, instructions: "")], expectedTravelSeconds: 600)
    }

    @Test func ringsCloseAtTheStartAndCoverBothDirections() throws {
        let start = at(0, 0), target = 40_000.0
        let rings = LoopPlanner.rings(from: start, distanceMetres: target, direction: .north)
        #expect(rings.count == 3 && rings.allSatisfy { $0.count == 5 && $0.first == start && $0.last == start })
        for ring in rings {
            let distance = zip(ring, ring.dropFirst()).reduce(0.0) { $0 + $1.0.distance(to: $1.1) }
            #expect(abs(distance * 1.3 / target - 1) < 0.02)
            #expect(ring.dropFirst().dropLast().allSatisfy { $0.latitude > start.latitude })
        }
        func orientation(_ points: [Coordinate]) -> Double {
            zip(points, points.dropFirst()).reduce(0) { $0 + ($1.1.longitude - $1.0.longitude) * ($1.1.latitude + $1.0.latitude) }
        }
        #expect(orientation(rings[0]) * orientation(rings[1]) < 0)
        #expect(rings[0][1] != rings[2][1])
        #expect(LoopPlanner.rings(from: start, distanceMetres: .nan, direction: .east).isEmpty)
        #expect(LoopPlanner.rings(from: start, distanceMetres: 0, direction: .east).isEmpty)
    }

    @Test func rankingPenalisesDistanceErrorAndRepeatedRoads() throws {
        let circuit = route([at(0, 0), at(0, 500), at(500, 500), at(500, 0), at(0, 0)])
        let repeated = route([at(0, 0), at(0, 1_000), at(0, 0)])
        let short = route([at(0, 0), at(0, 125), at(125, 125), at(125, 0), at(0, 0)])
        let good = try #require(LoopPlanner.rating(circuit, targetMetres: 2_000))
        let backtrack = try #require(LoopPlanner.rating(repeated, targetMetres: 2_000))
        #expect(backtrack.repeatedMetres > 700 && good.repeatedMetres < 100)
        #expect(LoopPlanner.ranked([repeated, short, circuit], targetMetres: 2_000).first == 2)
        #expect(LoopPlanner.rating(circuit, targetMetres: 0) == nil)
    }

    @Test func generatedGPXUsesTheExistingPointLimitAndKeepsItsEnds() throws {
        let points = (0...20_000).map { at(0, Double($0) * 5) }
        let file = try GPXFile.generated(points: points, name: "Round trip", seconds: 3_600)
        #expect(file.points.count <= GPXFile.maxPoints)
        #expect(file.points.first == points.first && file.points.last == points.last)
        #expect(file.recordedSeconds == 3_600 && file.name == "Round trip")
        #expect(throws: GPXFile.Problem.noLine) { try GPXFile.generated(points: [at(0, 0), at(0, 20)]) }
    }

    @Test func generatedLongStraightSegmentsCanBeExportedAndImportedAgain() throws {
        let points = [at(0, 0), at(0, 5_000), at(5_000, 5_000), at(5_000, 0), at(0, 0)]
        let file = try GPXFile.generated(points: points, name: "Round trip", seconds: 1_800)
        let exported = GPXExport.route(name: "Round trip", points: file.points, gaps: [], waypoints: [])
        let imported = try GPXFile.parse(Data(exported.utf8))
        #expect(imported.points.first == points.first && imported.points.last == points.last)
        #expect(abs(imported.distanceMetres / file.distanceMetres - 1) < 0.01)
    }
}
