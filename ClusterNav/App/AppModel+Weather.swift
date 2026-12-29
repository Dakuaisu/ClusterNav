import RideCore

extension AppModel {
    func refreshWeather() {
        guard weatherAlongRoute, mode == .live, routingIsOnline, weather.isAvailable else { return weather.pause() }
        if isRiding {
            guard !weatherHasArrived, let context = ride, let ridden = provider?.riddenLine else { return weather.pause() }
            let line = ridden.line
            let points = line.ahead(from: ridden.along, metres: line.length)
            let seconds = guidance?.remainingSeconds.map { Double($0) }
                ?? line.seconds * max(line.length - ridden.along, 0) / line.length
            let elevation = context.isFinalLeg ? context.savedRoute.flatMap { routes.elevation($0) } : nil
            let elevationLine = context.isFinalLeg ? context.savedRoute.flatMap { routes.followed($0)?.line } : nil
            weather.update(points: points, seconds: seconds, itinerary: context.itinerary, elevation: elevation,
                           elevationLine: elevationLine, riding: true)
            return
        }
        guard case .preview = stage, let preview = preparedPreview, let selectedRouteID,
              let option = routeOptions.first(where: { $0.id == selectedRouteID }),
              let points = provider?.routeLine(preview.handle, option: selectedRouteID) else { return weather.pause() }
        let context = preview.context
        let elevation = context.isFinalLeg ? context.savedRoute.flatMap { routes.elevation($0) } : nil
        let elevationLine = context.isFinalLeg ? context.savedRoute.flatMap { routes.followed($0)?.line } : nil
        weather.update(points: points, seconds: option.expectedSeconds, itinerary: context.itinerary, elevation: elevation,
                       elevationLine: elevationLine, riding: false)
    }
}
