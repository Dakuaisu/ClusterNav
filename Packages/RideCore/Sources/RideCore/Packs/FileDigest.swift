import CryptoKit
import Foundation

public enum FileDigest {
    static let piece = 1 << 20

    /// In pieces, because a pack is larger than the memory an app may use. Lower-case hex, as the catalogue has it.
    public static func sha256(of file: URL) throws -> String {
        let handle = try FileHandle(forReadingFrom: file)
        defer { try? handle.close() }
        var hash = SHA256()
        while let data = try autoreleasepool(invoking: { try handle.read(upToCount: piece) }), !data.isEmpty { hash.update(data: data) }
        return hash.finalize().map { String(format: "%02x", $0) }.joined()
    }
}
