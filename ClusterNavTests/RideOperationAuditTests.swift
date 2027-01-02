import Foundation
import RideCore
import Testing
import UIKit
@testable import ClusterNav

@MainActor
struct RideOperationAuditTests {
    enum Ending: CaseIterable, Equatable, Sendable { case failure, timeout, cancel, stop, arrival, commitFailure }

    @Test(arguments: Ending.allCases)
    func failedReplacementReturnsInboxItemToPending(_ ending: Ending) throws {
        let h = RideHarness()
        h.startRide()
        let activeSession = h.session
        h.model.handleIncoming("geo:13.01,77.58")
        let item = try #require(h.model.inbox.items.first)
        h.wait()
        h.model.replaceDestination(with: item.id)
        let answer = try #require(h.spy.pendingRoute)
        let handle = try #require(h.spy.preparedHandle)
        #expect(h.model.inbox.item(item.id)?.status == .accepted)
        switch ending {
        case .failure: answer(.failure(.network))
        case .timeout: h.timers.advance(by: .seconds(30))
        case .cancel: h.model.cancelRouteOperation()
        case .stop: h.model.stopNavigation()
        case .arrival: h.emit(.arrived, session: activeSession)
        case .commitFailure:
            h.spy.commitSucceeds = false
            answer(.success(h.spy.options))
            #expect(h.spy.discarded.contains(handle))
        }
        #expect(h.model.inbox.item(item.id)?.status == .pending)
        if ending != .commitFailure && ending != .failure {
            answer(.success(h.spy.options))
            #expect(h.spy.discarded.contains(handle))
            #expect(h.spy.committed.count == 1)
        }
    }

    @Test func failedAddedStopReturnsItsInboxItem() throws {
        let h = RideHarness()
        h.startRide()
        h.model.handleIncoming("geo:13.01,77.58")
        let item = try #require(h.model.inbox.items.first)
        let coordinate = try #require(item.coordinate)
        h.wait()
        h.model.addStop(RideDestination(coordinate: coordinate, label: "Fuel", provenance: .shared), inboxItem: item.id)
        h.spy.pendingRoute?(.failure(.network))
        #expect(h.model.inbox.item(item.id)?.status == .pending)
        #expect(h.model.ride?.itinerary.stop == nil)
    }

    @Test func supersededReplacementCannotAffectTheNewRequest() throws {
        let h = RideHarness()
        h.startRide()
        h.model.handleIncoming("geo:13.01,77.58")
        let item = try #require(h.model.inbox.items.first)
        h.wait()
        h.model.replaceDestination(with: item.id)
        let oldAnswer = try #require(h.spy.pendingRoute)
        let oldHandle = try #require(h.spy.preparedHandle)
        h.model.cancelRouteOperation()
        h.wait()
        h.model.replaceDestination(with: item.id)
        let newAnswer = try #require(h.spy.pendingRoute)
        oldAnswer(.success(h.spy.options))
        #expect(h.spy.discarded.contains(oldHandle))
        #expect(h.model.inbox.item(item.id)?.status == .accepted)
        #expect(h.model.routeOperation == .preparing(.replacement))
        newAnswer(.success(h.spy.options))
        #expect(h.model.inbox.item(item.id) == nil && h.spy.committed.count == 2)
    }

    @Test func replacementAfterArrivalIsRejected() throws {
        let h = RideHarness()
        h.startRide()
        h.model.handleIncoming("geo:13.01,77.58")
        let item = try #require(h.model.inbox.items.first)
        h.emit(.arrived)
        h.wait()
        h.model.replaceDestination(with: item.id)
        #expect(h.spy.requests.count == 1)
        #expect(h.model.inbox.item(item.id)?.status == .pending)
        #expect(h.model.routeOperation == .failed(.replacement, "You've arrived. End this ride, then start a new one from there."))
    }

    @Test func replacementStartsANewSessionAndConsumesTheItem() throws {
        let h = RideHarness()
        h.startRide()
        let oldSession = h.session
        h.model.handleIncoming("geo:13.01,77.58")
        let item = try #require(h.model.inbox.items.first)
        h.wait()
        h.model.replaceDestination(with: item.id)
        let newSession = try #require(h.spy.requests.last?.session)
        #expect(newSession != oldSession)
        h.spy.pendingRoute?(.success(h.spy.options))
        #expect(h.spy.committed.count == 2)
        #expect(h.model.inbox.item(item.id) == nil)
        h.emit(session: oldSession)
        #expect(h.model.guidance == nil)
        h.emit(session: newSession)
        #expect(h.model.guidance?.session == newSession)
    }

    @Test func failedRerouteCommitDiscardsItsHandle() throws {
        let h = RideHarness()
        h.startRide()
        h.wait()
        h.model.requestReroute()
        let handle = try #require(h.spy.preparedHandle)
        h.spy.commitSucceeds = false
        h.spy.pendingReroute?(.success(()))
        #expect(h.spy.discarded.contains(handle))
        #expect(h.spy.committed.count == 1)
    }

    @Test(arguments: ["reroute", "skip", "faster"]) func theOldTurnGoesWithItsRoute(_ change: String) throws {
        let h = RideHarness()
        h.startRide(stop: h.fuel)
        if change == "faster" {
            h.wait(299)
            h.emit()
            h.wait(1)
            try #require(h.spy.checks.last).answer(RouteCheck(offer: FasterRouteOffer(
                handle: PreparedRouteHandle(id: UUID()), option: h.spy.options[1], savedSeconds: 400, forkAlong: 5_000)))
        } else {
            h.wait()
        }
        h.emit(metres: 300)
        #expect(h.model.health.directionEligible && h.model.guidance?.step?.distanceMetres == 300)
        switch change {
        case "reroute":
            h.model.requestReroute()
            h.spy.pendingReroute?(.success(()))
        case "skip":
            h.model.skipStop()
            h.spy.pendingRoute?(.success(h.spy.options))
        default: h.model.takeFasterRoute()
        }
        #expect(h.model.isRiding && h.model.guidance == nil && !h.model.health.directionEligible, "until something is known about the new route")
        #expect(h.model.navigationState == .preview)
    }

    /// iOS starts an activity only while the app is open, and a stop can be skipped from the Lock Screen.
    @Test func aChangedStopKeepsTheActivityAndShowsTheNewTarget() async {
        let sink = FakeActivitySink()
        let h = RideHarness(activities: sink)
        h.startRide()
        h.emit(metres: 300)
        h.wait()
        h.model.addStop(RideDestination(coordinate: h.fuel.coordinate, label: "Fuel", provenance: .manual))
        h.spy.pendingRoute?(.success(h.spy.options))
        await h.model.liveActivity.settle()
        #expect(sink.updatedStates.last?.destination == "Fuel" && sink.updatedStates.last?.headline == "Starting…", "no turn of the old route")
        h.wait()
        h.model.skipStop()
        h.spy.pendingRoute?(.success(h.spy.options))
        h.emit(metres: 200)
        await h.model.liveActivity.settle()
        #expect(sink.updatedStates.last?.destination == "Office" && sink.updatedStates.last?.headline == "200 m")
        #expect(sink.calls.filter { if case .start = $0 { true } else { false } } == [.start("Office")] && !sink.calls.contains(.end))
    }

    @Test func simulationRecoveryDoesNotClearPendingStart() throws {
        let storage = TestStorage.directory()
        let defaults = UserDefaults(suiteName: "RideOperationAudit-\(UUID())")!
        let first = RideHarness(storage: storage, defaults: defaults)
        first.model.recovery.setEnabled(true)
        let context = try #require(RideContext(itinerary: Itinerary(final: RideDestination(
            coordinate: first.office, label: "Office", provenance: .manual)), preferences: RoutePreferences()))
        first.model.recovery.recordPendingStart(context, reason: "initial", now: first.clock.wallNow)
        let restarted = RideHarness(storage: storage, defaults: defaults)
        let before = restarted.model.recovery.journal
        #expect(before.pendingStart != nil)
        restarted.model.setSimulationMode(true)
        restarted.model.resumeRecovery()
        #expect(restarted.model.recovery.journal == before)
        #expect(restarted.model.recoveryOffer != nil && restarted.spy.requests.isEmpty)
        #expect(RideHarness(storage: storage, defaults: defaults).model.recovery.journal == before)
    }

    @Test func aResumeThatFailsLeavesTheNewDestinationForNextTime() throws {
        let storage = TestStorage.directory()
        let defaults = UserDefaults(suiteName: "RideOperationAudit-\(UUID())")!
        let first = RideHarness(storage: storage, defaults: defaults)
        first.model.recovery.setEnabled(true)
        first.model.history.setEnabled(true)
        first.model.tracks.setEnabled(true)
        let context = try #require(RideContext(itinerary: Itinerary(final: RideDestination(
            coordinate: first.office, label: "Office", provenance: .manual)), preferences: RoutePreferences()))
        first.model.recovery.recordPendingStart(context, reason: "initial", now: first.clock.wallNow)
        let restarted = RideHarness(storage: storage, defaults: defaults)
        restarted.model.resumeRecovery()
        restarted.spy.pendingRoute?(.failure(.network))
        let again = RideHarness(storage: storage, defaults: defaults)
        #expect(again.model.recoveryOffer != nil)
        again.model.resumeRecovery()
        again.spy.pendingRoute?(.success(again.spy.options))
        again.model.startNavigation()
        #expect(again.model.isRiding && again.model.recovery.journal.pendingStart == nil)
        #expect(again.model.history.isRecording && again.model.tracks.isRecording)
    }

    @Test func aGapWithoutAMeasurementHasItsOwnWake() {
        let h = RideHarness()
        h.startRide()
        h.spy.onSnapshot?(NavigationSnapshot(session: h.session, generation: RouteGeneration(0),
                                             observedAt: h.clock.now, state: .noLocation))
        #expect(h.model.guidance?.state == .noLocation)
        #expect(h.model.health.items.contains { $0.kind == .position })
        h.speech.finish()
        h.wait(9)
        #expect(!h.speech.texts.contains { $0.contains("paused until GPS") })
        let wakes = h.model.counters.wakes
        h.wait(2)
        #expect(h.model.counters.wakes > wakes)
        #expect(h.speech.texts.filter { $0.contains("paused until GPS") }.count == 1, "\(h.speech.texts)")
    }

    @Test(arguments: [true, false]) func stoppingRetiresTheSessionBeforeTheProvider(_ atStop: Bool) {
        let h = RideHarness()
        h.startRide(stop: atStop ? h.fuel : nil)
        h.spy.onStop = { [weak h] in
            guard let h else { return }
            #expect(h.model.coordinator.session == nil)
            h.emit(.stopped)
        }
        if atStop { h.emit(.arrived) } else { h.model.stopNavigation() }
        #expect(h.spy.stops == 1)
        if atStop { #expect(h.spy.cancelledLegs > 0) }
    }

    @Test func memoryPressureReleasesTheRouterWithoutEndingTheRide() {
        let router = OnDeviceRouter(engine: FakeRouteEngine(), packs: FakePacks(), executor: .immediate)
        let h = RideHarness(onDeviceRouter: router)
        h.startRide()
        #expect(router.state == .ready)
        NotificationCenter.default.post(name: UIApplication.didReceiveMemoryWarningNotification, object: nil)
        #expect(router.state == .idle && h.model.isRiding)
        router.warmUp()
        #expect(router.state == .ready)
    }

    @Test func diagnosticStatusEndsBeforeRiding() {
        let h = RideHarness()
        h.model.customStatusEnabled = true
        h.startRide()
        #expect(!h.model.customStatusEnabled)
    }

    @Test(arguments: [true, false]) func abandonedInitialRouteReleasesItsInboxItem(_ cancel: Bool) throws {
        let h = RideHarness()
        h.model.handleIncoming("geo:12.95,77.58")
        let item = try #require(h.model.inbox.items.first)
        h.model.confirmDestination(label: "Fuel", saveAsFavourite: false)
        if cancel { h.model.cancelRouteOperation() } else {
            h.spy.pendingRoute?(.failure(.network))
            h.model.propose(h.office)
        }
        #expect(h.model.inbox.item(item.id)?.status == .pending)
    }

    @Test func aLinkThatGrowsBeyondTheLimitWhenEscapedIsDiscarded() {
        let h = RideHarness()
        let text = "https://maps.app.goo.gl/" + String(repeating: "é", count: 1_000)
        let handoff = ShareInbox(folder: h.storage, board: UUID().uuidString)
        #expect(handoff.put(text) == .kept)
        h.model.checkShareInbox(handoff)
        #expect(h.model.linkMessage == "That link is too long to keep.")
        #expect(handoff.peek().isEmpty)
    }

    @Test func preferencesChangedDuringARequestApplyToThePreview() {
        let h = RideHarness()
        h.model.propose(h.office)
        h.model.confirmDestination(label: "Office", saveAsFavourite: nil)
        h.model.routePreferences.avoidTolls = true
        h.spy.pendingRoute?(.success(h.spy.options))
        h.wait(4)
        #expect(h.spy.requests.last?.preferences.avoidTolls == true)
    }

    @Test func linkExpansionIsDeduplicatedAndDoesNotOverwriteNewerMessages() async throws {
        let h = RideHarness()
        var calls = 0
        var continuation: CheckedContinuation<URL?, Never>?
        h.model.links.expand = { _ in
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
        h.model.links.expand = { _ in await withCheckedContinuation { continuation = $0 } }
        h.model.handleIncoming("https://maps.app.goo.gl/abc")
        let id = try #require(h.model.inbox.items.first?.id)
        for _ in 0..<100 where continuation == nil { await Task.yield() }
        h.startRide()
        h.model.handleIncoming("nothing in here")
        h.wait(10)
        #expect(h.model.linkMessage == nil, "news of something else goes away, also while the link is still being read")
        continuation?.resume(returning: URL(string: "https://maps.apple.com/?ll=12.95,77.58&q=Fuel"))
        for _ in 0..<100 where h.model.inbox.item(id)?.coordinate == nil { await Task.yield() }
        #expect(h.model.linkMessage == nil)
        #expect(h.model.isRiding && h.model.inbox.item(id)?.status == .pending)
    }
}
