import Foundation

public struct WeatherConditions: Sendable, Equatable {
    public var temperatureCelsius: Double?
    public var rainProbability: Double?
    public var precipitationMillimetres: Double?
    public var gustsKilometresPerHour: Double?
    public var weatherCode: Int?

    public init(temperatureCelsius: Double?, rainProbability: Double?, precipitationMillimetres: Double?,
                gustsKilometresPerHour: Double?, weatherCode: Int?) {
        self.temperatureCelsius = temperatureCelsius
        self.rainProbability = rainProbability
        self.precipitationMillimetres = precipitationMillimetres
        self.gustsKilometresPerHour = gustsKilometresPerHour
        self.weatherCode = weatherCode
    }
}

public struct WeatherForecast: Sendable, Equatable {
    public let sample: WeatherSample
    public let conditions: WeatherConditions

    public init(sample: WeatherSample, conditions: WeatherConditions) {
        self.sample = sample
        self.conditions = conditions
    }
}

public enum WeatherHazard: String, Sendable, Hashable {
    case thunderstorm, gusts, rain, colder

    /// A high probability or at least 1 mm of rain in the hour is worth a warning.
    public static func at(_ weather: WeatherConditions, startTemperature: Double?) -> [WeatherHazard] {
        var hazards: [WeatherHazard] = []
        if let code = weather.weatherCode, [95, 96, 97, 99].contains(code) { hazards.append(.thunderstorm) }
        if let gusts = weather.gustsKilometresPerHour, gusts > 35 { hazards.append(.gusts) }
        if (weather.rainProbability ?? 0) >= 60 || (weather.precipitationMillimetres ?? 0) >= 1 { hazards.append(.rain) }
        if let startTemperature, let temperature = weather.temperatureCelsius, startTemperature - temperature > 6 {
            hazards.append(.colder)
        }
        return hazards
    }
}

public enum WeatherForecastDecoder {
    public enum Problem: Error, Sendable, Equatable { case malformed }

    private struct Location: Decodable {
        struct Hourly: Decodable {
            let time: [Double]
            let temperature_2m: [Double?]
            let precipitation_probability: [Double?]
            let precipitation: [Double?]
            let weather_code: [Int?]
            let wind_gusts_10m: [Double?]
        }
        let hourly: Hourly
    }

    /// Values outside the returned time window are omitted, not treated as the last forecast.
    public static func decode(_ data: Data, for samples: [WeatherSample]) throws -> [WeatherForecast] {
        let decoder = JSONDecoder()
        let locations: [Location]
        if let many = try? decoder.decode([Location].self, from: data) {
            locations = many
        } else if let one = try? decoder.decode(Location.self, from: data) {
            locations = [one]
        } else {
            throw Problem.malformed
        }
        guard locations.count == samples.count else { throw Problem.malformed }
        var forecasts: [WeatherForecast] = []
        for (location, sample) in zip(locations, samples) {
            let hourly = location.hourly, count = hourly.time.count
            guard count > 0, hourly.temperature_2m.count == count, hourly.precipitation_probability.count == count,
                  hourly.precipitation.count == count, hourly.weather_code.count == count, hourly.wind_gusts_10m.count == count,
                  hourly.time.allSatisfy(\.isFinite), zip(hourly.time, hourly.time.dropFirst()).allSatisfy({ $0 < $1 }),
                  hourly.temperature_2m.allSatisfy({ $0.map { $0.isFinite && (-100...70).contains($0) } ?? true }),
                  hourly.precipitation_probability.allSatisfy({ $0.map { $0.isFinite && (0...100).contains($0) } ?? true }),
                  hourly.precipitation.allSatisfy({ $0.map { $0.isFinite && $0 >= 0 } ?? true }),
                  hourly.wind_gusts_10m.allSatisfy({ $0.map { $0.isFinite && $0 >= 0 } ?? true }),
                  hourly.weather_code.allSatisfy({ $0.map { (0...99).contains($0) } ?? true }) else { throw Problem.malformed }
            let arrival = sample.arrival.timeIntervalSince1970
            guard arrival.isFinite, let first = hourly.time.first, let last = hourly.time.last,
                  (first - 1_800...last + 1_800).contains(arrival),
                  let index = hourly.time.indices.min(by: { abs(hourly.time[$0] - arrival) < abs(hourly.time[$1] - arrival) }) else { continue }
            forecasts.append(WeatherForecast(sample: sample, conditions: WeatherConditions(
                temperatureCelsius: hourly.temperature_2m[index], rainProbability: hourly.precipitation_probability[index],
                precipitationMillimetres: hourly.precipitation[index], gustsKilometresPerHour: hourly.wind_gusts_10m[index],
                weatherCode: hourly.weather_code[index])))
        }
        return forecasts
    }
}
