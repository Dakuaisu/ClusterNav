import CoreLocation
import MapKit
import RideCore

/// Finds places along a route and how long a detour through one takes. Replaceable
/// in tests; the real one asks Apple Maps.
@MainActor
protocol StopFinderClient: AnyObject {
    /// Places of this kind around each point. Nil when no search could be completed.
    func places(_ kind: StopKind, near points: [Coordinate], radius: Double,
                completion: @escaping @MainActor ([StopCandidate]?) -> Void)
    /// Travel time with the traffic of this moment. Nil when unknown.
    func travelSeconds(from origin: Coordinate, to destination: Coordinate, preferences: RoutePreferences,
                       completion: @escaping @MainActor (Double?) -> Void)
    /// Abandons everything in flight; none of it answers afterwards.
    func cancel()
}

/// Starts requests in order, only a few at once: Apple refuses those that come too fast.
@MainActor
final class RequestLine {
    /// Begins the request and returns how to cancel it. `done` has to be called when it has ended.
    typealias Request = (_ done: @escaping @MainActor () -> Void) -> () -> Void
    private let atOnce: Int
    private var waiting: [Request] = []
    private var running: [UUID: () -> Void] = [:]

    init(atOnce: Int) { self.atOnce = atOnce }

    func add(_ request: @escaping Request) {
        waiting.append(request)
        startNext()
    }

    func timed(timers: RideTimers = SystemRideTimers(), expired: @escaping () -> Void,
               start: @escaping (@escaping @MainActor (() -> Void) -> Void) -> () -> Void) {
        add { done in
            var live = true
            var timeout: TimerToken?
            let cancel = start { answer in
                guard live else { return }
                live = false
                timeout?.cancel()
                answer()
                done()
            }
            guard live else { return {} }
            timeout = timers.schedule(after: .seconds(15)) {
                live = false
                cancel()
                expired()
                done()
            }
            return { live = false; timeout?.cancel(); cancel() }
        }
    }

    func cancel() {
        let stopped = running.values
        (waiting, running) = ([], [:])
        stopped.forEach { $0() }
    }

    private func startNext() {
        while running.count < atOnce, !waiting.isEmpty {
            let id = UUID(), request = waiting.removeFirst()
            running[id] = {}
            let stop = request { [weak self] in
                guard let self, running.removeValue(forKey: id) != nil else { return }
                startNext()
            }
            if running[id] != nil { running[id] = stop }
        }
    }
}

@MainActor
final class MapKitStopFinder: StopFinderClient {
    private var generation = 0
    private let line = RequestLine(atOnce: 4)
    private var throttled = false

    func record(_ error: Error?) {
        if (error as? MKError)?.code == .loadingThrottled { throttled = true }
    }

    func places(_ kind: StopKind, near points: [Coordinate], radius: Double,
                completion: @escaping @MainActor ([StopCandidate]?) -> Void) {
        let mine = generation
        guard !points.isEmpty else { return completion([]) }
        let tally = Tally(outstanding: points.count)
        func count(_ found: [StopCandidate]?) {
            if let found {
                tally.succeeded = true
                tally.candidates += found
            }
            tally.outstanding -= 1
            if tally.outstanding == 0 { completion(tally.succeeded ? tally.candidates : nil) }
        }
        for point in points {
            line.timed(expired: { count(nil) }) { [self] finish in
                guard !throttled else { finish { count(nil) }; return {} }
                let request = MKLocalPointsOfInterestRequest(center: Self.location(point), radius: radius)
                request.pointOfInterestFilter = MKPointOfInterestFilter(including: Self.categories(kind))
                let search = MKLocalSearch(request: request)
                search.start { response, error in
                    let found = Self.found(response?.mapItems, error)
                    MainActor.assumeIsolated {
                        guard mine == self.generation else { return }
                        finish {
                            self.record(error)
                            count(found)
                        }
                    }
                }
                return search.cancel
            }
        }
    }

    func travelSeconds(from origin: Coordinate, to destination: Coordinate, preferences: RoutePreferences,
                       completion: @escaping @MainActor (Double?) -> Void) {
        let mine = generation
        line.timed(expired: { completion(nil) }) { [self] finish in
            guard !throttled else { finish { completion(nil) }; return {} }
            let request = MKDirections.Request()
            request.source = MKMapItem(placemark: MKPlacemark(coordinate: Self.location(origin)))
            request.destination = MKMapItem(placemark: MKPlacemark(coordinate: Self.location(destination)))
            request.transportType = .automobile
            request.tollPreference = preferences.avoidTolls ? .avoid : .any
            request.highwayPreference = preferences.avoidHighways ? .avoid : .any
            let directions = MKDirections(request: request)
            directions.calculateETA { response, error in
                let seconds = response?.expectedTravelTime
                MainActor.assumeIsolated {
                    guard mine == self.generation else { return }
                    finish {
                        self.record(error)
                        completion(seconds)
                    }
                }
            }
            return directions.cancel
        }
    }

    func cancel() {
        generation += 1
        throttled = false
        line.cancel()
    }

    @MainActor
    private final class Tally {
        var outstanding: Int
        var succeeded = false
        var candidates: [StopCandidate] = []

        init(outstanding: Int) {
            self.outstanding = outstanding
        }
    }

    private static func categories(_ kind: StopKind) -> [MKPointOfInterestCategory] {
        switch kind {
        case .fuel: [.gasStation]
        case .rest: [.cafe, .restaurant, .restroom]
        }
    }

    private static func location(_ c: Coordinate) -> CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: c.latitude, longitude: c.longitude)
    }

    /// Nil when the search failed. MapKit reports finding nothing as an error too.
    nonisolated static func found(_ items: [MKMapItem]?, _ error: Error?) -> [StopCandidate]? {
        items?.compactMap(candidate) ?? ((error as? MKError)?.code == .placemarkNotFound ? [] : nil)
    }

    nonisolated private static func candidate(_ item: MKMapItem) -> StopCandidate? {
        let point: CLLocationCoordinate2D
        if #available(iOS 26, *) { point = item.location.coordinate } else { point = item.placemark.coordinate }
        guard let name = item.name, !name.isEmpty,
              let coordinate = Coordinate(latitude: point.latitude, longitude: point.longitude) else { return nil }
        return StopCandidate(name: name, coordinate: coordinate)
    }
}

final class LegTravelReply: @unchecked Sendable {
    private let lock = NSLock()
    private var receiver: (@Sendable (LegTravel?) -> Void)?
    private var answered = false
    private var value: LegTravel?

    func install(_ receiver: @escaping @Sendable (LegTravel?) -> Void) {
        lock.lock()
        if answered {
            let value = value
            lock.unlock()
            return receiver(value)
        }
        self.receiver = receiver
        lock.unlock()
    }

    func answer(_ value: LegTravel?) {
        lock.lock()
        guard !answered else { lock.unlock(); return }
        answered = true
        self.value = value
        let receiver = receiver
        self.receiver = nil
        lock.unlock()
        receiver?(value)
    }
}

private final class LegTravelDirections: @unchecked Sendable {
    private let lock = NSLock()
    private let directions: MKDirections
    private var cancelled = false

    init(_ request: MKDirections.Request) { directions = MKDirections(request: request) }

    func start(_ reply: LegTravelReply) {
        lock.lock()
        defer { lock.unlock() }
        guard !cancelled else { return }
        directions.calculateETA { response, _ in
            reply.answer(response.map { LegTravel(seconds: $0.expectedTravelTime, metres: $0.distance) })
        }
    }

    func cancel() {
        lock.lock()
        defer { lock.unlock() }
        cancelled = true
        directions.cancel()
    }
}

struct LegTravel: Equatable, Sendable {
    var seconds: Double
    var metres: Double

    static func ask(from: Coordinate, to: Coordinate, _ preferences: RoutePreferences) async -> LegTravel? {
        let request = MKDirections.Request()
        request.source = MKMapItem(placemark: MKPlacemark(coordinate: .init(latitude: from.latitude, longitude: from.longitude)))
        request.destination = MKMapItem(placemark: MKPlacemark(coordinate: .init(latitude: to.latitude, longitude: to.longitude)))
        request.transportType = .automobile
        request.tollPreference = preferences.avoidTolls ? .avoid : .any
        request.highwayPreference = preferences.avoidHighways ? .avoid : .any
        let reply = LegTravelReply(), directions = LegTravelDirections(request)
        let timeout = Task {
            try await Task.sleep(for: .seconds(15))
            reply.answer(nil)
            directions.cancel()
        }
        defer { timeout.cancel() }
        return await withTaskCancellationHandler {
            await withCheckedContinuation { done in
                reply.install { done.resume(returning: $0) }
                directions.start(reply)
            }
        } onCancel: {
            reply.answer(nil)
            directions.cancel()
        }
    }
}
