import RideCore
import Testing
@testable import ClusterNav

@MainActor
private final class CompanionWeatherClient: WeatherClient {
    func forecast(host: String, samples: [WeatherSample]) async throws -> [WeatherForecast] {
        let conditions = WeatherConditions(temperatureCelsius: 20, rainProbability: 80, precipitationMillimetres: 0,
                                           gustsKilometresPerHour: 10, weatherCode: 0)
        return samples.map { WeatherForecast(sample: $0, conditions: conditions) }
    }
}

@MainActor
struct RouteWeatherCompanionTests {
    @Test func forecastChangesNotifyOnceAndClearingNotifiesAgain() async {
        let timers = ManualRideTimers(clock: ManualClock())
        let weather = RouteWeather(host: "weather.test", client: CompanionWeatherClient(), clock: timers.clock,
                                   timers: timers, voice: VoiceGuide(speech: FakeSpeech(), audio: FakeAudio()))
        let start = Coordinate(latitude: 12.90, longitude: 77.50)!
        let end = Coordinate(latitude: 12.96, longitude: 77.50)!
        let itinerary = Itinerary(final: RideDestination(coordinate: end, label: "Destination", provenance: .manual))
        var changes: [[WeatherForecast]] = []
        weather.onForecastsChanged = { changes.append(weather.forecasts) }

        weather.update(points: [start, end], seconds: 600, itinerary: itinerary, elevation: nil, elevationLine: nil, riding: false)
        for _ in 0..<50 { await Task.yield() }
        #expect(changes.count == 1 && !weather.forecasts.isEmpty)
        weather.update(points: [start, end], seconds: 600, itinerary: itinerary, elevation: nil, elevationLine: nil, riding: false)
        #expect(changes.count == 1)
        weather.pause()
        weather.pause()
        #expect(changes.count == 2 && changes.last?.isEmpty == true)
    }
}
