import CoreLocation
import MapKit
import RideCore

/// Location samples and authorisation, separated from `CLLocationManager` so the
/// provider's own logic runs unchanged against scripted samples in tests.
@MainActor
protocol LocationClient: AnyObject {
    var onSamples: (([LocationSample]) -> Void)? { get set }
    var onAuthorizationDenied: (() -> Void)? { get set }
    var isRunning: Bool { get }
    /// Also while it runs, to change how. `precise` costs more battery.
    func start(background: Bool, precise: Bool)
    func stop()
}

/// What a directions engine is asked for.
struct DirectionsQuery: Sendable, Equatable {
    var origin: Coordinate
    var destination: Coordinate
    var avoidTolls: Bool
    var avoidHighways: Bool
    var alternatives: Bool
    /// Degrees clockwise from north; only when the rider is moving. MapKit has no use for this one or the next.
    var heading: Double? = nil
    /// The newest last.
    var avoiding: [BlockedRoad] = []
    var curviness: RouteCurviness = .fast
    var prefersPaved = false
    var localOnly = false
}

/// A route candidate as plain values, whichever engine found it: MapKit objects never leave their client.
struct PlannedCandidate: Sendable, Codable {
    var route: PlannedRoute
    var line: [Coordinate]
    var option: RouteOption
}

extension PlannedCandidate {
    /// Apple's terms govern it: kept only for the ride, never drawn on another map.
    var isAppleDerived: Bool { option.source == nil || option.source == .apple }
}

@MainActor
protocol DirectionsClient: AnyObject {
    /// At most one calculation at a time; a new one cancels the previous.
    func calculate(_ query: DirectionsQuery,
                   completion: @escaping @MainActor (Result<[PlannedCandidate], RouteRequestFailure>) -> Void)
    func cancel()
}

@MainActor
final class CoreLocationClient: NSObject, LocationClient, CLLocationManagerDelegate {
    var onSamples: (([LocationSample]) -> Void)?
    var onAuthorizationDenied: (() -> Void)?
    private(set) var isRunning = false
    private let manager: CLLocationManager

    init(manager: CLLocationManager = CLLocationManager()) {
        self.manager = manager
        super.init()
        manager.delegate = self
        manager.activityType = .automotiveNavigation
        manager.distanceFilter = kCLDistanceFilterNone
        manager.pausesLocationUpdatesAutomatically = false
    }

    func start(background: Bool, precise: Bool) {
        manager.desiredAccuracy = precise ? kCLLocationAccuracyBestForNavigation : kCLLocationAccuracyNearestTenMeters
        manager.allowsBackgroundLocationUpdates = background
        manager.showsBackgroundLocationIndicator = background
        guard !isRunning else { return }
        isRunning = true
        manager.startUpdatingLocation()
    }

    func stop() {
        manager.allowsBackgroundLocationUpdates = false
        manager.showsBackgroundLocationIndicator = false
        guard isRunning else { return }
        isRunning = false
        manager.stopUpdatingLocation()
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard manager.accuracyAuthorization == .fullAccuracy else { return }
        let samples = locations.compactMap { location in
            Coordinate(latitude: location.coordinate.latitude, longitude: location.coordinate.longitude).map {
                LocationSample(coordinate: $0, horizontalAccuracy: location.horizontalAccuracy, timestamp: location.timestamp,
                               altitude: location.altitude, verticalAccuracy: location.verticalAccuracy,
                               speed: location.speed, speedAccuracy: location.speedAccuracy,
                               course: location.course, courseAccuracy: location.courseAccuracy)
            }
        }
        MainActor.assumeIsolated { onSamples?(samples) }
    }

    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        let status = manager.authorizationStatus, reduced = manager.accuracyAuthorization == .reducedAccuracy
        MainActor.assumeIsolated {
            switch status {
            case .denied, .restricted: onAuthorizationDenied?()
            // Allowed again in Settings, perhaps in the middle of a ride.
            case .authorizedAlways, .authorizedWhenInUse:
                if reduced { onAuthorizationDenied?() }
                else if isRunning { self.manager.startUpdatingLocation() }
            default: break
            }
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        // After any other error iOS keeps trying by itself.
        guard (error as? CLError)?.code == .denied, [.denied, .restricted].contains(manager.authorizationStatus) else { return }
        MainActor.assumeIsolated { onAuthorizationDenied?() }
    }
}

/// Reports the rider's answer to the iOS location question.
@MainActor
final class LocationAnswer: NSObject, CLLocationManagerDelegate {
    var onAnswer: (() -> Void)?

    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        MainActor.assumeIsolated { onAnswer?() }
    }
}

@MainActor
final class MapKitDirectionsClient: DirectionsClient {
    private var directions: MKDirections?
    private var generation = 0

    func calculate(_ query: DirectionsQuery,
                   completion: @escaping @MainActor (Result<[PlannedCandidate], RouteRequestFailure>) -> Void) {
        cancel()
        let request = MKDirections.Request()
        request.source = MKMapItem(placemark: MKPlacemark(coordinate: Self.location(query.origin)))
        request.destination = MKMapItem(placemark: MKPlacemark(coordinate: Self.location(query.destination)))
        request.transportType = .automobile
        request.tollPreference = query.avoidTolls ? .avoid : .any
        request.highwayPreference = query.avoidHighways ? .avoid : .any
        request.requestsAlternateRoutes = query.alternatives
        let directions = MKDirections(request: request)
        self.directions = directions
        generation += 1
        let mine = generation
        directions.calculate { response, error in
            let planned = (response?.routes ?? []).prefix(3).enumerated().map { Self.planned($0.element, id: $0.offset) }
                .sorted { $0.option.expectedSeconds < $1.option.expectedSeconds }
            let failure = error.map(Self.failure)
            Task { @MainActor in
                guard mine == self.generation else { return }
                self.directions = nil
                guard !planned.isEmpty else { return completion(.failure(failure ?? .noRoute)) }
                let scored = await Task.detached(priority: .userInitiated) {
                    planned.map { candidate in
                        var candidate = candidate
                        candidate.option.twistiness = Twistiness.score(candidate.route)
                        return candidate
                    }
                }.value
                if mine == self.generation { completion(.success(scored)) }
            }
        }
    }

    func cancel() {
        generation += 1
        directions?.cancel()
        directions = nil
    }

    private static func location(_ c: Coordinate) -> CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: c.latitude, longitude: c.longitude)
    }

    nonisolated private static func planned(_ route: MKRoute, id: Int) -> PlannedCandidate {
        let steps = route.steps.map { PlannedStep(points: coordinates($0.polyline), instructions: $0.instructions) }
        let planned = PlannedRoute(steps: steps, expectedTravelSeconds: route.expectedTravelTime)
        let option = RouteOption(id: id, name: route.name, distanceMetres: route.distance,
                                 expectedSeconds: route.expectedTravelTime,
                                 hasTolls: route.hasTolls, hasHighways: route.hasHighways,
                                 source: .apple)
        return PlannedCandidate(route: planned,
                                line: coordinates(route.polyline), option: option)
    }

    nonisolated private static func coordinates(_ polyline: MKPolyline) -> [Coordinate] {
        var raw = [CLLocationCoordinate2D](repeating: kCLLocationCoordinate2DInvalid, count: polyline.pointCount)
        polyline.getCoordinates(&raw, range: NSRange(location: 0, length: polyline.pointCount))
        return raw.compactMap { Coordinate(latitude: $0.latitude, longitude: $0.longitude) }
    }

    nonisolated static func failure(_ error: Error) -> RouteRequestFailure {
        let nsError = error as NSError
        if nsError.domain == "MKLocationErrorDomain" { return .locationUnavailable }
        if nsError.domain == MKErrorDomain {
            switch UInt(exactly: nsError.code).flatMap(MKError.Code.init(rawValue:)) {
            case .loadingThrottled: return .throttled
            case .directionsNotFound: return .noRoute
            case .serverFailure:
                // Apple reports that no road leads there as a server failure too. 2 is "not at this moment".
                guard let code = nsError.userInfo["MKDirectionsErrorCode"] as? Int, code > 2,
                      let reason = nsError.localizedFailureReason else { return .network }
                return .unreachable(reason)
            default:
                if let cause = nsError.userInfo[NSUnderlyingErrorKey] as? NSError, cause.domain == NSURLErrorDomain { return failure(cause) }
                return .other("MapKit \(nsError.code)")
            }
        }
        if nsError.domain == NSURLErrorDomain {
            return nsError.code == NSURLErrorCancelled ? .cancelled : .network
        }
        if nsError.domain == kCLErrorDomain { return .locationUnavailable }
        return .other("\(nsError.domain) \(nsError.code)")
    }
}
