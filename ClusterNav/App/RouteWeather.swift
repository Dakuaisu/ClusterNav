import Foundation
import Observation
import RideCore

@MainActor
@Observable
final class RouteWeather {
    private struct Cache {
        let samples: [WeatherSample]
        let forecasts: [WeatherForecast]
        let fetchedAt: MonotonicInstant
    }

    private(set) var forecasts: [WeatherForecast] = [] {
        didSet { if forecasts != oldValue { onForecastsChanged?() } }
    }
    private(set) var isLoading = false
    private(set) var isUnavailable = false
    @ObservationIgnored var onRefresh: (() -> Void)?
    @ObservationIgnored var onForecastsChanged: (() -> Void)?
    /// What lies ahead on a route says nothing to a rider who has left it.
    @ObservationIgnored var isOnRoute: () -> Bool = { true }
    @ObservationIgnored var canSpeak: () -> Bool = { true }
    @ObservationIgnored var namePlace: (Coordinate) async -> String? = { _ in nil }
    @ObservationIgnored private let host: String?
    @ObservationIgnored private let client: (any WeatherClient)?
    @ObservationIgnored private let clock: RideClock
    @ObservationIgnored private let timers: RideTimers
    @ObservationIgnored private let voice: VoiceGuide
    @ObservationIgnored private var cache: Cache?
    @ObservationIgnored private var request: Task<Void, Never>?
    @ObservationIgnored private var announcement: Task<Void, Never>?
    @ObservationIgnored private var requestedSamples: [WeatherSample]?
    @ObservationIgnored private var requestID = UUID()
    @ObservationIgnored private var timer: TimerToken?
    @ObservationIgnored private var riding = false
    @ObservationIgnored private var spoken: Set<WeatherHazard> = []

    static let interval: Duration = .seconds(1_200)
    var isAvailable: Bool { host != nil && client != nil }

    init(host: String?, client: (any WeatherClient)?, clock: RideClock, timers: RideTimers, voice: VoiceGuide) {
        self.host = host
        self.client = client
        self.clock = clock
        self.timers = timers
        self.voice = voice
    }

    func update(points: [Coordinate], seconds: Double, itinerary: Itinerary, elevation: ElevationProfile?,
                elevationLine: RouteLine?, riding: Bool) {
        guard let host, let client, points.count >= 2, seconds.isFinite, seconds >= 0 else { return pause() }
        var path = points, extraSeconds = 0.0
        if !itinerary.stops.isEmpty {
            for place in itinerary.stops.dropFirst().map(\.coordinate) + [itinerary.final.coordinate] {
                guard let last = path.last, last.distance(to: place) > 1 else { continue }
                extraSeconds += last.distance(to: place) * 1.3 / (40 / 3.6)
                path.append(place)
            }
        }
        guard let line = RouteLine(points: path, seconds: seconds + extraSeconds) else { return pause() }
        let samples = WeatherSampler.samples(along: line, departing: clock.wallNow,
                                             stops: itinerary.stops.map(\.coordinate), elevation: elevation, elevationLine: elevationLine)
        guard !samples.isEmpty else { return pause() }
        self.riding = riding
        schedule()
        if let cache, clock.now.duration(since: cache.fetchedAt) >= .zero,
           clock.now.duration(since: cache.fetchedAt) < Self.interval, Self.samePlaces(cache.samples, samples) {
            cancelRequest()
            isUnavailable = false
            forecasts = cache.forecasts.compactMap { forecast in
                cache.samples.firstIndex(of: forecast.sample).map { WeatherForecast(sample: samples[$0], conditions: forecast.conditions) }
            }
            announceHazards()
            return
        }
        if let requestedSamples, Self.samePlaces(requestedSamples, samples) { return }
        cancelRequest()
        forecasts = []
        isLoading = true
        isUnavailable = false
        requestedSamples = samples
        let id = requestID
        request = Task { [weak self] in
            let result = try? await client.forecast(host: host, samples: samples)
            guard let self, !Task.isCancelled, requestID == id else { return }
            request = nil
            requestedSamples = nil
            isLoading = false
            guard let result, !result.isEmpty else { isUnavailable = true; return }
            cache = Cache(samples: samples, forecasts: result, fetchedAt: clock.now)
            forecasts = result
            announceHazards()
        }
    }

    func pause() {
        timer?.cancel()
        timer = nil
        riding = false
        cancelRequest()
        forecasts = []
        isUnavailable = false
    }

    func end() {
        pause()
        cache = nil
        spoken = []
    }

    private func schedule() {
        guard riding else { timer?.cancel(); timer = nil; return }
        guard timer == nil else { return }
        timer = timers.schedule(after: Self.interval) { [weak self] in
            guard let self else { return }
            timer = nil
            onRefresh?()
        }
    }

    private func cancelRequest() {
        requestID = UUID()
        request?.cancel()
        request = nil
        announcement?.cancel()
        announcement = nil
        requestedSamples = nil
        isLoading = false
    }

    private static func samePlaces(_ a: [WeatherSample], _ b: [WeatherSample]) -> Bool {
        a.count == b.count && zip(a, b).allSatisfy {
            $0.coordinate.distance(to: $1.coordinate) < 2_000
                && ($0.arrival.timeIntervalSince1970 / 3_600).rounded() == ($1.arrival.timeIntervalSince1970 / 3_600).rounded()
        }
    }

    private func announceHazards() {
        guard riding, canSpeak(), isOnRoute(), announcement == nil, let first = forecasts.first else { return }
        var seen = spoken
        var news: [(WeatherHazard, Coordinate)] = []
        for forecast in forecasts {
            for hazard in WeatherHazard.at(forecast.conditions, startTemperature: first.conditions.temperatureCelsius)
            where seen.insert(hazard).inserted {
                news.append((hazard, forecast.sample.coordinate))
            }
        }
        guard !news.isEmpty else { return }
        let id = requestID
        announcement = Task { [weak self] in
            guard let self, requestID == id else { return }
            defer { if requestID == id { announcement = nil } }
            var names: [Coordinate: String] = [:]
            for (_, coordinate) in news where names[coordinate] == nil {
                guard canSpeak(), isOnRoute() else { return }
                names[coordinate] = await namePlace(WeatherRequest.rounded(coordinate)) ?? ""
                guard !Task.isCancelled, requestID == id, riding else { return }
            }
            let lines = news.map { hazard, coordinate in Self.line(for: hazard, place: names[coordinate] ?? "") }
            guard !Task.isCancelled, requestID == id, riding else { return }
            voice.announce(SpokenLine(lines.map(\.english).joined(separator: " "), lines.map(\.spanish).joined(separator: " ")),
                           aboutRoute: true, importance: .routine, whileRelevant: { [weak self] in
                               self?.requestID == id && self?.riding == true && self?.isOnRoute() == true
                           },
                           didStart: { [weak self] in self?.spoken.formUnion(news.map(\.0)) })
        }
    }

    private static func line(for hazard: WeatherHazard, place: String) -> (english: String, spanish: String) {
        let english: String, spanish: String
        switch hazard {
        case .thunderstorm: (english, spanish) = ("Thunderstorms", "Tormentas")
        case .gusts: (english, spanish) = ("Strong wind gusts", "Ráfagas fuertes de viento")
        case .rain: (english, spanish) = ("Rain", "Lluvia")
        case .colder: (english, spanish) = ("Much colder weather", "Mucho más frío")
        }
        return place.isEmpty ? ("\(english) on the route ahead.", "\(spanish) en la ruta más adelante.")
            : ("\(english) near \(place).", "\(spanish) cerca de \(place).")
    }
}
