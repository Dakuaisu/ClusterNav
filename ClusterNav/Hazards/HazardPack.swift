import Foundation
import RideCore
import SQLite3

struct HazardBounds: Sendable, Equatable {
    let south: Double
    let west: Double
    let north: Double
    let east: Double

    init?(south: Double, west: Double, north: Double, east: Double) {
        guard south.isFinite, west.isFinite, north.isFinite, east.isFinite,
              (-90...90).contains(south), (-90...90).contains(north), south <= north,
              (-180...180).contains(west), (-180...180).contains(east) else { return nil }
        self.south = south
        self.west = west
        self.north = north
        self.east = east
    }

    func contains(_ point: Coordinate) -> Bool {
        guard (south...north).contains(point.latitude) else { return false }
        return west <= east ? (west...east).contains(point.longitude) : point.longitude >= west || point.longitude <= east
    }

    var longitudeRanges: [ClosedRange<Double>] {
        west <= east ? [west...east] : [west...180, -180...east]
    }

    func intersects(_ other: HazardBounds) -> Bool {
        guard south <= other.north, north >= other.south else { return false }
        return longitudeRanges.contains { range in other.longitudeRanges.contains { range.overlaps($0) } }
    }
}

enum HazardKind: Int32, Sendable {
    case speedCamera = 1, bump, hump, rumbleStrip
}

struct HazardRecord: Sendable {
    let id: Int64
    let at: Coordinate
    let kind: HazardKind
    let bearing: Double?
    let oneway: Bool
}

struct HazardPackMetadata: Sendable {
    let region: String
    let bounds: HazardBounds
    let source: String
    let sourceDate: String
    let builtAt: String
    let count: Int
    let attribution: String
    let licence: String
}

/// The actor owns this connection; it is never used concurrently and closes after the actor is released.
private final class HazardConnection: @unchecked Sendable {
    let database: OpaquePointer
    let query: OpaquePointer

    init(database: OpaquePointer, query: OpaquePointer) {
        self.database = database
        self.query = query
    }

    deinit {
        sqlite3_finalize(query)
        sqlite3_close(database)
    }
}

actor HazardPack {
    enum Failure: LocalizedError {
        case noRTree, unreadable, invalid

        var errorDescription: String? {
            switch self {
            case .noRTree: "This phone can't read road alert data."
            case .unreadable: "Couldn't open this road alert file."
            case .invalid: "This isn't a supported road alert file."
            }
        }
    }

    static var hasRTree: Bool { sqlite3_compileoption_used("ENABLE_RTREE") != 0 }
    static let maximumBytes = 250 * 1_024 * 1_024
    private static let scale = 10_000_000.0
    nonisolated let metadata: HazardPackMetadata
    private let connection: HazardConnection

    init(url: URL) throws {
        guard Self.hasRTree else { throw Failure.noRTree }
        guard url.isFileURL else { throw Failure.unreadable }
        guard let handle = try? FileHandle(forReadingFrom: url) else { throw Failure.unreadable }
        defer { try? handle.close() }
        guard try handle.seekToEnd() <= UInt64(Self.maximumBytes) else { throw Failure.invalid }
        try handle.seek(toOffset: 0)
        guard let header = try? handle.read(upToCount: 20), header.count == 20,
              header[18] == 1, header[19] == 1 else { throw Failure.invalid }
        var database: OpaquePointer?
        let name = url.absoluteString + "?immutable=1"
        guard sqlite3_open_v2(name, &database, SQLITE_OPEN_READONLY | SQLITE_OPEN_URI, nil) == SQLITE_OK,
              let database else {
            sqlite3_close(database)
            throw Failure.unreadable
        }
        do {
            sqlite3_limit(database, SQLITE_LIMIT_LENGTH, 64 * 1024)
            guard sqlite3_exec(database, "PRAGMA trusted_schema=OFF; PRAGMA query_only=ON", nil, nil, nil) == SQLITE_OK,
                  try Self.number("PRAGMA trusted_schema", in: database) == 0,
                  try Self.number("PRAGMA application_id", in: database) == 0x434E4856,
                  try Self.number("PRAGMA user_version", in: database) == 1 else { throw Failure.invalid }
            let tables = """
            SELECT count(*) FROM pragma_table_list WHERE schema='main' AND
                ((name='meta' AND type='table') OR (name='hazard' AND type='virtual'))
            """
            guard try Self.number(tables, in: database) == 2,
                  try Self.number("SELECT count(*) FROM sqlite_schema WHERE name='hazard' AND lower(sql) LIKE '%using rtree_i32(%'", in: database) == 1 else { throw Failure.invalid }
            let metadata = try Self.readMetadata(in: database)
            var statement: OpaquePointer?
            let sql = """
                SELECT id, min_lat, min_lon, kind, bearing, oneway FROM hazard
                WHERE max_lat >= ?1 AND min_lat <= ?2 AND max_lon >= ?3 AND min_lon <= ?4
                  AND min_lat = max_lat AND min_lon = max_lon AND kind BETWEEN 1 AND 4
                """
            guard sqlite3_prepare_v2(database, sql, -1, &statement, nil) == SQLITE_OK, let statement else {
                throw Failure.invalid
            }
            self.metadata = metadata
            connection = HazardConnection(database: database, query: statement)
        } catch {
            sqlite3_close(database)
            throw error
        }
    }

    func hazards(in bounds: HazardBounds, near rider: Coordinate? = nil) throws -> [HazardRecord] {
        let mid = (bounds.west + bounds.east) / 2
        let longitude = bounds.west <= bounds.east ? mid : (mid > 0 ? mid - 180 : mid + 180)
        guard let centre = rider ?? Coordinate(latitude: (bounds.south + bounds.north) / 2, longitude: longitude) else { throw Failure.invalid }
        var cameras = Nearest(), breakers = Nearest()
        for range in bounds.longitudeRanges {
            let statement = connection.query
            defer { sqlite3_reset(statement); sqlite3_clear_bindings(statement) }
            let values = [floor(bounds.south * Self.scale), ceil(bounds.north * Self.scale),
                          floor(range.lowerBound * Self.scale), ceil(range.upperBound * Self.scale)]
            for (index, value) in values.enumerated() {
                guard sqlite3_bind_int64(statement, Int32(index + 1), Int64(value)) == SQLITE_OK else { throw Failure.invalid }
            }
            while true {
                try Task.checkCancellation()
                let result = sqlite3_step(statement)
                if result == SQLITE_DONE { break }
                guard result == SQLITE_ROW else { throw Failure.invalid }
                guard let row = Self.record(from: statement) else { continue }
                if row.kind == .speedCamera { cameras.add(row, near: centre) }
                else { breakers.add(row, near: centre) }
            }
        }
        return (cameras.closest() + breakers.closest()).sorted { $0.distance < $1.distance }.map(\.record)
    }

    private struct Nearest {
        typealias Match = (record: HazardRecord, distance: Double)
        private var matches: [Match] = []

        mutating func add(_ record: HazardRecord, near centre: Coordinate) {
            matches.append((record, centre.distance(to: record.at)))
            if matches.count == 400 { matches = closest() }
        }

        func closest() -> [Match] {
            Array(matches.sorted { $0.distance < $1.distance }.prefix(200))
        }
    }

    private static func record(from statement: OpaquePointer) -> HazardRecord? {
        guard [0, 1, 2, 3, 5].allSatisfy({ sqlite3_column_type(statement, Int32($0)) == SQLITE_INTEGER }),
              let kind = HazardKind(rawValue: sqlite3_column_int(statement, 3)),
              let point = Coordinate(latitude: Double(sqlite3_column_int64(statement, 1)) / scale,
                                     longitude: Double(sqlite3_column_int64(statement, 2)) / scale) else { return nil }
        let id = sqlite3_column_int64(statement, 0), way = sqlite3_column_int64(statement, 5)
        guard id > 0, way == 0 || way == 1 else { return nil }
        let type = sqlite3_column_type(statement, 4)
        let bearing = sqlite3_column_int64(statement, 4)
        guard type == SQLITE_NULL || (type == SQLITE_INTEGER && (0..<360).contains(bearing)) else { return nil }
        return HazardRecord(id: id, at: point, kind: kind, bearing: type == SQLITE_NULL ? nil : Double(bearing), oneway: way == 1)
    }

    private static func number(_ sql: String, in database: OpaquePointer) throws -> Int64 {
        var statement: OpaquePointer?
        guard sqlite3_prepare_v2(database, sql, -1, &statement, nil) == SQLITE_OK, let statement else { throw Failure.invalid }
        defer { sqlite3_finalize(statement) }
        guard sqlite3_step(statement) == SQLITE_ROW else { throw Failure.invalid }
        return sqlite3_column_int64(statement, 0)
    }

    private static func readMetadata(in database: OpaquePointer) throws -> HazardPackMetadata {
        var statement: OpaquePointer?
        guard sqlite3_prepare_v2(database, "SELECT key,value FROM meta LIMIT 33", -1, &statement, nil) == SQLITE_OK,
              let statement else { throw Failure.invalid }
        defer { sqlite3_finalize(statement) }
        var values: [String: String] = [:]
        while true {
            let result = sqlite3_step(statement)
            if result == SQLITE_DONE { break }
            guard result == SQLITE_ROW, values.count < 32,
                  sqlite3_column_type(statement, 0) == SQLITE_TEXT, sqlite3_column_type(statement, 1) == SQLITE_TEXT,
                  let key = sqlite3_column_text(statement, 0),
                  let value = sqlite3_column_text(statement, 1) else { throw Failure.invalid }
            let name = String(cString: key)
            guard values[name] == nil else { throw Failure.invalid }
            values[name] = String(cString: value)
        }
        guard values["format"] == "clusternav-hazards", let region = values["region"], !region.isEmpty,
              let source = values["source"], !source.isEmpty, let sourceDate = values["source_date"], !sourceDate.isEmpty,
              let builtAt = values["built_at"], !builtAt.isEmpty, let text = values["count"], let count = Int(text), count >= 0,
              let attribution = values["attribution"], !attribution.isEmpty, let licence = values["licence"], !licence.isEmpty,
              let bbox = values["bbox"] else { throw Failure.invalid }
        let coordinates = bbox.split(separator: ",", omittingEmptySubsequences: false).compactMap { Double($0) }
        guard coordinates.count == 4, let bounds = HazardBounds(south: coordinates[0], west: coordinates[1],
                                                                north: coordinates[2], east: coordinates[3]) else { throw Failure.invalid }
        return HazardPackMetadata(region: region, bounds: bounds, source: source, sourceDate: sourceDate,
                                  builtAt: builtAt, count: count, attribution: attribution, licence: licence)
    }
}
