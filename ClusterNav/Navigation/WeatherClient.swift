import Foundation
import RideCore

@MainActor
protocol WeatherClient {
    func forecast(host: String, samples: [WeatherSample]) async throws -> [WeatherForecast]
}

@MainActor
final class OpenMeteoWeatherClient: WeatherClient {
    enum Problem: Error { case invalidRequest, badResponse }
    private let session: URLSession

    init() {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpShouldSetCookies = false
        configuration.httpCookieStorage = nil
        configuration.urlCache = nil
        configuration.allowsConstrainedNetworkAccess = false
        session = URLSession(configuration: configuration)
    }

    func forecast(host: String, samples: [WeatherSample]) async throws -> [WeatherForecast] {
        guard let url = WeatherRequest.url(host: host, samples: samples) else { throw Problem.invalidRequest }
        var request = URLRequest(url: url)
        request.httpShouldHandleCookies = false
        request.setValue("WeatherClient/1.0", forHTTPHeaderField: "User-Agent")
        let (data, response) = try await session.data(for: request)
        guard let response = response as? HTTPURLResponse, (200..<300).contains(response.statusCode) else { throw Problem.badResponse }
        return try WeatherForecastDecoder.decode(data, for: samples)
    }
}
