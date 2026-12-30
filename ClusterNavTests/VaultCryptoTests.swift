import CryptoKit
import Foundation
import Testing
@testable import ClusterNav

@MainActor
struct VaultCryptoTests {
    private let document = UUID()
    private let key = SymmetricKey(size: .bits256)
    private let contents = Data("A test document kept only in memory".utf8)

    /// The sealed representation opens to the original bytes with its own identity.
    @Test func sealedDocumentRoundTrips() throws {
        let sealed = try VaultCrypto.seal(contents, using: key, id: document, purpose: .file)
        #expect(sealed.count == contents.count + 28)
        #expect(try VaultCrypto.open(sealed, using: key, id: document, purpose: .file) == contents)
    }

    /// A changed byte must not be shown as a document.
    @Test func changedCiphertextIsRejected() throws {
        var sealed = try VaultCrypto.seal(contents, using: key, id: document, purpose: .file)
        sealed[sealed.startIndex + 12] ^= 1
        #expect(cannotOpen(sealed, key: key, id: document, purpose: .file))
    }

    /// A different key cannot open a sealed document.
    @Test func wrongKeyIsRejected() throws {
        let sealed = try VaultCrypto.seal(contents, using: key, id: document, purpose: .file)
        #expect(cannotOpen(sealed, key: SymmetricKey(size: .bits256), id: document, purpose: .file))
    }

    /// Moving a sealed file under another document ID must not change its identity.
    @Test func anotherDocumentIDIsRejected() throws {
        let sealed = try VaultCrypto.seal(contents, using: key, id: document, purpose: .file)
        #expect(cannotOpen(sealed, key: key, id: UUID(), purpose: .file))
    }

    /// Index bytes and document bytes cannot be exchanged even with the same ID.
    @Test func indexAndFilePurposesAreDistinct() throws {
        let sealed = try VaultCrypto.seal(contents, using: key, id: document, purpose: .index)
        #expect(cannotOpen(sealed, key: key, id: document, purpose: .file))
        #expect(try VaultCrypto.open(sealed, using: key, id: document, purpose: .index) == contents)
    }

    private func cannotOpen(_ data: Data, key: SymmetricKey, id: UUID, purpose: VaultCrypto.Purpose) -> Bool {
        do { _ = try VaultCrypto.open(data, using: key, id: id, purpose: purpose); return false }
        catch { return true }
    }
}
