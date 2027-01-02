import Foundation

/// The archive of a region's routing tiles: plain ustar with nothing in it but tiles. It comes from a server, so whatever
/// isn't a tile at its own place stops it, and nothing in it can lead out of the folder.
public enum TileArchive {
    public enum Problem: Error, Equatable, Sendable {
        case truncated
        case badHeader
        case unexpectedEntry(String)
        case tooLarge(String)
        /// The phone refused to read or write, most likely because it is full.
        case storage
    }

    public struct Tile: Equatable, Sendable {
        public let path: String
        public let bytes: Int

        public init(path: String, bytes: Int) {
            self.path = path
            self.bytes = bytes
        }
    }

    private static let block = 512, piece = 1 << 20, largestTile = 1 << 30
    /// How many tiles each level has.
    private static let counts = [4_050, 64_800, 1_036_800]

    /// `finish` gets each tile before it takes its place, so that a reader never meets one without its protection or only
    /// half there. After a problem the folder holds some tiles and is to be deleted.
    public static func unpack(_ archive: URL, into folder: URL, finish: (URL) throws -> Void = { _ in }) throws(Problem) -> [Tile] {
        do {
            return try read(archive, into: folder, finish: finish)
        } catch let problem as Problem {
            throw problem
        } catch {
            throw .storage
        }
    }

    private static func read(_ archive: URL, into folder: URL, finish: (URL) throws -> Void) throws -> [Tile] {
        let handle = try FileHandle(forReadingFrom: archive)
        defer { try? handle.close() }
        var tiles: [Tile] = []
        var paths: Set<String> = []
        while true {
            let header = try exactly(block, from: handle)
            if header.allSatisfy({ $0 == 0 }) {
                guard try exactly(block, from: handle).allSatisfy({ $0 == 0 }) else { throw Problem.badHeader }
                return tiles
            }
            let tile = try member(header), place = folder.appending(path: tile.path), part = place.appendingPathExtension("part")
            guard paths.insert(tile.path).inserted else { throw Problem.unexpectedEntry(tile.path) }
            try FileManager.default.createDirectory(at: place.deletingLastPathComponent(), withIntermediateDirectories: true)
            guard FileManager.default.createFile(atPath: part.path, contents: nil) else { throw Problem.storage }
            do {
                try copy(tile.bytes, from: handle, to: part)
                try finish(part)
                try? FileManager.default.removeItem(at: place)
                try FileManager.default.moveItem(at: part, to: place)
            } catch {
                try? FileManager.default.removeItem(at: part)
                throw error
            }
            tiles.append(tile)
        }
    }

    private static func copy(_ count: Int, from source: FileHandle, to part: URL) throws {
        let out = try FileHandle(forWritingTo: part)
        defer { try? out.close() }
        var left = count
        while left > 0 {
            left -= try autoreleasepool {
                guard let data = try source.read(upToCount: min(left, piece)), !data.isEmpty else { throw Problem.truncated }
                try out.write(contentsOf: data)
                return data.count
            }
        }
        if count % block != 0 { _ = try exactly(block - count % block, from: source) }
    }

    private static func exactly(_ count: Int, from handle: FileHandle) throws -> [UInt8] {
        guard let data = try handle.read(upToCount: count), data.count == count else { throw Problem.truncated }
        return [UInt8](data)
    }

    private static func member(_ header: [UInt8]) throws -> Tile {
        // The sum counts its own field as spaces.
        let sum = header.enumerated().reduce(0) { $0 + ((148..<156).contains($1.offset) ? 32 : Int($1.element)) }
        guard octal(header[148..<156]) == sum else { throw Problem.badHeader }
        let name = String(decoding: header[0..<100].prefix { $0 != 0 }, as: UTF8.self)
        // A plain file, and no first half of a longer name.
        guard header[156] == UInt8(ascii: "0") || header[156] == 0, header[345..<500].allSatisfy({ $0 == 0 }), isTile(name) else { throw Problem.unexpectedEntry(name) }
        guard let bytes = octal(header[124..<136]) else { throw Problem.badHeader }
        guard bytes <= largestTile else { throw Problem.tooLarge(name) }
        return Tile(path: name, bytes: bytes)
    }

    private static func octal(_ field: ArraySlice<UInt8>) -> Int? {
        let digits = field.drop { $0 == 32 }.prefix { $0 != 0 && $0 != 32 }
        guard !digits.isEmpty else { return nil }
        return Int(String(decoding: digits, as: UTF8.self), radix: 8).flatMap { $0 >= 0 ? $0 : nil }
    }

    /// Level, then the number in groups of three: two groups for the coarser levels and three for the finest.
    static func isTile(_ path: String) -> Bool {
        guard let match = path.wholeMatch(of: /([0-2])\/((?:[0-9]{3}\/){1,2}[0-9]{3})\.gph/), let level = Int(match.1),
              let number = Int(match.2.replacing("/", with: "")) else { return false }
        return match.2.count == (level == 2 ? 11 : 7) && number < counts[level]
    }
}
