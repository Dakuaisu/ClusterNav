import RideCore

extension AppModel {
    func updateCompanion() {
        let scope = companionScope
        let crash = crashWatch.companionAlert
        let session = isRiding ? scope.session : (freeRide.map { SessionID($0.id.raw) } ?? crash.map { SessionID($0.id) })
        let generation = isRiding ? scope.generation : RouteGeneration(0)
        var hazards: [WeatherHazard] = []
        if isRiding, weatherAlongRoute, let first = weather.forecasts.first {
            for forecast in weather.forecasts {
                for hazard in WeatherHazard.at(forecast.conditions, startTemperature: first.conditions.temperatureCelsius)
                where !hazards.contains(hazard) { hazards.append(hazard) }
            }
        }
        companion.update(session: session, generation: generation, snapshot: isRiding ? guidance : nil, at: clock.now,
                         eligible: isRiding && health.directionEligible, bend: bend,
                         calls: group.companionCalls, weather: hazards, crash: crash)
    }
}
