import RideCore
import SwiftUI
import UIKit
import XCTest
@testable import ClusterNav

final class WeatherRenderingTests: XCTestCase {
    @MainActor
    func testForecastChipsRenderAtAccessibilityTextSize() async throws {
        let sample = WeatherSample(coordinate: Coordinate(latitude: 12.9, longitude: 77.5)!, arrival: Date(timeIntervalSince1970: 1_704_067_200))
        let weather = WeatherConditions(temperatureCelsius: 10, rainProbability: 75, precipitationMillimetres: 1.5,
                                        gustsKilometresPerHour: 40, weatherCode: 95)
        let forecast = WeatherForecast(sample: sample, conditions: weather)
        let content = VStack(alignment: .leading, spacing: 8) {
            Label("Weather along the route", systemImage: "cloud.sun.fill").font(.headline)
            WeatherForecastChip(forecast: forecast, startTemperature: 20, identifier: "weatherRide-0")
            WeatherAttribution(identifier: "weatherRideAttribution")
        }
        .padding(14)
        .frame(width: 360, alignment: .leading)
        .background(Color.black)
        .environment(\.colorScheme, .dark)
        .environment(\.dynamicTypeSize, .accessibility3)
        let renderer = ImageRenderer(content: content)
        renderer.scale = 2
        let image = try XCTUnwrap(renderer.uiImage)
        XCTAssertGreaterThan(image.size.height, 44)
        let rendered = await Task.detached { image.pngData() }.value
        let png = try XCTUnwrap(rendered)
        let decoded = try XCTUnwrap(UIImage(data: png))
        XCTAssertGreaterThan(decoded.size.width, 300)
        XCTAssertGreaterThan(decoded.size.height, 44)
        let attachment = XCTAttachment(image: decoded)
        attachment.name = "weather-accessibility-text"
        attachment.lifetime = .keepAlways
        add(attachment)
    }
}
