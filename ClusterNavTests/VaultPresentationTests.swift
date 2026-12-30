import CryptoKit
import Foundation
import PDFKit
import RideCore
import Testing
import UIKit
@testable import ClusterNav

@MainActor
struct VaultPresentationTests {
    /// A PDF is constructed from memory and does not need a file URL.
    @Test func pdfPreviewUsesInMemoryBytes() throws {
        let data = UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 100, height: 100)).pdfData { $0.beginPage() }
        guard case .pdf(let document)? = VaultPreview.make(data, contentType: .pdf) else {
            Issue.record("Expected an in-memory PDF preview")
            return
        }
        #expect(document.pageCount == 1 && document.documentURL == nil && VaultPreview.isPDF(data))
    }

    /// Invalid bytes never become a document preview.
    @Test func invalidPreviewIsRefused() {
        let preview = VaultPreview.make(Data("not a document".utf8), contentType: .pdf)
        if case nil = preview {} else { Issue.record("Expected the invalid PDF to be refused") }
        #expect(!VaultPreview.isPDF(Data("not a document".utf8)))
    }

    /// Images are decoded in memory for the zoomable viewer.
    @Test func imagePreviewUsesInMemoryBytes() throws {
        let format = UIGraphicsImageRendererFormat()
        format.scale = 1
        let image = UIGraphicsImageRenderer(size: CGSize(width: 20, height: 10), format: format).image { _ in }
        let data = try #require(image.pngData())
        guard case .image(let decoded)? = VaultPreview.make(data, contentType: .image) else {
            Issue.record("Expected an in-memory image preview")
            return
        }
        #expect(decoded.size == image.size)
    }

    /// A major OS upgrade is not evidence of a biometric change.
    @Test func biometricOfferNeedsComparableStates() {
        let original = VaultBiometricFingerprint(hash: Data([1]), api: 18, system: 26)
        #expect(original.compared(with: .init(hash: Data([2]), api: 18, system: 26)) == .changed)
        #expect(original.compared(with: .init(hash: Data([2]), api: 18, system: 27)) == .unknown)
    }

    /// Editing metadata preserves the sealed document and persists the new expiry.
    @Test func documentMetadataCanBeChanged() async throws {
        let directory = TestStorage.directory(), keys = FakeVaultKeyStore()
        let timers = ManualRideTimers(clock: ManualClock()), now = Date(timeIntervalSince1970: 1_700_000_000)
        let vault = DocumentVault(directory: directory, keys: keys, timers: timers)
        let bytes = Data("document held in memory".utf8)
        #expect(await vault.unlock(reason: "Open documents"))
        let item = try vault.add(bytes, kind: .other, title: "Old", expiry: nil, contentType: .pdf, now: now)
        let expiry = now.addingTimeInterval(86_400)
        try vault.update(item.id, kind: .insurance, title: "New", expiry: expiry)
        vault.lock()
        #expect(await vault.unlock(reason: "Open documents"))
        #expect(vault.documents.first?.title == "New" && vault.documents.first?.expiry == expiry)
        #expect(try vault.open(item.id) == bytes)
    }

    /// If the key cannot be deleted, the vault stays locked and the rider can retry.
    @Test func deletingAllCanBeRetriedAfterAKeychainError() async throws {
        let keys = FailingDeleteKeys()
        let vault = DocumentVault(directory: TestStorage.directory(), keys: keys, timers: SystemRideTimers())
        #expect(await vault.unlock(reason: "Open documents"))
        _ = try vault.add(Data([1, 2]), kind: .other, title: "Test", expiry: nil,
                          contentType: .pdf, now: Date(timeIntervalSince1970: 1_700_000_000))
        await #expect(throws: VaultError.unavailable) { try await vault.deleteAll() }
        #expect(vault.state != .empty && vault.canDeleteAll && vault.problem != nil && vault.documents.isEmpty)
        #expect(!(await vault.unlock(reason: "Open documents")))
        try await vault.deleteAll()
        let keyRemains = try await keys.exists()
        #expect(vault.state == .empty && !vault.canDeleteAll && !keyRemains)
    }
}

private actor FailingDeleteKeys: VaultKeyStore {
    let base = FakeVaultKeyStore()
    private var shouldFail = true
    nonisolated var biometricState: VaultBiometricState { .unknown }
    func key(reason: String) async throws -> SymmetricKey { try await base.key(reason: reason) }
    func exists() async throws -> Bool { try await base.exists() }
    func rebind(reason: String) async throws { try await base.rebind(reason: reason) }
    func delete() async throws {
        if shouldFail { shouldFail = false; throw VaultKeyError.invalidKey }
        try await base.delete()
    }
}
