import CoreLocation
import Foundation
import RideCore

extension AppModel {
    static let checkingLocationServices = "Location is unavailable. Checking Location Services; try again shortly."

    func refreshLocationServices() async {
        let previous = locationAccessProblem()
        let id = UUID()
        locationServicesRefreshID = id
        locationServicesEnabled = nil
        let check = locationServicesAreEnabled
        let enabled = await Task.detached(priority: .utility) { check() }.value
        guard !Task.isCancelled, locationServicesRefreshID == id else { return }
        locationServicesEnabled = enabled
        locationServicesRefreshed(previous: previous)
    }

    func locationAccessProblem(requirePrecise: Bool = true) -> String? {
        switch locationAuthorization() {
        case .denied:
            switch locationServicesEnabled {
            case true: return "Location access is off. Enable it in Settings > ClusterNav > Location."
            case false: return "Location Services are off for this iPhone. Turn them on in Settings > Privacy & Security > Location Services."
            case nil: return Self.checkingLocationServices
            }
        case .restricted:
            return "Location access is restricted on this iPhone. Live location features are unavailable."
        case .authorizedAlways, .authorizedWhenInUse:
            if requirePrecise && locationAccuracyAuthorization() == .reducedAccuracy {
                return "Precise Location is off. Turn it on in Settings > ClusterNav > Location for current turn guidance."
            }
            return nil
        case .notDetermined:
            return nil
        @unknown default:
            return "Location access is unavailable on this iPhone."
        }
    }

    var locationSettingsUseful: Bool {
        switch locationAuthorization() {
        case .denied: locationServicesEnabled == true
        case .authorizedAlways, .authorizedWhenInUse: locationAccuracyAuthorization() == .reducedAccuracy
        default: false
        }
    }

    var canOfferRoundTrip: Bool {
        guard stage == .choosing, mode == .live, provider != nil, packs.isOffered, case .unmetered = routeGate.policy else { return false }
        return true
    }

    func findRoundTrips(kilometres: Int, direction: LoopDirection) {
        guard canOfferRoundTrip, let provider else { return loop.unavailable("Round trips are not available right now.") }
        guard termsAccepted else { return loop.unavailable("Accept the navigation notice on the Ride tab first.") }
        if let problem = locationAccessProblem() { return loop.unavailable(problem) }
        if locationAuthorization() == .notDetermined {
            let message = "Location finds where your round trip starts. Allow it in the iOS request, then try again."
            loop.unavailable(message)
            return askForLocation(toResume: { [weak self] in
                self?.loop.unavailable(self?.locationAccessProblem() ?? "Location is on. Try again once your position is found.")
            }, while: { [weak self] in self?.loop.message == message })
        }
        guard let fix = provider.lastFix, clock.now >= fix.measuredAt, clock.now < fix.expiresAt,
              clock.now.duration(since: fix.measuredAt) < RideHealthEvaluator.maxMeasurementAge,
              (0...RideHealthEvaluator.maxGuidanceAccuracy).contains(fix.sample.horizontalAccuracy) else {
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
        if recovery.isUnavailable || routes.routes.contains(where: { route in
            route.generated == true && (recovery.journal.pendingStart?.context.savedRoute?.id == route.id
                || recovery.journal.lastCommitted?.context.savedRoute?.id == route.id)
        }) {
            loop.unavailable("Resume or discard your unfinished ride first.")
            return false
        }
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
