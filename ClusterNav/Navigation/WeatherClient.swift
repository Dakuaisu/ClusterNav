import Foundation
import RideCore

@MainActor
protocol WeatherClient {
    func forecast(host: String, samples: [WeatherSample]) async throws -> [WeatherForecast]
}

@MainActor
final class OpenMeteoWeatherClient: WeatherClient {
    enum Problem: Error { case invalidRequest, badResponse, throttled }
    private let configuration: URLSessionConfiguration

    init() {
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpShouldSetCookies = false
        configuration.httpCookieStorage = nil
        configuration.urlCache = nil
        configuration.allowsConstrainedNetworkAccess = false
        configuration.timeoutIntervalForRequest = 10
        configuration.timeoutIntervalForResource = 20
        self.configuration = configuration
    }

    func forecast(host: String, samples: [WeatherSample]) async throws -> [WeatherForecast] {
        guard let url = WeatherRequest.url(host: host, samples: samples) else { throw Problem.invalidRequest }
        var request = URLRequest(url: url)
        request.httpShouldHandleCookies = false
        request.setValue("WeatherClient/1.0", forHTTPHeaderField: "User-Agent")
        let (data, status) = try await BoundedResponse.read(request, configuration: configuration, limit: 2_000_000)
        if status == 429 { throw Problem.throttled }
        guard (200..<300).contains(status) else { throw Problem.badResponse }
        return try WeatherForecastDecoder.decode(data, for: samples)
    }
}
