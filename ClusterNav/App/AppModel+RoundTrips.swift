import CoreLocation
import Foundation
import RideCore

extension AppModel {
    var canOfferRoundTrip: Bool {
        guard stage == .choosing, mode == .live, provider != nil, case .unmetered = routeGate.policy else { return false }
        return true
    }

    func findRoundTrips(kilometres: Int, direction: LoopDirection) {
        guard canOfferRoundTrip, let provider else { return loop.unavailable("Round trips are not available right now.") }
        guard routingIsOnline else { return loop.unavailable("No connection. Try again when you have signal.") }
        guard termsAccepted else { return loop.unavailable("Accept the navigation notice on the Ride tab first.") }
        switch locationAuthorization() {
        case .authorizedAlways, .authorizedWhenInUse: break
        case .notDetermined:
            askForLocation()
            return loop.unavailable("Allow location access, then try again.")
        default: return loop.unavailable("Location access is off. Enable it in Settings, then try again.")
        }
        guard let fix = provider.lastFix, clock.now < fix.expiresAt, fix.sample.horizontalAccuracy <= 50 else {
            return loop.unavailable("No current GPS fix. Move to open sky and try again.")
        }
        loop.start(from: fix.sample.coordinate, distanceMetres: Double(kilometres) * 1_000, direction: direction,
                   preferences: routePreferences, provider: provider) { [weak self] in
            self.map { $0.canOfferRoundTrip && $0.routingIsOnline } ?? false
        }
    }

    @discardableResult
    func rideRoundTrip(_ id: Int, keep: Bool) -> Bool {
        guard canOfferRoundTrip, !loop.isSearching, let candidate = loop.candidates.first(where: { $0.id == id }) else { return false }
        guard let file = try? GPXFile.generated(points: candidate.points, name: "Round trip",
                                                seconds: candidate.route.expectedTravelSeconds) else {
            loop.unavailable("That round trip could not be saved.")
            return false
        }
        let result = routes.addGenerated(file, keep: keep, now: clock.wallNow)
        guard let id = result.id else {
            loop.unavailable(result.problem ?? "That round trip could not be saved.")
            return false
        }
        rideRoute(SavedRouteRef(id: id))
        return true
    }
}
