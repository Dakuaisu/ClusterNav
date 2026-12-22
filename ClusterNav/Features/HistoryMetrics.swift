import Foundation

/// Totals for already-merged History entries; never loads a recorded track.
struct HistoryMetrics {
    let rideCount: Int
    let distanceMetres: Double?
    let durationSeconds: TimeInterval?
    let missingDistanceCount: Int
    let missingTimeCount: Int
    let elapsedTimeCount: Int
    let incompleteTrackCount: Int

    init(entries: [RideHistoryEntry], now: Date = Date(), calendar: Calendar = .current) {
        let today = calendar.startOfDay(for: now)
        let firstDay = calendar.date(byAdding: .day, value: -29, to: today) ?? today
        let rides = entries.filter { $0.startedAt >= firstDay && $0.startedAt <= now }
        var distance = 0.0, duration = 0.0
        var distances = 0, durations = 0, missingDistances = 0, missingTimes = 0
        var elapsedTimes = 0, incompleteTracks = 0

        for ride in rides {
            if let track = ride.track, !track.complete || track.endedAt == nil {
                incompleteTracks += 1
            }

            let metres = Self.valid(ride.track?.distanceMetres) ?? Self.valid(ride.summary?.estimatedMetres)
            if let metres, distance + metres < Double(Int.max) {
                distance += metres
                distances += 1
            } else {
                missingDistances += 1
            }

            let active = Self.valid(ride.summary?.activeSeconds)
            let elapsed = ride.track.flatMap { track in
                track.endedAt.flatMap { Self.valid($0.timeIntervalSince(track.startedAt)) }
            }
            if let seconds = active ?? elapsed, duration + seconds < Double(Int.max) {
                duration += seconds
                durations += 1
                if active == nil { elapsedTimes += 1 }
            } else {
                missingTimes += 1
            }
        }

        rideCount = rides.count
        distanceMetres = distances == 0 ? nil : distance
        durationSeconds = durations == 0 ? nil : duration
        missingDistanceCount = missingDistances
        missingTimeCount = missingTimes
        elapsedTimeCount = elapsedTimes
        incompleteTrackCount = incompleteTracks
    }

    private static func valid(_ value: Double?) -> Double? {
        guard let value, value.isFinite, value >= 0, value < Double(Int.max) else { return nil }
        return value
    }
}
