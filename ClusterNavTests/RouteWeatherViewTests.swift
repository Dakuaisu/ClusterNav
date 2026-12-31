import Foundation
import RideCore
import Testing
@testable import ClusterNav

struct RouteWeatherViewTests {
    @Test func forecastDisclosureDoesNotSuggestCurrentConditionsOrCompleteWarnings() {
        #expect(WeatherPresentation.disclaimer.contains("Forecast, not current conditions"))
        #expect(WeatherPresentation.disclaimer.contains("without warnings"))
    }

    @Test func forecastSummariesShowConditionsAndSafetyHazards() {
        let weather = WeatherConditions(temperatureCelsius: 10, rainProbability: 75, precipitationMillimetres: 1.5,
                                        gustsKilometresPerHour: 40, weatherCode: 95)
        let text = WeatherPresentation.summary(weather, startTemperature: 20)
        #expect(text.contains("Thunderstorms") && text.contains("Colder") && text.contains("10°C"))
        #expect(text.contains("75% rain") && text.contains("1.5 mm/h") && text.contains("gusts 40 km/h"))
        #expect(WeatherPresentation.symbol(weather) == "cloud.bolt.rain.fill")
        #expect(WeatherPresentation.source.absoluteString == "https://open-meteo.com/")
        let lines = WeatherPresentation.accessibleLines(time: "12:30", summary: text).components(separatedBy: "\n")
        #expect(lines.contains("1.5 mm/h") && lines.contains("gusts 40 km/h"))
    }

    @Test func missingConditionsAreNotShownAsGoodWeather() {
        let unknown = WeatherConditions(temperatureCelsius: nil, rainProbability: nil, precipitationMillimetres: nil,
                                        gustsKilometresPerHour: nil, weatherCode: nil)
        #expect(WeatherPresentation.summary(unknown, startTemperature: nil) == "Forecast unavailable")
    }
}
