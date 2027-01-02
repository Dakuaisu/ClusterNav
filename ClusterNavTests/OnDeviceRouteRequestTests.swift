import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct OnDeviceRouteRequestTests {
    private let origin = Coordinate(latitude: 12.9716, longitude: 77.5946)!

    private func at(_ x: Double, _ y: Double) -> Coordinate { FakeDirections.point(origin, x: x, y: y) }

    private func query(alternatives: Bool = true) -> DirectionsQuery {
        DirectionsQuery(origin: origin, destination: at(3_000, 4_000), avoidTolls: false, avoidHighways: false, alternatives: alternatives)
    }

    private func request(_ query: DirectionsQuery) throws -> NSDictionary {
        try #require(try JSONSerialization.jsonObject(with: Data(OnDeviceRouteRequest.json(for: query).utf8)) as? NSDictionary)
    }

    private func motorcycle(_ query: DirectionsQuery) throws -> NSDictionary {
        try #require(try request(query).value(forKeyPath: "costing_options.motorcycle") as? NSDictionary)
    }

    @Test func aPlainTripAsksForAMotorcycleRouteAndTwoAlternatives() throws {
        let to = at(3_000, 4_000)
        #expect(try request(query()) == [
            "locations": [["lat": origin.latitude, "lon": origin.longitude, "type": "break"], ["lat": to.latitude, "lon": to.longitude, "type": "break"]],
            "costing": "motorcycle", "costing_options": ["motorcycle": ["use_highways": 0.5, "use_tolls": 0.5]], "alternates": 2,
            "directions_type": "maneuvers", "units": "kilometers", "roundabout_exits": true,
        ] as NSDictionary)
        #expect(try request(query(alternatives: false))["alternates"] as? Int == 0)
        #expect(OnDeviceRouteRequest.json(for: query()) == OnDeviceRouteRequest.json(for: query()), "the same every time")
    }

    /// The answers that the tests of the mapper use were asked for in the same words.
    @Test func theTestAnswersWereAskedForInTheSameWay() throws {
        let fixture = try #require(try JSONSerialization.jsonObject(with: Fixtures.data("fixture.json")) as? NSDictionary)
        let asked = try #require(fixture.value(forKeyPath: "requests.alternates") as? NSDictionary)
        let from = try #require(Coordinate(latitude: 36.0440, longitude: 14.2395)), to = try #require(Coordinate(latitude: 36.0252, longitude: 14.2990))
        #expect(try request(DirectionsQuery(origin: from, destination: to, avoidTolls: false, avoidHighways: false, alternatives: true)) == asked)
    }

    @Test func avoidingTollsAndHighwaysTurnsTheirUseToZero() throws {
        var wanted = query()
        wanted.avoidTolls = true
        #expect(try motorcycle(wanted) == ["use_highways": 0.5, "use_tolls": 0.0])
        (wanted.avoidTolls, wanted.avoidHighways) = (false, true)
        #expect(try motorcycle(wanted) == ["use_highways": 0.0, "use_tolls": 0.5])
    }

    @Test func aRerouteOnTheMoveSaysWhichWayTheRiderIsGoing() throws {
        var wanted = query()
        for (heading, sent) in [(271.6, 272), (359.7, 0), (0, 0), (-90, 270), (360e18, 0)] as [(Double, Int)] {
            wanted.heading = heading
            let request = try request(wanted), places = try #require(request["locations"] as? [NSDictionary])
            #expect(places[0]["heading"] as? Int == sent && places[0]["heading_tolerance"] as? Int == 60 && places[1]["heading"] == nil, "\(heading)")
            #expect(request["alternates"] as? Int == 0, "one answer, and soon")
        }
        wanted.heading = .nan
        #expect(try (request(wanted)["locations"] as? [NSDictionary])?[0]["heading"] == nil)
    }

    @Test func blockedRoadsBecomePlacesToKeepAwayFrom() throws {
        var wanted = query()
        let older = try #require(BlockedRoad([at(0, 0), at(0, 5_000)])), newer = try #require(BlockedRoad([at(900, 0), at(900, 500)]))
        wanted.avoiding = [older, newer]
        let places = try #require(try request(wanted)["exclude_locations"] as? [NSDictionary])
        let first = newer.samples()
        #expect(places.count == 50 && places[0] == ["lat": first[0].latitude, "lon": first[0].longitude], "the newest first, and no more than the engine takes")
        #expect(places[first.count] == ["lat": older.samples()[0].latitude, "lon": older.samples()[0].longitude])
    }

    @Test func aVeryLongTripAsksForOneRoute() throws {
        var wanted = query()
        wanted.destination = at(0, 490_000)
        #expect(try request(wanted)["alternates"] as? Int == 2)
        wanted.destination = at(0, 510_000)
        #expect(try request(wanted)["alternates"] as? Int == 0)
    }

    @Test func nothingAboutTheTimeOfDayIsSent() throws {
        var wanted = query()
        wanted.heading = 10
        wanted.avoiding = [try #require(BlockedRoad([at(0, 0), at(0, 300)]))]
        let sent = try request(wanted)
        #expect(Set(sent.allKeys.compactMap { $0 as? String }) == ["locations", "costing", "costing_options", "alternates", "exclude_locations", "directions_type", "units", "roundabout_exits"])
        #expect(try Set(motorcycle(wanted).allKeys.compactMap { $0 as? String }) == ["use_highways", "use_tolls"])
    }
}
