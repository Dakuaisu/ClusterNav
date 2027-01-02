import Foundation

/// Totals for already-merged History entries; never loads a recorded track.
struct HistoryMetrics {
    enum Period: CaseIterable {
        case recent, allTime

        var title: String { self == .recent ? "Last 30 days" : "All time" }
    }

    let rideCount: Int
    let distanceMetres: Double?
    let durationSeconds: TimeInterval?
    let missingDistanceCount: Int
    let missingTimeCount: Int
    let elapsedTimeCount: Int
    let incompleteTrackCount: Int
    let longestMetres: Double?
    let highestMetres: Double?

    init(entries: [RideHistoryEntry], period: Period = .recent, archive: RideHistoryStore.Archive = .init(),
         now: Date = Date(), calendar: Calendar = .current) {
        let today = calendar.startOfDay(for: now)
        let firstDay = calendar.date(byAdding: .day, value: -29, to: today) ?? today
        let archived = Set(archive.ids)
        let rides = entries.filter {
            $0.startedAt <= now && (period == .recent ? $0.startedAt >= firstDay : !archived.contains($0.id))
        }
        let older = period == .allTime ? archive : .init()
        let archivedCount = max(0, older.rides)
        var longest = archivedCount > 0 ? Self.valid(older.longestMetres) ?? 0 : 0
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
                longest = max(longest, metres)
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

        rideCount = rides.count + min(archivedCount, Int.max - rides.count)
        distanceMetres = Self.total(distance, count: distances, archived: archivedCount > 0 ? older.metres : nil)
        durationSeconds = Self.total(duration, count: durations, archived: archivedCount > 0 ? older.seconds : nil)
        longestMetres = longest > 0 ? longest : nil
        // Tracks outlive summaries, so an archived ride may still have one.
        highestMetres = entries.filter { $0.startedAt <= now && (period == .allTime || $0.startedAt >= firstDay) }
            .compactMap { $0.track?.highestMetres }.max()
        missingDistanceCount = missingDistances
        missingTimeCount = missingTimes
        elapsedTimeCount = elapsedTimes
        incompleteTrackCount = incompleteTracks
    }

    private static func total(_ recent: Double, count: Int, archived: Double?) -> Double? {
        if let archived = valid(archived), let combined = valid(recent + archived) { return combined }
        return count > 0 ? recent : nil
    }

    private static func valid(_ value: Double?) -> Double? {
        guard let value, value.isFinite, value >= 0, value < Double(Int.max) else { return nil }
        return value
    }
}
