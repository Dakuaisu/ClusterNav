import CoreLocation
import Foundation
import RideCore

extension AppModel {
    var canOfferRoundTrip: Bool {
        guard stage == .choosing, mode == .live, provider != nil, packs.isOffered, case .unmetered = routeGate.policy else { return false }
        return true
    }

    func findRoundTrips(kilometres: Int, direction: LoopDirection) {
        guard canOfferRoundTrip, let provider else { return loop.unavailable("Round trips are not available right now.") }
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
        let here = fix.sample.coordinate
        guard let directions = loopDirections?(here) else {
            return loop.unavailable("Round trips are worked out on the phone and need the offline map of this area. Get it in Ride settings, Offline maps.")
        }
        loop.start(from: here, distanceMetres: Double(kilometres) * 1_000, direction: direction,
                   preferences: routePreferences, directions: directions) { [weak self] in
            self?.canOfferRoundTrip ?? false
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
