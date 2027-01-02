import Foundation
import Observation
import RideCore

struct SavedRoute: Codable, Identifiable, Equatable, Sendable {
    let id: UUID
    var name: String
    let distanceMetres: Double
    let longestGapMetres: Double
    let recordedSeconds: Double?
    let importedAt: Date
    /// See `GPXFile.gaps`; nil for routes imported before gaps were kept.
    var gaps: [Int]?
    /// Nil when the file had no heights, or was imported before they were kept.
    var elevation: ElevationProfile?
    /// First and last point; nil in older records.
    var ends: [Coordinate]?
    /// Pins from the file; nil in older records.
    var waypoints: [RouteWaypoint]?
    /// Something is left to share without its ends; nil in older records.
    var hasMiddle: Bool?
    var generated: Bool? = nil

    var canShareWithoutEnds: Bool { hasMiddle ?? (distanceMetres >= 2_500) }
}

/// Routes imported from GPX files: a small index, and one file per line so listing them
/// never reads the lines.
@MainActor
@Observable
final class RouteLibrary {
    static let maxRoutes = 30
    private var hasRoom: Bool { routes.filter { $0.generated != true }.count < Self.maxRoutes }
    private static let full = "You already have \(maxRoutes) saved routes. Remove one first."

    /// Newest first.
    private(set) var routes: [SavedRoute] = []
    private(set) var problem: String?
    /// The stored list couldn't be read and is kept untouched until discarded.
    private(set) var isBlocked = false
    /// Nothing is wrong with what merely couldn't be opened.
    var isDiscardable: Bool { isBlocked && !index.isUnavailable }
    @ObservationIgnored private let directory: URL
    @ObservationIgnored private let index: RecordFile<[SavedRoute]>
    @ObservationIgnored private var cached: (id: UUID, line: RouteLine)?

    init(directory: URL) {
        self.directory = directory.appendingPathComponent("routes", isDirectory: true)
        index = RecordFile(directory: self.directory, name: "index.json", schemaVersion: 1, maxBytes: 2_000_000)
        open()
    }

    /// Reads the stored list after all, if it couldn't be opened before.
    func reopen() { if index.isUnavailable { open() } }

    private func open() {
        do {
            routes = try index.load() ?? []
            (isBlocked, problem) = (false, nil)
            removeForgottenLines()
        } catch {
            isBlocked = true
            problem = index.isUnavailable ? "Saved routes can't be opened right now. \(StoreError.triedAgain)"
                : "Saved routes can't be read. Discard them to save new ones."
        }
    }

    func discardStored() {
        do {
            if FileManager.default.fileExists(atPath: directory.path) { try FileManager.default.removeItem(at: directory) }
            try index.delete()
            (routes, cached) = ([], nil)
            (isBlocked, problem) = (false, nil)
        } catch {
            problem = "Couldn't remove the saved routes."
        }
    }

    /// Nil on success, otherwise why not.
    func add(_ file: GPXFile, fallbackName: String, now: Date) -> String? {
        store(file, fallbackName: fallbackName, now: now, generated: nil, replacingGenerated: false).problem
    }

    func addGenerated(_ file: GPXFile, keep: Bool, now: Date) -> (id: UUID?, problem: String?) {
        store(file, fallbackName: "Round trip", now: now, generated: keep ? nil : true, replacingGenerated: true)
    }

    @discardableResult
    func keepGenerated(_ id: UUID) -> Bool {
        guard let i = routes.firstIndex(where: { $0.id == id && $0.generated == true }) else { return false }
        guard hasRoom else { problem = Self.full; return false }
        var changed = routes
        changed[i].generated = nil
        return replace(with: changed)
    }

    private func store(_ file: GPXFile, fallbackName: String, now: Date, generated: Bool?,
                       replacingGenerated: Bool) -> (id: UUID?, problem: String?) {
        if isBlocked { return (nil, problem ?? "Couldn't save the route on this phone.") }
        let replaced = replacingGenerated ? routes.filter { $0.generated == true } : []
        let retained = routes.filter { route in !replaced.contains { $0.id == route.id } }
        guard generated == true || hasRoom else { return (nil, Self.full) }
        let fallback = fallbackName.isEmpty ? "GPX route" : String(fallbackName.prefix(FavouritesList.maxLabelLength))
        let id = UUID()
        let route = SavedRoute(id: id, name: file.name ?? fallback, distanceMetres: file.distanceMetres,
                               longestGapMetres: file.longestGapMetres, recordedSeconds: file.recordedSeconds, importedAt: now,
                               gaps: file.gaps, elevation: file.elevation,
                               ends: [file.points[0], file.points[file.points.count - 1]],
                               waypoints: file.waypoints.isEmpty ? nil : file.waypoints,
                               hasMiddle: GPXExport.withoutEnds(file.points, gaps: file.gaps, waypoints: [], of: id) != nil,
                               generated: generated)
        let line = lineFile(route.id)
        do {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            try RecordIO.real.excludeFromBackup(directory)
            try line.save(file.points.flatMap { [$0.latitude, $0.longitude] })
            try index.save([route] + retained)
        } catch {
            try? line.delete()
            return (nil, "Couldn't save the route on this phone.")
        }
        routes = [route] + retained
        for old in replaced {
            if cached?.id == old.id { cached = nil }
            try? lineFile(old.id).delete()
        }
        return (id, nil)
    }

    func rename(_ id: UUID, to name: String) {
        let name = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty, let i = routes.firstIndex(where: { $0.id == id }) else { return }
        var changed = routes
        changed[i].name = String(name.prefix(FavouritesList.maxLabelLength))
        replace(with: changed)
    }

    func delete(_ id: UUID) {
        guard replace(with: routes.filter { $0.id != id }) else { return }
        if cached?.id == id { cached = nil }
        try? lineFile(id).delete()
    }

    /// Reaches a route saved without its first and last 500 m.
    static let sameEndMetres = 800.0

    /// Routes that end at a place, ridden backwards where they begin there.
    func leading(to place: Coordinate) -> [SavedRouteRef] {
        routes.compactMap { route in
            guard let ends = route.ends, ends.count == 2 else { return nil }
            if ends[1].distance(to: place) <= Self.sameEndMetres { return SavedRouteRef(id: route.id) }
            return ends[0].distance(to: place) <= Self.sameEndMetres ? SavedRouteRef(id: route.id, reversed: true) : nil
        }
    }

    func name(_ ref: SavedRouteRef) -> String {
        let name = routes.first { $0.id == ref.id }?.name ?? ""
        return ref.reversed ? "\(name), in reverse" : name
    }

    func elevation(_ ref: SavedRouteRef) -> ElevationProfile? {
        routes.first { $0.id == ref.id }?.elevation.map { ref.reversed ? $0.reversed : $0 }
    }

    /// In riding order, with distances from where this ride along it begins.
    func waypoints(_ ref: SavedRouteRef) -> [RouteWaypoint] {
        guard let route = routes.first(where: { $0.id == ref.id }), let pins = route.waypoints else { return [] }
        guard ref.reversed else { return pins }
        return pins.reversed().map {
            RouteWaypoint(at: $0.at, name: $0.name, kind: $0.kind, alongMetres: max(route.distanceMetres - $0.alongMetres, 0))
        }
    }

    func followed(_ ref: SavedRouteRef) -> FollowedRoute? {
        guard let route = routes.first(where: { $0.id == ref.id }) else { return nil }
        if cached?.id != ref.id {
            guard let points = points(ref.id), let line = RouteLine(points: points, seconds: route.recordedSeconds, gaps: route.gaps ?? []) else { return nil }
            cached = (ref.id, line)
        }
        return cached.map { FollowedRoute(ref: ref, name: route.name, line: ref.reversed ? $0.line.reversed() : $0.line,
                                           waypoints: waypoints(ref)) }
    }

    private func points(_ id: UUID) -> [Coordinate]? {
        guard let values = try? lineFile(id).load(), values.count.isMultiple(of: 2) else { return nil }
        let points = stride(from: 0, to: values.count, by: 2).compactMap { Coordinate(latitude: values[$0], longitude: values[$0 + 1]) }
        // Gaps are counted in points, so with one left out they would all be somewhere else.
        return points.count == values.count / 2 ? points : nil
    }

    /// Of a route that was removed, or never got into the list, because the app stopped or the phone was full.
    private func removeForgottenLines() {
        let known = Set(routes.map(\.id))
        for name in (try? FileManager.default.contentsOfDirectory(atPath: directory.path)) ?? [] {
            guard let id = UUID(uuidString: (name as NSString).deletingPathExtension), !known.contains(id) else { continue }
            try? lineFile(id).delete()
        }
    }

    /// To hand to somebody else. Nil when it can't be read, or is too short to leave its ends out.
    func gpx(_ id: UUID, withoutEnds: Bool) -> String? {
        guard let route = routes.first(where: { $0.id == id }), let points = points(id), points.count >= 2 else { return nil }
        let gaps = route.gaps ?? [], pins = route.waypoints ?? []
        guard withoutEnds else { return GPXExport.route(name: route.name, points: points, gaps: gaps, waypoints: pins) }
        return GPXExport.withoutEnds(points, gaps: gaps, waypoints: pins, of: id).map {
            GPXExport.route(name: route.name, points: $0.points, gaps: $0.gaps, waypoints: $0.waypoints)
        }
    }

    enum Contents: Sendable, Equatable {
        case route(GPXFile)
        case plan(RidePlan)
    }

    @discardableResult
    private func replace(with changed: [SavedRoute]) -> Bool {
        do {
            try index.save(changed)
        } catch {
            problem = "Couldn't update your saved routes."
            return false
        }
        routes = changed
        problem = nil
        return true
    }

    private func lineFile(_ id: UUID) -> RecordFile<[Double]> {
        RecordFile(directory: directory, name: "\(id.uuidString).json", schemaVersion: 1, maxBytes: 2_000_000)
    }

    nonisolated static func read(_ url: URL) async -> Result<Contents, GPXFile.Problem> {
        await Task.detached(priority: .userInitiated) {
            let scoped = url.startAccessingSecurityScopedResource()
            defer { if scoped { url.stopAccessingSecurityScopedResource() } }
            var error: NSError?
            var bytes: Data?
            var tooLarge = false
            NSFileCoordinator().coordinate(readingItemAt: url, options: .withoutChanges, error: &error) { readable in
                if let size = try? readable.resourceValues(forKeys: [.fileSizeKey]).fileSize, size > GPXFile.maxBytes {
                    tooLarge = true
                } else {
                    bytes = try? Data(contentsOf: readable)
                }
            }
            if tooLarge { return .failure(.tooLarge) }
            guard error == nil, let data = bytes else { return .failure(.unreadable) }
            guard data.count <= GPXFile.maxBytes else { return .failure(.tooLarge) }
            if let plan = GPXExport.readPlan(data) { return .success(.plan(plan)) }
            do throws(GPXFile.Problem) {
                return .success(.route(try GPXFile.parse(data)))
            } catch {
                return .failure(error)
            }
        }.value
    }
}
