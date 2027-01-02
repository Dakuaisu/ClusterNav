import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
private final class FakeWeatherClient: WeatherClient {
    enum Problem: Error { case unavailable }
    private(set) var requests: [[WeatherSample]] = []
    var conditions = WeatherConditions(temperatureCelsius: 20, rainProbability: 80, precipitationMillimetres: 0,
                                       gustsKilometresPerHour: 10, weatherCode: 0)
    var holdsAnswer = false
    var fails = false
    private var held: (CheckedContinuation<[WeatherForecast], any Error>, [WeatherSample])?

    func forecast(host: String, samples: [WeatherSample]) async throws -> [WeatherForecast] {
        requests.append(samples)
        if fails { throw Problem.unavailable }
        if holdsAnswer {
            return try await withCheckedThrowingContinuation { held = ($0, samples) }
        }
        return samples.map { WeatherForecast(sample: $0, conditions: conditions) }
    }

    func answer() {
        guard let held else { return }
        self.held = nil
        held.0.resume(returning: held.1.map { WeatherForecast(sample: $0, conditions: conditions) })
    }
}

@MainActor
private final class WeatherHarness {
    let timers = ManualRideTimers(clock: ManualClock())
    let client = FakeWeatherClient()
    let connectivity = FakeConnectivity()
    let speech = FakeSpeech()
    let spy = SpyProvider()
    let defaults = UserDefaults(suiteName: "WeatherTests-\(UUID())")!
    let model: AppModel
    let start = Coordinate(latitude: 12.90, longitude: 77.50)!
    let destination = Coordinate(latitude: 12.96, longitude: 77.50)!

    init(host: String? = "api.open-meteo.com") {
        model = AppModel(configuration: AppConfiguration(navigationProvider: .apple, googleAPIKey: nil,
                                                          liveNavigationAuthorized: false, provenStatusProfile: nil,
                                                          weatherHost: host), defaults: defaults, provider: spy,
                         dependencies: .virtual(timers, speech: speech, connectivity: connectivity, weatherClient: client))
        model.locationAuthorization = { .authorizedWhenInUse }
        model.namePlace = { _ in "Hilltown" }
        spy.line = [start, destination]
        spy.riddenLine = (RouteLine(points: spy.line, seconds: 1_200)!, 0)
    }

    func preview() {
        model.propose(destination, label: "Destination")
        model.confirmDestination(label: "Destination", saveAsFavourite: false)
        spy.pendingRoute?(.success(spy.options))
    }

    func settle() async {
        for _ in 0..<50 { await Task.yield() }
    }
}

@MainActor
struct RouteWeatherTests {
    @Test func previewUsesOneRequestAndASmallRerouteUsesTheCache() async throws {
        let h = WeatherHarness()
        #expect(!h.model.weatherAlongRoute)
        h.model.weatherAlongRoute = true
        h.preview()
        await h.settle()
        #expect(h.client.requests.count == 1 && h.client.requests[0].count == 3)
        #expect(h.model.weather.forecasts.count == 3 && h.speech.texts.isEmpty)
        h.model.startNavigation()
        await h.settle()
        #expect(h.client.requests.count == 1)
        h.timers.advance(by: .seconds(3))
        h.spy.riddenLine = (try #require(RouteLine(points: [Coordinate(latitude: 12.9001, longitude: 77.50)!, h.destination], seconds: 1_190)), 0)
        h.model.requestReroute(.manual)
        h.spy.pendingReroute?(.success(()))
        await h.settle()
        #expect(h.client.requests.count == 1 && h.model.weather.forecasts.count == 3)
    }

    @Test func aHazardIsNamedAndSpokenOnceEvenAfterARefresh() async {
        let h = WeatherHarness()
        h.model.weatherAlongRoute = true
        h.preview()
        await h.settle()
        h.model.startNavigation()
        await h.settle()
        #expect(h.speech.texts.filter { $0.contains("Rain near Hilltown") }.count == 1)
        h.speech.finish()
        h.timers.advance(by: RouteWeather.interval)
        await h.settle()
        #expect(h.client.requests.count == 2)
        #expect(h.speech.texts.filter { $0.contains("Rain near Hilltown") }.count == 1)
    }

    @Test func essentialVoiceLeavesTheWeatherOut() async {
        let h = WeatherHarness()
        h.model.voice.style = .essential
        h.model.weatherAlongRoute = true
        h.preview()
        await h.settle()
        h.model.startNavigation()
        await h.settle()
        #expect(!h.model.weather.forecasts.isEmpty && !h.speech.texts.contains { $0.contains("Rain") })
    }

    @Test func aRiderWhoLeftTheRouteHearsTheWeatherOnlyOnceBack() async {
        let h = WeatherHarness()
        var onRoute = false
        h.model.weather.isOnRoute = { onRoute }
        h.model.weatherAlongRoute = true
        h.preview()
        await h.settle()
        h.model.startNavigation()
        await h.settle()
        #expect(!h.speech.texts.contains { $0.contains("Rain") })
        onRoute = true
        h.model.refreshWeather()
        await h.settle()
        #expect(h.speech.texts.filter { $0.contains("Rain near Hilltown") }.count == 1)
    }

    @Test func aMutedRideDoesNotLookUpNamesForSpeech() async {
        let h = WeatherHarness()
        var requests = 0
        h.model.voiceEnabled = false
        h.model.weather.namePlace = { _ in requests += 1; return nil }
        h.model.weatherAlongRoute = true
        h.preview()
        await h.settle()
        h.model.startNavigation()
        await h.settle()
        #expect(!h.model.weather.forecasts.isEmpty && requests == 0)
    }

    @Test func halfARouteUsesHalfItsExpectedTimeWithoutAnETA() async throws {
        let h = WeatherHarness()
        let line = try #require(h.spy.riddenLine?.line)
        h.spy.riddenLine = (line, line.length / 2)
        let step = PlannedStep(points: h.spy.line, instructions: "Arrive")
        let route = PlannedRoute(steps: [step], expectedTravelSeconds: 1_200)
        h.spy.heldRoute = PlannedCandidate(route: route, line: h.spy.line, option: h.spy.options[0])
        h.preview()
        h.model.startNavigation()
        h.model.weatherAlongRoute = true
        h.model.refreshWeather()
        await h.settle()
        let arrival = try #require(h.client.requests.last?.last?.arrival)
        #expect(abs(arrival.timeIntervalSince(h.timers.clock.wallNow) - 600) < 1)
    }

    @Test func aPlaceIsNamedFromItsRoundedPosition() async {
        let h = WeatherHarness()
        var asked: [Coordinate] = []
        h.model.weather.namePlace = { asked.append($0); return "Hilltown" }
        h.spy.line = [Coordinate(latitude: 12.90123, longitude: 77.50456)!, h.destination]
        h.spy.riddenLine = (RouteLine(points: h.spy.line, seconds: 1_200)!, 0)
        h.model.weatherAlongRoute = true
        h.preview()
        await h.settle()
        h.model.startNavigation()
        await h.settle()
        #expect(!asked.isEmpty && asked.allSatisfy { $0 == Coordinate(latitude: 12.9, longitude: 77.5)! })
    }

    @Test func forecastHazardsReachTheCompanionWhenTheRideStarts() async {
        let h = WeatherHarness()
        var events: [CompanionFeed.Event] = []
        h.model.companion.onEvents = { events += $0 }
        h.model.weatherAlongRoute = true
        h.preview()
        await h.settle()
        h.model.startNavigation()
        await h.settle()
        #expect(h.model.companion.state.weather == [.rain] && events.contains(.weather(.rain)))
        h.model.weatherAlongRoute = false
        #expect(h.model.companion.state.weather.isEmpty)
    }

    @Test func offOfflineSimulationAndAnEmptyHostNeverRequestWeather() async {
        let off = WeatherHarness()
        off.preview()
        await off.settle()
        #expect(off.client.requests.isEmpty && off.model.weather.forecasts.isEmpty)

        let offline = WeatherHarness()
        offline.connectivity.set(false)
        offline.model.weatherAlongRoute = true
        offline.preview()
        await offline.settle()
        #expect(offline.client.requests.isEmpty && offline.model.weather.forecasts.isEmpty)
        offline.connectivity.set(true)
        await offline.settle()
        #expect(offline.client.requests.count == 1)

        let simulation = WeatherHarness()
        simulation.model.weatherAlongRoute = true
        simulation.model.setSimulationMode(true)
        simulation.preview()
        simulation.model.startNavigation()
        simulation.timers.advance(by: RouteWeather.interval)
        await simulation.settle()
        #expect(simulation.client.requests.isEmpty && simulation.model.weather.forecasts.isEmpty)

        let noHost = WeatherHarness(host: nil)
        noHost.model.weatherAlongRoute = true
        noHost.preview()
        await noHost.settle()
        #expect(noHost.client.requests.isEmpty && noHost.model.weather.forecasts.isEmpty)
    }

    @Test func stoppingOrSwitchingOffRejectsAnAnswerAlreadyInFlight() async {
        for stop in [true, false] {
            let h = WeatherHarness()
            h.client.holdsAnswer = true
            h.model.weatherAlongRoute = true
            h.preview()
            await h.settle()
            #expect(h.client.requests.count == 1)
            if stop { h.model.stopNavigation() } else { h.model.weatherAlongRoute = false }
            h.client.answer()
            await h.settle()
            #expect(h.model.weather.forecasts.isEmpty && h.speech.texts.isEmpty)
        }
    }

    @Test func theOptInPersistsAndTurningItOffClearsWeather() async {
        let h = WeatherHarness()
        h.model.weatherAlongRoute = true
        h.preview()
        await h.settle()
        #expect(h.defaults.bool(forKey: "weatherAlongRoute") && !h.model.weather.forecasts.isEmpty)
        h.model.weatherAlongRoute = false
        #expect(!h.defaults.bool(forKey: "weatherAlongRoute") && h.model.weather.forecasts.isEmpty)
    }

    @Test func failedForecastIsReportedButNotShownWhenOfflineOrOff() async {
        let h = WeatherHarness()
        h.client.fails = true
        h.model.weatherAlongRoute = true
        h.preview()
        await h.settle()
        #expect(h.client.requests.count == 1 && h.model.weather.isUnavailable && h.model.weather.forecasts.isEmpty)
        h.connectivity.set(false)
        #expect(!h.model.weather.isUnavailable && h.model.weather.forecasts.isEmpty)
        h.connectivity.set(true)
        await h.settle()
        #expect(h.client.requests.count == 2 && h.model.weather.isUnavailable)
        h.model.weatherAlongRoute = false
        #expect(!h.model.weather.isUnavailable)
    }
}
