public struct MotorcycleCosting: Sendable, Equatable {
    public let useCurvature: Double
    public let useHighways: Double
    public let useTracks: Double?
    public let useTrails: Double?

    public init(preferences: RoutePreferences) {
        switch preferences.curviness {
        case .fast: (useCurvature, useHighways) = (0.5, preferences.avoidHighways ? 0 : 0.5)
        case .flowing: (useCurvature, useHighways) = (0.75, preferences.avoidHighways ? 0 : 0.3)
        case .twisty: (useCurvature, useHighways) = (1.0, preferences.avoidHighways ? 0 : 0.1)
        }
        useTracks = preferences.prefersPaved ? 0 : nil
        useTrails = preferences.prefersPaved ? 0 : nil
    }
}
