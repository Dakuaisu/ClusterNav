import Foundation
import RideCore

/// The routes for the ride under way: the one being ridden and the legs after it, so
/// that losing signal, or the app, doesn't lose the way. Temporary by design, which Apple's
/// terms ask for its own (Apple Maps terms, Att. 6 §2.5; see `isAppleDerived`): deleted when
/// the ride ends, and never offered as saved routes. Routes found on the phone share that life.
@MainActor
final class HeldRoutes {
    struct Leg: Codable {
        let from: Coordinate
        let to: Coordinate
        let preferences: RoutePreferences
        let route: PlannedCandidate
        /// Nil in files from older versions.
        var madeAt: Date?
    }

    private struct Record: Codable {
        let ride: RideID
        var savedAt: Date
        var target: Coordinate?
        var active: PlannedCandidate?
        /// Saving again doesn't make a route any newer. Nil in files from older versions.
        var activeMadeAt: Date?
        var legs: [Leg] = []
        var blocked: [BlockedRoad]?
    }

    static let lifetime: TimeInterval = 24 * 3_600

    private var record: Record?
    private var hasRead = false
    private let file: RecordFile<Record>
    private let clock: RideClock
    private let writes = DispatchQueue(label: "com.n250ride.held-routes", qos: .utility)

    init(directory: URL, clock: RideClock) {
        self.clock = clock
        file = RecordFile(directory: directory, name: "held-routes.json", schemaVersion: 1, maxBytes: 16_000_000)
    }

    /// Reads the routes after all, if they couldn't be opened before.
    func reopen() { if !hasRead || file.isUnavailable && record == nil { read() } }

    private func readIfNeeded() { if !hasRead { read() } }

    private func read() {
        hasRead = true
        guard FileManager.default.fileExists(atPath: file.url.path) else { return }
        record = (try? file.load()) ?? nil
        guard !file.isUnavailable else { return }
        if record == nil { try? file.delete() }
        if record.map({ !isCurrent($0.savedAt) }) ?? true { return clear() }
        if let savedAt = record?.savedAt {
            if record?.activeMadeAt == nil { record?.activeMadeAt = savedAt }
            for index in record?.legs.indices ?? 0..<0 where record?.legs[index].madeAt == nil { record?.legs[index].madeAt = savedAt }
        }
    }

    /// The clock may have been set back a little since.
    private func isCurrent(_ date: Date) -> Bool { (-300..<Self.lifetime).contains(clock.wallNow.timeIntervalSince(date)) }

    private func open(_ ride: RideID) {
        readIfNeeded()
        if record?.ride != ride { record = Record(ride: ride, savedAt: clock.wallNow) }
    }

    func setActive(_ route: PlannedCandidate?, to target: Coordinate, ride: RideID) {
        open(ride)
        if record?.active?.line != route?.line || record?.activeMadeAt == nil {
            let leg = record?.legs.first { $0.route.line == route?.line }
            record?.activeMadeAt = leg?.madeAt ?? clock.wallNow
        }
        record?.active = route
        record?.target = target
    }

    func setBlocked(_ roads: [BlockedRoad], ride: RideID) {
        readIfNeeded()
        guard record?.ride == ride else { return }
        record?.blocked = roads
    }

    func blocked(ride: RideID) -> [BlockedRoad] {
        readIfNeeded()
        return record.flatMap { $0.ride == ride ? $0.blocked : nil } ?? []
    }

    func add(_ leg: Leg, ride: RideID) {
        open(ride)
        var leg = leg
        leg.madeAt = clock.wallNow
        record?.legs.removeAll { $0.from == leg.from && $0.to == leg.to }
        record?.legs.append(leg)
    }

    func keepLegs(among places: [Coordinate], ride: RideID) {
        readIfNeeded()
        guard record?.ride == ride else { return }
        record?.legs.removeAll { !places.contains($0.from) || !places.contains($0.to) }
    }

    func active(to target: Coordinate, ride: RideID) -> PlannedCandidate? {
        readIfNeeded()
        return record.flatMap { $0.ride == ride && $0.target == target && isCurrent($0.activeMadeAt ?? $0.savedAt) ? $0.active : nil }
    }

    func leg(from: Coordinate, to: Coordinate, preferences: RoutePreferences, ride: RideID) -> PlannedCandidate? {
        readIfNeeded()
        guard let record, record.ride == ride else { return nil }
        return record.legs.first {
            $0.from == from && $0.to == to && $0.preferences == preferences && isCurrent($0.madeAt ?? record.savedAt)
        }?.route
    }

    /// Off the main thread: a long ride's routes are megabytes.
    func save() {
        readIfNeeded()
        guard record != nil else { return }
        record?.savedAt = clock.wallNow
        // What an earlier ride left behind has no use any more.
        if file.blocked != nil { try? file.delete() }
        guard let record, let save = try? file.backgroundSave() else { return }
        writes.async { try? save(record) }
    }

    /// Only the copy on disk; the ride itself goes on.
    func deleteFile() {
        readIfNeeded()
        let url = file.url
        writes.async { try? FileManager.default.removeItem(at: url) }
    }

    func clear() {
        hasRead = true
        record = nil
        deleteFile()
    }

    func settle() { writes.sync {} }
}
