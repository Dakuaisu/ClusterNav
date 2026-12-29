import Foundation
import Testing
@testable import RideCore

@Suite("Weather along a route")
struct WeatherTests {
    private let departure = Date(timeIntervalSince1970: 1_704_067_200)

    @Test func samplesIncludeEndsMidpointStopsAndArrivalTimes() throws {
        let start = at(0, 0), end = at(0, 10_000)
        let line = try #require(RouteLine(points: [start, end], seconds: 3_600))
        let samples = WeatherSampler.samples(along: line, departing: departure, stops: [at(0, 8_000), at(0, 2_000)])
        #expect(samples.count == 5)
        #expect(samples.first?.coordinate == start && samples.last?.coordinate == end)
        #expect(samples.map { Int($0.arrival.timeIntervalSince(departure).rounded()) } == [0, 720, 1_800, 2_880, 3_600])
        #expect(WeatherSampler.samples(along: line, departing: departure).count == 3)
        #expect(WeatherSampler.samples(along: line, departing: departure, stops: (1...5).map { at(0, Double($0) * 1_000) }).count == 5)
    }

    @Test func savedRouteSamplesItsHighestInteriorPoint() throws {
        let line = try #require(RouteLine(points: [at(0, 0), at(0, 9_000)], seconds: 900))
        let elevation = ElevationProfile(ascent: 200, descent: 100, samples: [0, 100, 200, 50])
        let samples = WeatherSampler.samples(along: line, departing: departure, elevation: elevation)
        #expect(samples.count == 3)
        #expect(abs(samples[1].arrival.timeIntervalSince(departure) - 600) < 0.01)
    }

    @Test func coincidentStopsDoNotRepeatForecastLocations() throws {
        let line = try #require(RouteLine(points: [at(0, 0), at(0, 10_000)], seconds: 3_600))
        let stops = [at(0, 2_000), at(0, 2_000), at(0, 5_000), at(0, 10_000)]
        let samples = WeatherSampler.samples(along: line, departing: departure, stops: stops)
        #expect(samples.count == 4)
        for (index, sample) in samples.enumerated() {
            #expect(samples.dropFirst(index + 1).allSatisfy { sample.coordinate.distance(to: $0.coordinate) > 50 })
        }
    }

    @Test func savedRoutePeakStaysAtTheSamePlaceWithAnApproachOrPartialRide() throws {
        let saved = try #require(RouteLine(points: [at(0, 0), at(0, 9_000)], seconds: 900))
        let elevation = ElevationProfile(ascent: 200, descent: 100, samples: [0, 100, 200, 50])
        let approach = try #require(RouteLine(points: [at(0, -6_000), at(0, 0), at(0, 9_000)], seconds: 1_500))
        let samples = WeatherSampler.samples(along: approach, departing: departure, elevation: elevation, elevationLine: saved)
        #expect(samples[1].coordinate.distance(to: at(0, 6_000)) < 2)
        #expect(abs(samples[1].arrival.timeIntervalSince(departure) - 1_200) < 1)
        let afterPeak = try #require(RouteLine(points: [at(0, 7_000), at(0, 9_000)], seconds: 200))
        let remaining = WeatherSampler.samples(along: afterPeak, departing: departure, elevation: elevation, elevationLine: saved)
        #expect(remaining[1].coordinate.distance(to: at(0, 8_000)) < 2)
    }

    @Test func theRequestRoundsCoordinatesAndAsksForOneTwoDayForecast() throws {
        let samples = [WeatherSample(coordinate: Coordinate(latitude: 12.3456, longitude: -77.5946)!, arrival: departure),
                       WeatherSample(coordinate: Coordinate(latitude: -1.234, longitude: 3.456)!, arrival: departure)]
        let url = try #require(WeatherRequest.url(host: "api.open-meteo.com", samples: samples))
        let components = try #require(URLComponents(url: url, resolvingAgainstBaseURL: false))
        let query = Dictionary(uniqueKeysWithValues: try #require(components.queryItems).map { ($0.name, $0.value ?? "") })
        #expect(components.scheme == "https" && components.path == "/v1/forecast")
        #expect(query["latitude"] == "12.35,-1.23" && query["longitude"] == "-77.59,3.46")
        #expect(query["hourly"] == "temperature_2m,precipitation_probability,precipitation,weather_code,wind_gusts_10m")
        #expect(query["timeformat"] == "unixtime" && query["forecast_days"] == "2" && query["models"] == nil)
        #expect(WeatherRequest.url(host: "https://api.open-meteo.com", samples: samples) == nil)
        #expect(WeatherRequest.url(host: "", samples: samples) == nil)
        #expect(WeatherRequest.url(host: "api.open-meteo.com", samples: []) == nil)
    }

    @Test func fixtureUsesTheClosestHourAndKeepsMissingValuesUnknown() throws {
        let url = try #require(Bundle.module.url(forResource: "weather-forecast", withExtension: "json"))
        let samples = (0..<3).map { WeatherSample(coordinate: at(0, Double($0) * 1_000),
                                                   arrival: departure.addingTimeInterval(Double($0) * 3_600)) }
        let forecasts = try WeatherForecastDecoder.decode(Data(contentsOf: url), for: samples)
        #expect(forecasts.count == 3)
        #expect(forecasts[0].conditions.temperatureCelsius == 20)
        #expect(forecasts[1].conditions.weatherCode == 95 && forecasts[1].conditions.gustsKilometresPerHour == 36)
        #expect(forecasts[2].conditions.rainProbability == nil && forecasts[2].conditions.temperatureCelsius == 10)
        let outside = samples.map { WeatherSample(coordinate: $0.coordinate, arrival: departure.addingTimeInterval(86_400)) }
        #expect(try WeatherForecastDecoder.decode(Data(contentsOf: url), for: outside).isEmpty)
        #expect(throws: WeatherForecastDecoder.Problem.malformed) {
            try WeatherForecastDecoder.decode(Data(contentsOf: url), for: [samples[0]])
        }
    }

    @Test func malformedHourlyArraysAreRejected() {
        let data = Data("{\"hourly\":{\"time\":[1,2],\"temperature_2m\":[20],\"precipitation_probability\":[0,0],\"precipitation\":[0,0],\"weather_code\":[0,0],\"wind_gusts_10m\":[0,0]}}".utf8)
        let sample = WeatherSample(coordinate: at(0, 0), arrival: departure)
        #expect(throws: WeatherForecastDecoder.Problem.malformed) { try WeatherForecastDecoder.decode(data, for: [sample]) }
    }

    @Test func hazardBoundariesAndThunderstormCodes() {
        func weather(_ temperature: Double?, _ probability: Double?, _ rain: Double?, _ gusts: Double?, _ code: Int?) -> WeatherConditions {
            WeatherConditions(temperatureCelsius: temperature, rainProbability: probability, precipitationMillimetres: rain,
                              gustsKilometresPerHour: gusts, weatherCode: code)
        }
        #expect(WeatherHazard.at(weather(14, 59, 0.9, 35, 98), startTemperature: 20).isEmpty)
        #expect(WeatherHazard.at(weather(13.9, 60, 0, 35.1, 95), startTemperature: 20) == [.thunderstorm, .gusts, .rain, .colder])
        #expect(WeatherHazard.at(weather(nil, nil, 1, nil, nil), startTemperature: nil) == [.rain])
        for code in [95, 96, 97, 99] {
            #expect(WeatherHazard.at(weather(nil, nil, nil, nil, code), startTemperature: nil) == [.thunderstorm])
        }
    }
}
