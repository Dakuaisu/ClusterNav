import CoreLocation
import MapKit
import Observation
import RideCore

/// Place search by name (landmarks, businesses, addresses) through Apple Maps.
/// Suggestions update while typing; choosing one resolves it to a coordinate.
/// Apple's terms require a result to be shown on an Apple map, which the
/// destination confirmation does.
@MainActor
@Observable
final class PlaceSearch: NSObject {
    struct Suggestion: Identifiable, Equatable {
        let id: Int
        let title: String
        let subtitle: String
    }

    var query = "" {
        // A text field writes the same text again when a tap on a result takes its focus away.
        didSet { if query != oldValue { updateQuery() } }
    }
    private(set) var suggestions: [Suggestion] = []
    private(set) var isSearching = false
    private(set) var hasCompletedSearch = false
    private(set) var isResolving = false
    private(set) var errorMessage: String?

    @ObservationIgnored private(set) var completer = MKLocalSearchCompleter()
    @ObservationIgnored private var completions: [MKLocalSearchCompletion] = []
    private static let locationManager = CLLocationManager()
    @ObservationIgnored private let timers: RideTimers
    @ObservationIgnored private var queryTimer: TimerToken?
    @ObservationIgnored private var resolutionTimer: TimerToken?
    @ObservationIgnored private var resolution: (id: UUID, cancel: () -> Void)?

    init(timers: RideTimers = SystemRideTimers()) {
        self.timers = timers
        super.init()
    }

    func clear() {
        query = ""
    }

    func retry() {
        updateQuery()
    }

    /// Resolves a suggestion to a named coordinate.
    func resolve(_ suggestion: Suggestion, whenFound: @escaping @MainActor (Coordinate, String) -> Void) {
        guard let index = Self.index(of: suggestion, in: completions.map { ($0.title, $0.subtitle) }) else { return }
        let search = MKLocalSearch(request: MKLocalSearch.Request(completion: completions[index]))
        resolveResult(title: suggestion.title, start: { reply in
            search.start { response, error in
                // MapKit guarantees this callback on the main queue.
                MainActor.assumeIsolated { reply(response?.mapItems.first, error) }
            }
        }, cancel: search.cancel, completion: whenFound)
    }

    /// Its own place in the list first, because the branches of a chain can look the same. Newer results may
    /// have moved it since it was drawn.
    static func index(of suggestion: Suggestion, in results: [(title: String, subtitle: String)]) -> Int? {
        func fits(_ index: Int) -> Bool { results[index] == (suggestion.title, suggestion.subtitle) }
        return results.indices.contains(suggestion.id) && fits(suggestion.id) ? suggestion.id : results.indices.first(where: fits)
    }

    func resolve(title: String, start: (@escaping @MainActor (MKMapItem?) -> Void) -> Void,
                 cancel: @escaping () -> Void, completion: @escaping @MainActor (Coordinate, String) -> Void) {
        resolveResult(title: title, start: { reply in start { reply($0, nil) } }, cancel: cancel, completion: completion)
    }

    private func resolveResult(title: String, start: (@escaping @MainActor (MKMapItem?, Error?) -> Void) -> Void,
                               cancel: @escaping () -> Void, completion: @escaping @MainActor (Coordinate, String) -> Void) {
        cancelResolution()
        let id = UUID()
        resolution = (id, cancel)
        isResolving = true
        errorMessage = nil
        resolutionTimer = timers.schedule(after: .seconds(15)) { [weak self] in
            guard let self, resolution?.id == id else { return }
            cancelResolution()
            errorMessage = Self.message(for: URLError(.timedOut))
        }
        start { [weak self] item, error in
            guard let self, self.resolution?.id == id else { return }
            self.resolutionTimer?.cancel()
            self.resolution = nil
            self.isResolving = false
            if let error { return self.errorMessage = Self.message(for: error) }
            guard let point = item.map(Self.coordinate),
                  let coordinate = Coordinate(latitude: point.latitude, longitude: point.longitude) else {
                self.errorMessage = "Couldn't find that place. Try another result."
                return
            }
            completion(coordinate, item?.name ?? title)
        }
    }

    static func first(_ name: String) async -> Favourite? {
        let request = MKLocalSearch.Request()
        request.naturalLanguageQuery = name
        if let region = region(around: locationManager.location) { request.region = region }
        let search = MKLocalSearch(request: request)
        let timeout = SystemRideTimers().schedule(after: .seconds(15)) { search.cancel() }
        defer { timeout.cancel() }
        guard !Task.isCancelled, let item = try? await search.start().mapItems.first, !Task.isCancelled else { return nil }
        let point = coordinate(item)
        return Coordinate(latitude: point.latitude, longitude: point.longitude).map { Favourite(label: item.name ?? name, coordinate: $0) }
    }

    private func cancelResolution() {
        resolutionTimer?.cancel()
        guard let resolution else { return }
        self.resolution = nil
        isResolving = false
        resolution.cancel()
    }

    nonisolated private static func coordinate(_ item: MKMapItem) -> CLLocationCoordinate2D {
        if #available(iOS 26, *) { return item.location.coordinate }
        return item.placemark.coordinate
    }

    private func updateQuery() {
        let trimmed = query.trimmingCharacters(in: .whitespaces)
        errorMessage = nil
        cancelResolution()
        queryTimer?.cancel()
        completer.cancel()
        completer.delegate = nil
        completer.queryFragment = ""
        suggestions = []
        completions = []
        isSearching = false
        hasCompletedSearch = false
        guard trimmed.count >= 2 else { return }
        isSearching = true
        queryTimer = timers.schedule(after: .milliseconds(250)) { [weak self] in self?.submit(trimmed) }
    }

    private func submit(_ trimmed: String) {
        completer = MKLocalSearchCompleter()
        completer.delegate = self
        completer.resultTypes = [.pointOfInterest, .address]
        if let region = Self.region(around: Self.locationManager.location) { completer.region = region }
        queryTimer = timers.schedule(after: .seconds(15)) { [weak self] in
            guard let self, isSearching else { return }
            completer.delegate = nil
            completer.cancel()
            isSearching = false
            errorMessage = Self.message(for: URLError(.timedOut))
        }
        completer.queryFragment = trimmed
    }

    /// Nil for a position that says nothing about where the rider is now.
    static func region(around here: CLLocation?, now: Date = Date()) -> MKCoordinateRegion? {
        guard let here, CLLocationCoordinate2DIsValid(here.coordinate), (0...50_000).contains(here.horizontalAccuracy),
              now.timeIntervalSince(here.timestamp) <= 6 * 3_600 else { return nil }
        return MKCoordinateRegion(center: here.coordinate, latitudinalMeters: 50_000, longitudinalMeters: 50_000)
    }

    /// Nil when the search was only replaced by the next one.
    nonisolated static func message(for error: Error) -> String? {
        if (error as? URLError)?.code == .cancelled { return nil }
        return switch (error as? MKError)?.code {
        case .placemarkNotFound: "Nothing was found. Try another name."
        case .loadingThrottled: "Too many searches in a short time. Wait a minute and try again."
        default: "Search unavailable. Check your connection."
        }
    }

    private func publishResults(from source: ObjectIdentifier) {
        guard source == ObjectIdentifier(completer), !completer.queryFragment.isEmpty else { return }
        queryTimer?.cancel()
        completions = Array(completer.results.prefix(8))
        suggestions = completions.enumerated().map {
            Suggestion(id: $0.offset, title: $0.element.title, subtitle: $0.element.subtitle)
        }
        isSearching = false
        hasCompletedSearch = true
        errorMessage = nil
    }
}

extension PlaceSearch: MKLocalSearchCompleterDelegate {
    nonisolated func completerDidUpdateResults(_ completer: MKLocalSearchCompleter) {
        let source = ObjectIdentifier(completer)
        MainActor.assumeIsolated { publishResults(from: source) }
    }

    nonisolated func completer(_ completer: MKLocalSearchCompleter, didFailWithError error: Error) {
        let source = ObjectIdentifier(completer)
        let message = Self.message(for: error)
        let nothingFound = (error as? MKError)?.code == .placemarkNotFound
        MainActor.assumeIsolated {
            guard source == ObjectIdentifier(self.completer), !self.completer.queryFragment.isEmpty else { return }
            queryTimer?.cancel()
            suggestions = []
            completions = []
            isSearching = false
            hasCompletedSearch = nothingFound
            errorMessage = hasCompletedSearch ? nil : message
        }
    }
}
