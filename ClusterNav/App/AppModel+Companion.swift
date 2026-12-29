import RideCore

extension AppModel {
    func updateCompanion() {
        let scope = companionScope
        let session = isRiding ? scope.session : nil
        var hazards: [WeatherHazard] = []
        if isRiding, weatherAlongRoute, let first = weather.forecasts.first {
            for forecast in weather.forecasts {
                for hazard in WeatherHazard.at(forecast.conditions, startTemperature: first.conditions.temperatureCelsius)
                where !hazards.contains(hazard) { hazards.append(hazard) }
            }
        }
        companion.update(session: session, generation: scope.generation, snapshot: guidance, at: clock.now,
                         eligible: isRiding && health.directionEligible, bend: bend,
                         calls: group.companionCalls, weather: hazards)
    }
}
