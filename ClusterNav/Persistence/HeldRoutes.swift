import Foundation
import RideCore

/// Apple's routes for the ride under way: the one being ridden and the legs after it, so
/// that losing signal, or the app, doesn't lose the way. Temporary by design (Apple Maps
/// terms, Att. 6 §2.5): deleted when the ride ends, and never offered as saved routes.
@MainActor
final class HeldRoutes {
    struct Leg: Codable {
        let from: Coordinate
        let to: Coordinate
        let preferences: RoutePreferences
        let route: PlannedCandidate
    }

    private struct Record: Codable {
        let ride: RideID
        var savedAt: Date
        var target: Coordinate?
        var active: PlannedCandidate?
        var legs: [Leg] = []
        var blocked: [BlockedRoad]?
    }

    static let lifetime: TimeInterval = 24 * 3_600

    private var record: Record?
    private let file: RecordFile<Record>
    private let writes = DispatchQueue(label: "com.n250ride.held-routes", qos: .utility)

    init(directory: URL, now: Date) {
        file = RecordFile(directory: directory, name: "held-routes.json", schemaVersion: 1, maxBytes: 16_000_000)
        read(now: now)
    }

    /// Reads the routes after all, if they couldn't be opened before.
    func reopen(now: Date) { if file.isUnavailable, record == nil { read(now: now) } }

    private func read(now: Date) {
        guard FileManager.default.fileExists(atPath: file.url.path) else { return }
        record = (try? file.load()) ?? nil
        guard !file.isUnavailable else { return }
        if record == nil { try? file.delete() }
        // The clock may have been set back a little since.
        if record.map({ !(-300..<Self.lifetime).contains(now.timeIntervalSince($0.savedAt)) }) ?? true { clear() }
    }

    private func open(_ ride: RideID) {
        if record?.ride != ride { record = Record(ride: ride, savedAt: Date()) }
    }

    func setActive(_ route: PlannedCandidate?, to target: Coordinate, ride: RideID) {
        open(ride)
        record?.active = route
        record?.target = target
    }

    func setBlocked(_ roads: [BlockedRoad], ride: RideID) {
        guard record?.ride == ride else { return }
        record?.blocked = roads
    }

    func blocked(ride: RideID) -> [BlockedRoad] {
        record.flatMap { $0.ride == ride ? $0.blocked : nil } ?? []
    }

    func add(_ leg: Leg, ride: RideID) {
        open(ride)
        record?.legs.removeAll { $0.from == leg.from && $0.to == leg.to }
        record?.legs.append(leg)
    }

    func active(to target: Coordinate, ride: RideID) -> PlannedCandidate? {
        record.flatMap { $0.ride == ride && $0.target == target ? $0.active : nil }
    }

    func leg(from: Coordinate, to: Coordinate, preferences: RoutePreferences, ride: RideID) -> PlannedCandidate? {
        guard let record, record.ride == ride else { return nil }
        return record.legs.first { $0.from == from && $0.to == to && $0.preferences == preferences }?.route
    }

    /// Off the main thread: a long ride's routes are megabytes.
    func save(now: Date) {
        guard record != nil else { return }
        record?.savedAt = now
        // What an earlier ride left behind has no use any more.
        if file.blocked != nil { try? file.delete() }
        guard let record, let save = try? file.backgroundSave() else { return }
        writes.async { try? save(record) }
    }

    /// Only the copy on disk; the ride itself goes on.
    func deleteFile() {
        let url = file.url
        writes.async { try? FileManager.default.removeItem(at: url) }
    }

    func clear() {
        record = nil
        deleteFile()
    }

    func settle() { writes.sync {} }
}
