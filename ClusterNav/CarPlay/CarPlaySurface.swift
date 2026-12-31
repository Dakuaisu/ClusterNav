import Foundation
import RideCore

enum CarPlayDestination: Equatable {
    case place(Favourite)
    case route(SavedRouteRef)
}

struct CarPlayPlace: Equatable {
    let title: String
    let destination: CarPlayDestination
}

struct CarPlayPlaceSection: Equatable {
    let title: String
    let places: [CarPlayPlace]
}

struct CarPlayTrip: Equatable {
    let origin: Coordinate
    let destination: Coordinate
    let title: String
    let choices: [RouteOption]
}

struct CarPlayMapContent {
    let line: [Coordinate]
    let fix: LocationSample?
    let metresToTurn: Double?
    let markers: [GroupMarker]
    let meeting: Coordinate?
    var isPreview = false
}

@MainActor
protocol CarPlaySurfaceDelegate: AnyObject {
    func showDestinations()
    func selectDestination(_ destination: CarPlayDestination)
    func previewRoute(_ id: RouteOption.ID)
    func startRoute(_ id: RouteOption.ID)
    func cancelRoute()
    func acknowledgeCrash(_ id: UUID)
}

extension CarPlaySurfaceDelegate {
    func acknowledgeCrash(_ id: UUID) {}
}

@MainActor
protocol CarPlaySurface: AnyObject {
    var delegate: (any CarPlaySurfaceDelegate)? { get set }
    func installRoot(completion: @escaping (Bool) -> Void)
    func setControls(placesEnabled: Bool, cancelEnabled: Bool)
    func showPlaces(_ sections: [CarPlayPlaceSection])
    func showPreview(_ trip: CarPlayTrip)
    func hidePreview()
    func beginGuidance(_ trip: CarPlayTrip)
    func updateGuidance(_ snapshot: NavigationSnapshot?, symbolName: String?)
    func endGuidance(arrived: Bool)
    func showNavigationAlert(_ text: String, urgent: Bool)
    func showNavigationAlert(urgent: Bool, currentText: @escaping () -> String?)
    func showGroupSOS(currentText: @escaping () -> String?)
    func revalidateNavigationAlerts()
    func updateCrashAlert(_ alert: CompanionCrashAlert?)
    func renderMap(_ content: CarPlayMapContent)
}

extension CarPlaySurface {
    func showNavigationAlert(urgent: Bool, currentText: @escaping () -> String?) {
        if let text = currentText() { showNavigationAlert(text, urgent: urgent) }
    }

    func showGroupSOS(currentText: @escaping () -> String?) {
        showNavigationAlert(urgent: true, currentText: currentText)
    }

    func revalidateNavigationAlerts() {}
}
