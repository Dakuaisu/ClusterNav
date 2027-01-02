import Foundation
import Testing
@testable import ClusterNav

struct WatchMessageTests {
    private let now = Date(timeIntervalSince1970: 1_800_000_000)

    private func snapshot(revision: UInt64 = 1, scope: WatchScope? = WatchScope(session: UUID(), generation: 0),
                          at time: Date? = nil) -> WatchSnapshot {
        WatchSnapshot(stream: UUID(uuidString: "00112233-4455-6677-8899-AABBCCDDEEFF")!, revision: revision,
                      capturedAt: time ?? now, scope: scope, symbol: "arrow.turn.up.left", distance: "100 m",
                      guidanceExpiresAt: now.addingTimeInterval(5), crash: nil)
    }

    @Test func messagesRoundTripWithoutRideCoreTypes() throws {
        let id = UUID()
        var state = snapshot()
        state.crash = WatchCrash(id: id, deadline: now.addingTimeInterval(30))
        let event = WatchEvent(id: UUID(), sentAt: now, snapshot: state, cue: .left)
        let packets: [WatchMessage] = [.snapshot(state), .event(event), .okay(WatchOkay(incident: id, sentAt: now))]
        for packet in packets {
            let data = try JSONEncoder().encode(packet)
            #expect(try JSONDecoder().decode(WatchMessage.self, from: data) == packet)
        }
    }

    @Test func staleFutureAndDuplicateCuesAreRejected() {
        var inbox = WatchInbox()
        let state = snapshot()
        let id = UUID()
        let stale = WatchEvent(id: id, sentAt: now.addingTimeInterval(-5.001), snapshot: state, cue: .left)
        let future = WatchEvent(id: id, sentAt: now.addingTimeInterval(1.001), snapshot: state, cue: .left)
        let current = WatchEvent(id: id, sentAt: now.addingTimeInterval(-5), snapshot: state, cue: .left)
        #expect(inbox.receive(.event(stale), at: now) == nil)
        #expect(inbox.receive(.event(future), at: now) == nil)
        #expect(inbox.receive(.event(current), at: now) == .left)
        #expect(inbox.receive(.event(current), at: now) == nil)
    }

    @Test func delayedEventsCannotRestoreAStoppedOrReplacedRoute() {
        var inbox = WatchInbox()
        let old = snapshot()
        let stopped = snapshot(revision: 2, scope: nil, at: now.addingTimeInterval(1))
        _ = inbox.receive(.snapshot(stopped), at: now.addingTimeInterval(1))
        let delayed = WatchEvent(id: UUID(), sentAt: now.addingTimeInterval(1), snapshot: old, cue: .right)
        #expect(inbox.receive(.event(delayed), at: now.addingTimeInterval(1)) == nil)
        #expect(inbox.snapshot?.scope == nil)
        _ = inbox.receive(.snapshot(old), at: now.addingTimeInterval(1))
        #expect(inbox.snapshot?.revision == 2)
    }

    @Test func delayedEventsFromAnOlderPhoneStreamCannotReplaceANewOne() {
        var inbox = WatchInbox()
        let old = snapshot(revision: 40)
        let new = WatchSnapshot(stream: UUID(), revision: 1, capturedAt: now.addingTimeInterval(1),
                                scope: WatchScope(session: UUID(), generation: 0), symbol: "arrow.up",
                                distance: "200 m", guidanceExpiresAt: now.addingTimeInterval(6), crash: nil)
        _ = inbox.receive(.snapshot(old), at: now)
        _ = inbox.receive(.snapshot(new), at: now.addingTimeInterval(1))
        let delayed = WatchEvent(id: UUID(), sentAt: now.addingTimeInterval(0.5), snapshot: old, cue: .left)
        #expect(inbox.receive(.event(delayed), at: now.addingTimeInterval(1)) == nil)
        #expect(inbox.snapshot == new)
    }

    @Test func guidanceExpiresWithoutAnotherPhoneUpdate() {
        let state = snapshot()
        #expect(state.guidanceIsFresh(at: now.addingTimeInterval(4.999)))
        #expect(!state.guidanceIsFresh(at: now.addingTimeInterval(5)))
    }

    @Test func olderSnapshotsWithoutArrivalConfirmationStayApproaching() throws {
        let old = WatchSnapshot(stream: UUID(), revision: 1, capturedAt: now,
                                scope: WatchScope(session: UUID(), generation: 0), symbol: "flag.checkered",
                                distance: "200 m", guidanceExpiresAt: now.addingTimeInterval(5), crash: nil)
        let data = try JSONEncoder().encode(old)
        let object = try #require(try JSONSerialization.jsonObject(with: data) as? [String: Any])
        #expect(object["confirmedArrival"] == nil)
        let decoded = try JSONDecoder().decode(WatchSnapshot.self, from: data)
        #expect(decoded.confirmedArrival == nil && decoded.directionAccessibilityLabel == "Approaching destination")
    }

    @Test func expiredGuidanceCannotProduceAFreshlyDeliveredTurnCue() {
        var inbox = WatchInbox()
        let event = WatchEvent(id: UUID(), sentAt: now.addingTimeInterval(4.9), snapshot: snapshot(), cue: .left)
        #expect(inbox.receive(.event(event), at: now.addingTimeInterval(5)) == nil)
    }

    @Test func stoppedStateCannotPresentAnOldDirection() {
        let stopped = snapshot(revision: 2, scope: nil)
        #expect(!stopped.guidanceIsFresh(at: now))
    }

    @Test func okayCarriesAnIncidentAndExpiresLikeAnImmediateCue() {
        let id = UUID()
        let okay = WatchOkay(incident: id, sentAt: now)
        #expect(okay.incident == id)
        #expect(okay.isFresh(at: now.addingTimeInterval(5)))
        #expect(!okay.isFresh(at: now.addingTimeInterval(5.001)))
        #expect(!okay.isFresh(at: now.addingTimeInterval(-1.001)))
    }

    @Test func aCrashOutlastsTheDirectionAndCountdown() {
        let id = UUID()
        var state = snapshot()
        state.crash = WatchCrash(id: id, deadline: now.addingTimeInterval(30))
        #expect(state.currentCrash(at: now)?.id == id)
        #expect(state.currentCrash(at: now.addingTimeInterval(6))?.id == id)
        #expect(state.currentCrash(at: now.addingTimeInterval(31))?.id == id)
        state.crash = WatchCrash(id: id, deadline: nil)
        #expect(state.currentCrash(at: now.addingTimeInterval(60))?.id == id)
        #expect(state.currentCrash(at: now.addingTimeInterval(-1.001)) == nil)
    }
}
