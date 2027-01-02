import CryptoKit
import Foundation
import PDFKit
import RideCore
import SwiftUI
import Testing
import UIKit
@testable import ClusterNav

@MainActor
struct VaultPresentationTests {
    @Test func fileImportsCheckSizeAndContentBeforePresentation() throws {
        let directory = TestStorage.directory()
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let url = directory.appendingPathComponent("scan.jpg")
        try Data(count: DocumentVault.maxBytes + 1).write(to: url)
        #expect(throws: VaultError.tooLarge) { try VaultFileReader.contents(url) }
        let data = UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 100, height: 100)).pdfData { $0.beginPage() }
        try data.write(to: url)
        #expect(try VaultFileReader.contents(url).contentType == .pdf)
        try Data("%PDF-invalid".utf8).write(to: url)
        #expect(throws: VaultError.corrupt) { try VaultFileReader.contents(url) }
    }

    @Test func overlappingVaultScreensShareOneTouchWatcher() throws {
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        let view = VStack { Text("List").onAnyTouch {}; Text("Sheet").onAnyTouch {} }
        window.rootViewController = UIHostingController(rootView: view)
        window.isHidden = false
        defer { window.isHidden = true }
        window.layoutIfNeeded()
        let watchers = window.gestureRecognizers?.filter { $0 is TouchWatcher.Watcher }
        #expect(watchers?.count == 1)
    }

    @Test func inactiveVaultRendersOnlyUnlockedDocumentsAndNeverBackgroundsThem() async throws {
        let h = RideHarness()
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        window.frame = scene.coordinateSpace.bounds
        func root(_ phase: ScenePhase) -> some View {
            VaultView().environment(h.model).environment(\.scenePhase, phase)
        }
        let host = UIHostingController(rootView: root(.inactive))
        window.rootViewController = host
        window.isHidden = false
        defer { window.isHidden = true }
        func showsRows(_ view: UIView) -> Bool {
            if let list = view as? UICollectionView { return !list.visibleCells.isEmpty }
            return view.subviews.contains { showsRows($0) }
        }
        window.layoutIfNeeded()
        #expect(!showsRows(window))
        try #require(await h.model.vault.unlock(reason: "Open documents"))
        try await h.model.vault.add(Data([1]), kind: .insurance, title: "Private", expiry: nil, contentType: .pdf, now: h.clock.wallNow)
        for _ in 0..<50 where !showsRows(window) { try await Task.sleep(for: .milliseconds(20)) }
        #expect(showsRows(window))
        host.rootView = root(.active)
        window.layoutIfNeeded()
        #expect(showsRows(window))
        host.rootView = root(.inactive)
        window.layoutIfNeeded()
        #expect(!showsRows(window) && h.model.vault.documents.isEmpty && h.model.vault.state == .locked)
        try #require(await h.model.vault.unlock(reason: "Open documents"))
        host.rootView = root(.background)
        window.layoutIfNeeded()
        #expect(!showsRows(window) && h.model.vault.state == .locked)
    }

    @Test func documentKindsAndExpiryAreDescribedInWords() {
        let today = Date(timeIntervalSince1970: 1_700_000_000)
        var document = VaultDocument(id: UUID(), kind: .registration, title: "Bike", expiry: nil,
                                     added: today, contentType: .pdf, size: 1)
        #expect(document.kind.explanation.contains("registration certificate"))
        #expect(VaultDocument.Kind.puc.explanation.contains("pollution under control"))
        #expect(document.expiryDescription(now: today) == "No expiry")
        document.expiry = today.addingTimeInterval(86_400)
        #expect(document.expiryDescription(now: today).hasPrefix("Expires "))
        document.expiry = today.addingTimeInterval(-86_400)
        #expect(document.expiryDescription(now: today).hasPrefix("Expired "))
    }

    /// A PDF is constructed from memory and does not need a file URL.
    @Test func pdfPreviewUsesInMemoryBytes() throws {
        let data = UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 100, height: 100)).pdfData { $0.beginPage() }
        guard case .pdf(let document)? = VaultPreview.make(data, contentType: .pdf) else {
            Issue.record("Expected an in-memory PDF preview")
            return
        }
        #expect(document.pageCount == 1 && document.documentURL == nil && VaultPreview.isPDF(data))
    }

    @Test func viewerReleasesTheInMemoryPDFWhenTheVaultLocks() async throws {
        let h = RideHarness()
        #expect(await h.model.vault.unlock(reason: "Open documents"))
        let data = UIGraphicsPDFRenderer(bounds: CGRect(x: 0, y: 0, width: 100, height: 100)).pdfData {
            $0.beginPage()
            $0.beginPage()
        }
        let document = try await h.model.vault.add(data, kind: .other, title: "Test", expiry: nil,
                                             contentType: .pdf, now: h.clock.wallNow)
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        window.frame = scene.coordinateSpace.bounds
        window.rootViewController = UIHostingController(rootView: NavigationStack {
            VaultDocumentViewer(id: document.id).environment(h.model).environment(\.scenePhase, .active)
        })
        window.isHidden = false
        defer { window.isHidden = true }
        func pdf(in view: UIView) -> PDFView? {
            if let value = view as? PDFView { return value }
            return view.subviews.lazy.compactMap { pdf(in: $0) }.first
        }
        for _ in 0..<100 where pdf(in: window)?.document == nil { try await Task.sleep(for: .milliseconds(20)) }
        let view = try #require(pdf(in: window))
        #expect(view.document?.pageCount == 2 && view.document?.documentURL == nil)
        h.model.vault.lock()
        for _ in 0..<100 where view.document != nil { try await Task.sleep(for: .milliseconds(20)) }
        #expect(view.document == nil && !h.model.viewingVaultDocument)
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
        let item = try await vault.add(bytes, kind: .other, title: "Old", expiry: nil, contentType: .pdf, now: now)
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
        _ = try await vault.add(Data([1, 2]), kind: .other, title: "Test", expiry: nil,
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
