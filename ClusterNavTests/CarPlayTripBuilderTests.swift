import CarPlay
import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct CarPlayTripBuilderTests {
    @Test func routeChoicesKeepTheirProviderIdentifiers() {
        let start = Coordinate(latitude: 12.97, longitude: 77.59)!
        let end = Coordinate(latitude: 12.98, longitude: 77.60)!
        let options = [RouteOption(id: 3, name: "First", distanceMetres: 1_500, expectedSeconds: 300, hasTolls: false, hasHighways: false),
                       RouteOption(id: 8, name: "Second", distanceMetres: 2_000, expectedSeconds: 350, hasTolls: false, hasHighways: false)]
        let model = CarPlayTrip(origin: start, destination: end, title: "Destination", choices: options)
        let trip = CarPlayTripBuilder.make(model, previewTag: "Preview 1")
        #expect(trip.routeChoices.count == 2)
        #expect(trip.routeChoices.compactMap { CarPlayTripBuilder.routeID(for: $0, in: model) } == [3, 8])
        #expect(trip.routeChoices.map(\.summaryVariants) == [["First"], ["Second"]])
    }

    @Test func previewIdentitySurvivesADifferentCarPlayTripInstance() {
        let start = Coordinate(latitude: 12.97, longitude: 77.59)!
        let end = Coordinate(latitude: 12.98, longitude: 77.60)!
        let option = RouteOption(id: 3, name: "First", distanceMetres: 1_500, expectedSeconds: 300, hasTolls: false, hasHighways: false)
        let model = CarPlayTrip(origin: start, destination: end, title: "Destination", choices: [option])
        let token = "Preview 1"
        let original = CarPlayTripBuilder.make(model, previewTag: token)
        let returned = CarPlayTripBuilder.make(model, previewTag: token)
        #expect(original !== returned && CarPlayTemplateSurface.isCurrentPreview(returned, token: token))
        #expect(!CarPlayTemplateSurface.isCurrentPreview(returned, token: "Preview 2"))
        #expect(!CarPlayTemplateSurface.isCurrentPreview(returned, token: nil))
    }

    @Test func previewAndRouteIdentifiersSurviveSecureCoding() throws {
        let start = Coordinate(latitude: 12.97, longitude: 77.59)!
        let end = Coordinate(latitude: 12.98, longitude: 77.60)!
        let option = RouteOption(id: 3, name: "First", distanceMetres: 1_500, expectedSeconds: 300, hasTolls: false, hasHighways: false)
        let model = CarPlayTrip(origin: start, destination: end, title: "Destination", choices: [option])
        let token = "Preview 1"
        let original = CarPlayTripBuilder.make(model, previewTag: token)
        original.userInfo = token
        original.routeChoices.first?.userInfo = option.id
        let data = try NSKeyedArchiver.archivedData(withRootObject: original, requiringSecureCoding: true)
        let returned = try #require(try NSKeyedUnarchiver.unarchivedObject(ofClass: CPTrip.self, from: data))
        let returnedChoice = try #require(returned.routeChoices.first)
        #expect(returned.userInfo == nil && returned.routeChoices.first?.userInfo == nil)
        #expect(returned.routeChoices.first?.summaryVariants == ["First"])
        #expect(CarPlayTemplateSurface.isCurrentPreview(returned, token: token))
        #expect(CarPlayTripBuilder.routeID(for: returnedChoice, in: model) == 3)
        #expect(!CarPlayTemplateSurface.isCurrentPreview(returned, token: "Preview 2"))
    }

    @Test func aDismissedCrashDoesNotInterruptUnrelatedAlertsOnEveryCountdownUpdate() {
        let id = UUID()
        let alert = CompanionCrashAlert(id: id, text: "Crash alert: 9 seconds")
        #expect(!CarPlayTemplateSurface.shouldInterruptForCrash(alert, suppressed: id, showingCrash: nil))
        #expect(CarPlayTemplateSurface.shouldInterruptForCrash(alert, suppressed: nil, showingCrash: nil))
        #expect(!CarPlayTemplateSurface.shouldInterruptForCrash(alert, suppressed: nil, showingCrash: id))
        #expect(CarPlayTemplateSurface.shouldInterruptForCrash(nil, suppressed: nil, showingCrash: id))
    }
}
