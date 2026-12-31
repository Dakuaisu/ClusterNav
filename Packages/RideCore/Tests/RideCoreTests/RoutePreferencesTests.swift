import Foundation
import Testing
@testable import RideCore

@Suite("Route preferences")
struct RoutePreferencesTests {
    @Test func oldPreferencesAndUnknownFutureStylesRemainReadable() throws {
        let legacy = Data(#"{"avoidTolls":true,"avoidHighways":false}"#.utf8)
        let old = try JSONDecoder().decode(RoutePreferences.self, from: legacy)
        #expect(old == RoutePreferences(avoidTolls: true, curviness: .fast, prefersPaved: false))
        let future = Data(#"{"avoidTolls":false,"avoidHighways":true,"curviness":"future","prefersPaved":true}"#.utf8)
        #expect(try JSONDecoder().decode(RoutePreferences.self, from: future)
                == RoutePreferences(avoidHighways: true, curviness: .fast, prefersPaved: true))
        for style in RouteCurviness.allCases {
            let preferences = RoutePreferences(avoidTolls: true, avoidHighways: true, curviness: style, prefersPaved: true)
            #expect(try JSONDecoder().decode(RoutePreferences.self, from: JSONEncoder().encode(preferences)) == preferences)
        }
    }

    @Test func engineValuesArePreferencesRatherThanRoadBans() {
        for (style, curvature, highways) in [(RouteCurviness.fast, 0.5, 0.5), (.flowing, 0.75, 0.3), (.twisty, 1.0, 0.1)] {
            let normal = MotorcycleCosting(preferences: RoutePreferences(curviness: style))
            #expect(normal.useCurvature == curvature && normal.useHighways == highways)
            #expect(normal.useTracks == nil && normal.useTrails == nil)
            let paved = MotorcycleCosting(preferences: RoutePreferences(avoidHighways: true, curviness: style, prefersPaved: true))
            #expect(paved.useHighways == 0 && paved.useTracks == 0 && paved.useTrails == 0)
        }
    }

    @Test func legacyRideContextsAndPlansKeepTheirChoices() throws {
        let coordinate = Coordinate(latitude: 12.97, longitude: 77.59)!
        let target = RideDestination(coordinate: coordinate, label: "End", provenance: .saved)
        let preferences = RoutePreferences(avoidTolls: true, avoidHighways: true)
        let context = try #require(RideContext(itinerary: Itinerary(final: target), preferences: preferences))
        let plan = RidePlan(name: "Old", destination: Favourite(label: "End", coordinate: coordinate), preferences: preferences)
        func oldData<T: Encodable>(_ value: T) throws -> Data {
            var object = try #require(JSONSerialization.jsonObject(with: JSONEncoder().encode(value)) as? [String: Any])
            var choices = try #require(object["preferences"] as? [String: Any])
            choices.removeValue(forKey: "curviness")
            choices.removeValue(forKey: "prefersPaved")
            object["preferences"] = choices
            return try JSONSerialization.data(withJSONObject: object)
        }
        #expect(try JSONDecoder().decode(RideContext.self, from: oldData(context)).preferences == preferences)
        #expect(try JSONDecoder().decode(RidePlan.self, from: oldData(plan)).preferences == preferences)
    }

    @Test func groupPlanWireFieldsDoNotIncludeRoutePreferences() throws {
        let place = GroupMessage.Plan.Place(at: Coordinate(latitude: 12.97, longitude: 77.59)!, label: "Stop")
        let message = GroupMessage(rider: UUID(uuidString: "00000000-0000-0000-0000-000000000001")!, sent: 1,
                                   name: "Rider", plan: GroupMessage.Plan(places: [place], by: "Rider", set: 1))
        let object = try #require(JSONSerialization.jsonObject(with: JSONEncoder().encode(message)) as? [String: Any])
        let plan = try #require(object["plan"] as? [String: Any])
        let places = try #require(plan["places"] as? [[String: Any]])
        #expect(Set(object.keys) == Set(["v", "rider", "sent", "name", "plan"]))
        #expect(Set(plan.keys) == Set(["places", "by", "set"]) && Set(places[0].keys) == Set(["a", "o", "l"]))
    }
}
