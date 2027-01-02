import RideCore
import SwiftUI

enum WeatherPresentation {
    static let source = URL(string: "https://open-meteo.com/")!
    static let disclaimer = "Forecast, not current conditions. A forecast without warnings can still miss changing conditions."

    static func summary(_ conditions: WeatherConditions, startTemperature: Double?) -> String {
        var parts: [String] = []
        let hazards = WeatherHazard.at(conditions, startTemperature: startTemperature)
        if hazards.contains(.thunderstorm) { parts.append("Thunderstorms") }
        if hazards.contains(.colder) { parts.append("Colder") }
        if let value = number(conditions.temperatureCelsius) { parts.append("\(value)°C") }
        if let value = number(conditions.rainProbability) { parts.append("\(value)% rain") }
        if let rain = conditions.precipitationMillimetres, rain.isFinite, rain >= 1 {
            parts.append("\(String(format: "%.1f", rain)) mm/h")
        }
        if hazards.contains(.gusts), let value = number(conditions.gustsKilometresPerHour) { parts.append("gusts \(value) km/h") }
        return parts.isEmpty ? "Forecast unavailable" : parts.joined(separator: " · ")
    }

    static func symbol(_ conditions: WeatherConditions) -> String {
        let hazards = WeatherHazard.at(conditions, startTemperature: nil)
        if hazards.contains(.thunderstorm) { return "cloud.bolt.rain.fill" }
        if hazards.contains(.rain) { return "cloud.rain.fill" }
        if hazards.contains(.gusts) { return "wind" }
        return "cloud.sun.fill"
    }

    static func accessibleLines(time: String, summary: String) -> String {
        ([time] + summary.components(separatedBy: " · ")).joined(separator: "\n")
    }

    private static func number(_ value: Double?) -> Int? {
        value.flatMap { $0.isFinite && abs($0) < 100_000 ? Int($0.rounded()) : nil }
    }
}

struct WeatherForecastChips: View {
    let forecasts: [WeatherForecast]
    let identifier: String

    var body: some View {
        ScrollView(.horizontal) {
            HStack(spacing: 6) {
                ForEach(Array(forecasts.enumerated()), id: \.offset) { index, forecast in
                    WeatherForecastChip(forecast: forecast, startTemperature: forecasts.first?.conditions.temperatureCelsius,
                                        identifier: "\(identifier)-\(index)")
                }
            }
        }
        .accessibilityIdentifier(identifier)
    }
}

struct WeatherForecastChip: View {
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    let forecast: WeatherForecast
    let startTemperature: Double?
    let identifier: String

    var body: some View {
        let time = forecast.sample.arrival.formatted(date: .omitted, time: .shortened)
        let text = WeatherPresentation.summary(forecast.conditions, startTemperature: startTemperature)
        let hazard = !WeatherHazard.at(forecast.conditions, startTemperature: startTemperature).isEmpty
        let tint = hazard ? RideTheme.warning : Color.secondary
        Group {
            if dynamicTypeSize >= .accessibility1 {
                VStack(alignment: .leading, spacing: 4) {
                    Image(systemName: WeatherPresentation.symbol(forecast.conditions)).foregroundStyle(tint)
                    Text(WeatherPresentation.accessibleLines(time: time, summary: text)).fixedSize(horizontal: false, vertical: true)
                }
            } else {
                Label {
                    Text("\(time) · \(text)").fixedSize(horizontal: false, vertical: true)
                } icon: {
                    Image(systemName: WeatherPresentation.symbol(forecast.conditions)).foregroundStyle(tint)
                }
            }
        }
        .font(.subheadline.weight(.semibold))
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .frame(maxWidth: dynamicTypeSize >= .accessibility1 ? 320 : 260, minHeight: 44, alignment: .leading)
        .background(Color.primary.opacity(0.08), in: RoundedRectangle(cornerRadius: 20, style: .continuous))
        .accessibilityElement(children: .combine)
        .accessibilityLabel("Forecast at \(time): \(text)")
        .accessibilityIdentifier(identifier)
    }
}

struct WeatherAttribution: View {
    let identifier: String
    var linksToSource = true

    var body: some View {
        Group {
            if linksToSource {
                Link("Weather data by Open-Meteo.com", destination: WeatherPresentation.source)
                    .tint(RideTheme.cobalt)
            } else {
                Text("Weather data by Open-Meteo.com")
                    .foregroundStyle(.secondary)
            }
        }
        .font(.footnote)
        .accessibilityIdentifier(identifier)
    }
}
