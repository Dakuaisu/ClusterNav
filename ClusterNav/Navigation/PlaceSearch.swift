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
    private(set) var isResolving = false
    private(set) var errorMessage: String?

    @ObservationIgnored let completer = MKLocalSearchCompleter()
    @ObservationIgnored private var completions: [MKLocalSearchCompletion] = []
    @ObservationIgnored private let locationManager = CLLocationManager()
    @ObservationIgnored private var resolution: (id: UUID, cancel: () -> Void)?

    override init() {
        super.init()
        completer.delegate = self
        completer.resultTypes = [.pointOfInterest, .address]
    }

    func clear() {
        query = ""
    }

    /// Resolves a suggestion to a named coordinate.
    func resolve(_ suggestion: Suggestion, whenFound: @escaping @MainActor (Coordinate, String) -> Void) {
        guard let index = Self.index(of: suggestion, in: completions.map { ($0.title, $0.subtitle) }) else { return }
        let search = MKLocalSearch(request: MKLocalSearch.Request(completion: completions[index]))
        resolve(title: suggestion.title, start: { reply in
            search.start { response, _ in
                // MapKit guarantees this callback on the main queue.
                MainActor.assumeIsolated { reply(response?.mapItems.first) }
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
        cancelResolution()
        let id = UUID()
        resolution = (id, cancel)
        isResolving = true
        errorMessage = nil
        start { [weak self] item in
            guard let self, self.resolution?.id == id else { return }
            self.resolution = nil
            self.isResolving = false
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
        if let region = region(around: CLLocationManager().location) { request.region = region }
        guard let item = try? await MKLocalSearch(request: request).start().mapItems.first else { return nil }
        let point = coordinate(item)
        return Coordinate(latitude: point.latitude, longitude: point.longitude).map { Favourite(label: item.name ?? name, coordinate: $0) }
    }

    private func cancelResolution() {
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
        guard trimmed.count >= 2 else {
            completer.cancel()
            // The completer stays silent when it is given the same text again.
            completer.queryFragment = ""
            suggestions = []
            completions = []
            return
        }
        if let region = Self.region(around: locationManager.location) { completer.region = region }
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

    private func publishResults() {
        guard !completer.queryFragment.isEmpty else { return }
        completions = Array(completer.results.prefix(8))
        suggestions = completions.enumerated().map {
            Suggestion(id: $0.offset, title: $0.element.title, subtitle: $0.element.subtitle)
        }
    }
}

extension PlaceSearch: MKLocalSearchCompleterDelegate {
    nonisolated func completerDidUpdateResults(_ completer: MKLocalSearchCompleter) {
        MainActor.assumeIsolated { publishResults() }
    }

    nonisolated func completer(_ completer: MKLocalSearchCompleter, didFailWithError error: Error) {
        let message = Self.message(for: error)
        MainActor.assumeIsolated {
            // MapKit calls it a failure when the text is cleared.
            guard !self.completer.queryFragment.isEmpty, let message else { return }
            suggestions = []
            completions = []
            errorMessage = message
        }
    }
}
