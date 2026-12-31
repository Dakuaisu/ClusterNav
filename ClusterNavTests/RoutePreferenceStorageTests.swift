import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct RoutePreferenceStorageTests {
    @Test func legacyDefaultsLoadAndNewChoicesPersist() throws {
        let defaults = UserDefaults(suiteName: "RoutePreferences-\(UUID())")!
        defaults.set(Data(#"{"avoidTolls":true,"avoidHighways":false}"#.utf8), forKey: "routePreferences")
        let first = RideHarness(defaults: defaults)
        #expect(first.model.routePreferences == RoutePreferences(avoidTolls: true))
        first.model.routePreferences.curviness = .twisty
        first.model.routePreferences.prefersPaved = true
        let reopened = RideHarness(defaults: defaults)
        #expect(reopened.model.routePreferences == RoutePreferences(avoidTolls: true, curviness: .twisty, prefersPaved: true))
    }

    @Test func anOldHeldLegStillDecodesWithDefaultChoices() throws {
        let from = Coordinate(latitude: 12.9, longitude: 77.5)!, to = Coordinate(latitude: 12.91, longitude: 77.5)!
        let route = PlannedRoute(steps: [PlannedStep(points: [from, to], instructions: "")], expectedTravelSeconds: 100)
        let option = RouteOption(id: 0, name: "Road", distanceMetres: 1_000, expectedSeconds: 100, hasTolls: false, hasHighways: false)
        let leg = HeldRoutes.Leg(from: from, to: to, preferences: RoutePreferences(avoidTolls: true),
                                 route: PlannedCandidate(route: route, line: [from, to], option: option))
        var object = try #require(JSONSerialization.jsonObject(with: JSONEncoder().encode(leg)) as? [String: Any])
        var choices = try #require(object["preferences"] as? [String: Any])
        choices.removeValue(forKey: "curviness")
        choices.removeValue(forKey: "prefersPaved")
        object["preferences"] = choices
        let restored = try JSONDecoder().decode(HeldRoutes.Leg.self, from: JSONSerialization.data(withJSONObject: object))
        #expect(restored.preferences == RoutePreferences(avoidTolls: true))
    }
}
