import Foundation

/// The beginning of a map file (PMTiles, version 3), read before the map library gets it: the library says nothing to the
/// app about a file it can't use.
public struct MapPackHeader: Equatable, Sendable {
    public static let length = 127
    public let minZoom: Int
    public let maxZoom: Int
    /// The file has to be at least this long.
    public let dataEnd: UInt64

    public init?(_ bytes: Data) {
        let bytes = [UInt8](bytes.prefix(Self.length))
        guard bytes.count == Self.length, bytes.starts(with: Array("PMTiles".utf8)), bytes[7] == 3 else { return nil }
        func number(at offset: Int) -> UInt64 { (0..<8).reduce(0) { $0 | UInt64(bytes[offset + $1]) << (8 * UInt64($1)) } }
        // Plain or packed with gzip, and drawn from lines and areas: all that the map library reads.
        guard (1...2).contains(bytes[97]), (1...2).contains(bytes[98]), bytes[99] == 1, bytes[100] <= bytes[101], bytes[101] <= 15 else { return nil }
        var end = UInt64(Self.length)
        for offset in [8, 24, 40, 56] {
            let start = number(at: offset), size = number(at: offset + 8)
            let (limit, overflow) = start.addingReportingOverflow(size)
            guard !overflow, size == 0 || start >= Self.length else { return nil }
            end = max(end, limit)
        }
        (minZoom, maxZoom, dataEnd) = (Int(bytes[100]), Int(bytes[101]), end)
    }
}
