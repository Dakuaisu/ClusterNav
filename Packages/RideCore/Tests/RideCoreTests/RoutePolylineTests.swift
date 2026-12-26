import Foundation
import Testing
@testable import RideCore

@Suite("Route geometry")
struct RoutePolylineTests {
    private func metres(_ points: [Coordinate]) -> Double { zip(points, points.dropFirst()).reduce(0) { $0 + $1.0.distance(to: $1.1) } }

    @Test func aLongRouteKeepsItsScaleAtTheFarEnd() throws {
        let points = (0...500).map { Coordinate(latitude: 59 + Double($0) * 0.01, longitude: 10 + Double($0) * 0.01)! }
        let line = try #require(RoutePolyline(points))
        #expect(abs(line.length / metres(points) - 1) < 0.005, "\(line.length)")
        let beside = try #require(points[500].moved(30, towards: 90)), along = try #require(points[500].moved(30, towards: 24))
        #expect(try #require(line.project(beside, within: 0, line.length)).offset < 30.1)
        #expect(beside.distance(to: points[500]) > 29 && along.distance(to: points[500]) > 29)
        #expect(abs(try #require(line.bearing(from: line.length - 500, to: line.length)) - points[499].bearing(to: points[500])) < 1)
    }

    @Test func aRouteMayCrossTheDateLine() throws {
        let west = Coordinate(latitude: -16.8, longitude: 179.99)!, east = Coordinate(latitude: -16.8, longitude: -179.99)!
        for (a, b, bearing) in [(west, east, 90.0), (east, west, 270)] {
            let line = try #require(RouteLine(points: [a, b])), polyline = try #require(RoutePolyline([a, b]))
            #expect(abs(line.length - a.distance(to: b)) < 5)
            #expect(abs(abs(line.point(at: line.length / 2).longitude) - 180) < 0.001)
            #expect(abs(try #require(polyline.bearing(from: 0, to: line.length)) - bearing) < 1)
            #expect(try #require(polyline.project(b, within: 0, line.length)).offset < 1)
            #expect(StopPlanner.searchPoints(along: [a, b]).allSatisfy { StopPlanner.distance(from: $0, to: [a, b]) < 1 })
        }
        #expect(try #require(west.moved(3_000, towards: 90)).longitude < -179.98)
        var places = SavedPlaces()
        places.recordRecent(label: "Ferry", coordinate: Coordinate(latitude: -16.8, longitude: 179.9999)!)
        places.recordRecent(label: "Ferry", coordinate: Coordinate(latitude: -16.8, longitude: -179.9999)!)
        #expect(places.recents.count == 1)
    }

    @Test func tinyStepsStillGetSomewhere() throws {
        for (east, north) in [(1.0, 0.0), (1, 0.4)] {
            let points = (0...20_000).map { at(Double($0) * 0.005 * east, Double($0) * 0.005 * north) }
            let line = try #require(RoutePolyline(points)), whole = points[0].distance(to: points[20_000])
            #expect(abs(line.length - whole) < 1, "\(line.length) m of \(whole)")
            #expect(try #require(line.project(points[20_000], within: 0, line.length)).offset < 0.1)
        }
    }

    @Test func everyPlaceOnALineAcrossTheDateLineIsOnIt() throws {
        let a = Coordinate(latitude: -16.8, longitude: 179.9)!, b = Coordinate(latitude: -16.8, longitude: -179.99)!
        for ends in [[a, b], [b, a]] {
            let line = try #require(RouteLine(points: ends))
            for share in stride(from: 0.1, through: 1, by: 0.1) {
                #expect(abs(ends[0].distance(to: line.point(at: line.length * share)) - line.length * share) < 20, "\(share)")
            }
        }
    }

    @Test func everyPointKnowsItsPlaceEvenWhereTheyRepeat() throws {
        let line = try #require(RoutePolyline([at(0, 0), at(0, 0), at(0, 100), at(0, 100), at(100, 100)]))
        #expect(line.alongs.map { Int($0.rounded()) } == [0, 0, 100, 100, 200])
    }
}
