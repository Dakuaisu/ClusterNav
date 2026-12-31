import CryptoKit
import Foundation

enum VaultCryptoError: Error { case combinedUnavailable }

enum VaultCrypto {
    enum Purpose: String, Sendable { case index, file }
    static let indexID = UUID(uuid: (0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0))

    static func seal(_ data: Data, using key: SymmetricKey, id: UUID, purpose: Purpose) throws -> Data {
        let box = try AES.GCM.seal(data, using: key, authenticating: associatedData(id: id, purpose: purpose))
        guard let combined = box.combined else { throw VaultCryptoError.combinedUnavailable }
        return combined
    }

    static func open(_ data: Data, using key: SymmetricKey, id: UUID, purpose: Purpose) throws -> Data {
        let box = try AES.GCM.SealedBox(combined: data)
        return try AES.GCM.open(box, using: key, authenticating: associatedData(id: id, purpose: purpose))
    }

    private static func associatedData(id: UUID, purpose: Purpose) -> Data {
        Data("clusternav vault v1|\(id.uuidString.lowercased())|\(purpose.rawValue)".utf8)
    }
}
