import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct RideOperationAuditTests {
    @Test func linkExpansionIsDeduplicatedAndDoesNotOverwriteNewerMessages() async throws {
        let h = RideHarness()
        var calls = 0
        var continuation: CheckedContinuation<URL?, Never>?
        h.model.expandLink = { _ in
            calls += 1
            return await withCheckedContinuation { continuation = $0 }
        }
        h.model.handleIncoming("https://maps.app.goo.gl/abc")
        let id = try #require(h.model.inbox.items.first?.id)
        h.model.openInboxItem(id)
        for _ in 0..<100 where continuation == nil { await Task.yield() }
        #expect(calls == 1)
        h.model.handleIncoming("not a destination")
        continuation?.resume(returning: URL(string: "https://maps.apple.com/?ll=12.95,77.58&q=Fuel"))
        for _ in 0..<100 where h.model.inbox.item(id)?.coordinate == nil { await Task.yield() }
        #expect(h.model.linkMessage == "No location found in what was shared.")
        #expect(h.model.stage == .choosing)
        #expect(h.model.inbox.item(id)?.coordinate != nil)
    }

    @Test func linkCompletingDuringRideClearsOpeningMessage() async throws {
        let h = RideHarness()
        var continuation: CheckedContinuation<URL?, Never>?
        h.model.expandLink = { _ in await withCheckedContinuation { continuation = $0 } }
        h.model.handleIncoming("https://maps.app.goo.gl/abc")
        let id = try #require(h.model.inbox.items.first?.id)
        for _ in 0..<100 where continuation == nil { await Task.yield() }
        h.startRide()
        continuation?.resume(returning: URL(string: "https://maps.apple.com/?ll=12.95,77.58&q=Fuel"))
        for _ in 0..<100 where h.model.inbox.item(id)?.coordinate == nil { await Task.yield() }
        #expect(h.model.linkMessage == nil)
        #expect(h.model.isRiding && h.model.inbox.item(id)?.status == .pending)
    }
}
