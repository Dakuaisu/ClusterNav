import Foundation

public enum WeatherRequest {
    /// Two decimals, about a kilometre: enough for a forecast or a place name.
    public static func rounded(_ coordinate: Coordinate) -> Coordinate {
        Coordinate(latitude: (coordinate.latitude * 100).rounded() / 100,
                   longitude: (coordinate.longitude * 100).rounded() / 100) ?? coordinate
    }

    /// A single request for all places; only rounded coordinates leave the phone.
    public static func url(host: String, samples: [WeatherSample]) -> URL? {
        guard !samples.isEmpty,
              host.wholeMatch(of: /(?:[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?\.)+[A-Za-z]{2,}/) != nil else { return nil }
        let locale = Locale(identifier: "en_US_POSIX")
        func rounded(_ value: Double) -> String { String(format: "%.2f", locale: locale, value) }
        var components = URLComponents()
        components.scheme = "https"
        components.host = host
        components.path = "/v1/forecast"
        components.queryItems = [
            URLQueryItem(name: "latitude", value: samples.map { rounded($0.coordinate.latitude) }.joined(separator: ",")),
            URLQueryItem(name: "longitude", value: samples.map { rounded($0.coordinate.longitude) }.joined(separator: ",")),
            URLQueryItem(name: "hourly", value: "temperature_2m,precipitation_probability,precipitation,weather_code,wind_gusts_10m"),
            URLQueryItem(name: "timeformat", value: "unixtime"),
            URLQueryItem(name: "forecast_days", value: "2"),
        ]
        return components.url
    }
}
