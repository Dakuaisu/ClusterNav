import CarPlay
import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
private final class DefaultCrashActionDelegate: CarPlaySurfaceDelegate {
    var cancellations = 0
    func showDestinations() {}
    func selectDestination(_ destination: CarPlayDestination) {}
    func previewRoute(_ id: RouteOption.ID) {}
    func startRoute(_ id: RouteOption.ID) {}
    func cancelRoute() { cancellations += 1 }
}

@MainActor
private final class FakeCarPlaySurface: CarPlaySurface {
    weak var delegate: (any CarPlaySurfaceDelegate)?
    var roots = 0
    var previews: [CarPlayTrip] = []
    var trips: [CarPlayTrip] = []
    var guidance: NavigationSnapshot?
    var guidanceUpdates = 0
    var ended: [Bool] = []
    var alerts: [(text: String, urgent: Bool)] = []
    var crash: CompanionCrashAlert?
    var mapFix: LocationSample?
    var renders = 0
    var mapPreview = false
    var sections: [CarPlayPlaceSection] = []
    var cancelEnabled = false
    var holdsRoot = false
    var rootCompletion: ((Bool) -> Void)?
    var holdsCurrentAlerts = false
    var queuedAlerts: [(urgent: Bool, currentText: () -> String?)] = []

    func installRoot(completion: @escaping (Bool) -> Void) {
        roots += 1
        if holdsRoot { rootCompletion = completion } else { completion(true) }
    }
    func setControls(placesEnabled: Bool, cancelEnabled: Bool) { self.cancelEnabled = cancelEnabled }
    func showPlaces(_ sections: [CarPlayPlaceSection]) { self.sections = sections }
    func showPreview(_ trip: CarPlayTrip) { previews.append(trip) }
    func hidePreview() {}
    func beginGuidance(_ trip: CarPlayTrip) { trips.append(trip) }
    func updateGuidance(_ snapshot: NavigationSnapshot?, symbolName: String?) {
        guidance = snapshot
        guidanceUpdates += 1
    }
    func endGuidance(arrived: Bool) { ended.append(arrived) }
    func showNavigationAlert(_ text: String, urgent: Bool) { alerts.append((text, urgent)) }
    func showNavigationAlert(urgent: Bool, currentText: @escaping () -> String?) {
        if holdsCurrentAlerts { queuedAlerts.append((urgent, currentText)) }
        else if let text = currentText() { showNavigationAlert(text, urgent: urgent) }
    }
    func revalidateNavigationAlerts() { queuedAlerts.removeAll { $0.currentText() == nil } }
    func flushCurrentAlerts() {
        let queued = queuedAlerts
        queuedAlerts = []
        for alert in queued {
            if let text = alert.currentText() { showNavigationAlert(text, urgent: alert.urgent) }
        }
    }
    func updateCrashAlert(_ alert: CompanionCrashAlert?) { crash = alert }
    func renderMap(_ content: CarPlayMapContent) { mapFix = content.fix; mapPreview = content.isPreview; renders += 1 }
}

@MainActor
struct CarPlayCoordinatorTests {
    private func settle() async { for _ in 0..<30 { await Task.yield() } }

    private func activeCrash() throws -> (RideHarness, FakeCarPlaySurface, CarPlayCoordinator, CompanionCrashAlert) {
        let h = RideHarness()
        h.model.crashWatch.setEnabled(true)
        h.startRide()
        h.emit()
        let surface = FakeCarPlaySurface()
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        h.model.crashWatch.possibleCrash()
        let incident = try #require(h.model.crashWatch.incident)
        let alert = try #require(surface.crash)
        #expect(!incident.rehearsal && alert.id == incident.id && incident.phase == .countdown)
        return (h, surface, coordinator, alert)
    }

    @Test func crashAlertOkayAcknowledgesTheDisplayedIncident() throws {
        let (h, surface, coordinator, crash) = try activeCrash()
        let alert = CarPlayTemplateSurface.makeNavigationAlert(text: crash.text, crashID: crash.id, delegate: surface.delegate) { _ in }
        #expect(alert.primaryAction.title == "I'm OK")
        alert.primaryAction.handler(alert.primaryAction)
        #expect(h.model.crashWatch.incident == nil)
        #expect(h.model.companion.state.crash == nil)
        coordinator.disconnect()
    }

    @Test func crashAlertHideKeepsTheCountdownRunning() throws {
        let (h, surface, coordinator, crash) = try activeCrash()
        var hidden: UUID?
        let alert = CarPlayTemplateSurface.makeNavigationAlert(text: crash.text, crashID: crash.id, delegate: surface.delegate) { hidden = $0 }
        let hide = try #require(alert.secondaryAction)
        #expect(hide.title == "Hide")
        #expect(alert.subtitleVariants.contains("Hide does not stop the countdown."))
        hide.handler(hide)
        #expect(hidden == crash.id && h.model.crashWatch.incident?.id == crash.id)
        h.timers.advance(by: .seconds(1))
        #expect(h.model.crashWatch.incident?.remainingSeconds == 29)
        var queue = CarPlayAlertQueue()
        #expect(CarPlayTemplateSurface.nextAlert(crash: h.model.companion.state.crash, suppressed: hidden, alerts: &queue)?.id == nil)
        h.timers.advance(by: .seconds(29))
        #expect(h.model.crashWatch.incident?.id == crash.id && h.model.crashWatch.incident?.phase == .emergency)
        coordinator.disconnect()
    }

    @Test func anExpiredCrashAlertAsksToCheckOnlyWhenSafe() async throws {
        let (h, surface, coordinator, _) = try activeCrash()
        h.timers.advance(by: .seconds(30))
        await settle()
        #expect(surface.crash?.text == "Possible crash. Check the phone when safe for emergency options.")
        coordinator.disconnect()
    }

    @Test func connectingInAnEmergencyUsesSafeWordingEvenAfterEndingTheRide() async throws {
        let (h, _, original, crash) = try activeCrash()
        original.disconnect()
        h.timers.advance(by: .seconds(30))
        let surface = FakeCarPlaySurface()
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        #expect(surface.crash?.text == "Possible crash. Check the phone when safe for emergency options.")
        h.model.stopNavigation()
        await settle()
        #expect(surface.crash?.id == crash.id)
        coordinator.acknowledgeCrash(crash.id)
        #expect(h.model.crashWatch.incident == nil)
        coordinator.disconnect()
    }

    @Test func addingAStopReplacesTheCarPlayTrip() async throws {
        let h = RideHarness()
        h.spy.riddenLine = (try #require(RouteLine(points: [h.spy.origin, h.office], seconds: 1_200)), 0)
        h.startRide()
        h.emit()
        let surface = FakeCarPlaySurface()
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        h.wait()
        h.model.addStop(RideDestination(coordinate: h.fuel.coordinate, label: "Fuel", provenance: .manual))
        h.spy.pendingRoute?(.success(h.spy.options))
        await settle()
        #expect(surface.trips.last?.destination == h.fuel.coordinate && surface.ended == [false])
        coordinator.disconnect()
    }

    @Test func staleCrashAlertCannotAcknowledgeANewerIncident() throws {
        let (h, surface, coordinator, first) = try activeCrash()
        let stale = CarPlayTemplateSurface.makeNavigationAlert(text: first.text, crashID: first.id, delegate: surface.delegate) { _ in }
        h.model.crashWatch.okay(first.id)
        h.model.crashWatch.possibleCrash()
        let second = try #require(h.model.crashWatch.incident)
        #expect(second.id != first.id)
        stale.primaryAction.handler(stale.primaryAction)
        #expect(h.model.crashWatch.incident?.id == second.id)
        h.timers.advance(by: .seconds(1))
        #expect(h.model.crashWatch.incident?.remainingSeconds == 29)
        let current = CarPlayTemplateSurface.makeNavigationAlert(text: "Possible crash", crashID: second.id, delegate: surface.delegate) { _ in }
        current.primaryAction.handler(current.primaryAction)
        #expect(h.model.crashWatch.incident == nil)
        coordinator.disconnect()
    }

    @Test func crashCountdownUpdatesKeepTheHideExplanation() throws {
        let (_, surface, coordinator, crash) = try activeCrash()
        let alert = CarPlayTemplateSurface.makeNavigationAlert(text: crash.text, crashID: crash.id, delegate: surface.delegate) { _ in }
        CarPlayTemplateSurface.updateCrashNavigationAlert(alert, text: "Possible crash. Alert in 29 seconds.")
        #expect(alert.titleVariants == ["Possible crash. Alert in 29 seconds."])
        #expect(alert.subtitleVariants.contains("Hide does not stop the countdown."))
        coordinator.disconnect()
    }

    @Test func disconnectedCarPlayCannotAcknowledgeTheDisplayedIncident() throws {
        let (h, surface, coordinator, crash) = try activeCrash()
        let alert = CarPlayTemplateSurface.makeNavigationAlert(text: crash.text, crashID: crash.id, delegate: surface.delegate) { _ in }
        coordinator.disconnect()
        alert.primaryAction.handler(alert.primaryAction)
        #expect(h.model.crashWatch.incident?.id == crash.id)
        h.timers.advance(by: .seconds(1))
        #expect(h.model.crashWatch.incident?.remainingSeconds == 29)
    }

    @Test func ordinaryNavigationAlertsKeepTheirDismissAction() {
        let alert = CarPlayTemplateSurface.makeNavigationAlert(text: "Traffic ahead", crashID: nil, delegate: nil) { _ in }
        #expect(alert.primaryAction.title == "Dismiss" && alert.secondaryAction == nil && alert.duration == 8)
    }

    @Test func delegatesWithoutCrashHandlingUseANoOpDefault() {
        let delegate = DefaultCrashActionDelegate()
        let alert = CarPlayTemplateSurface.makeNavigationAlert(text: "Possible crash", crashID: UUID(), delegate: delegate) { _ in }
        alert.primaryAction.handler(alert.primaryAction)
        #expect(delegate.cancellations == 0)
    }

    @Test func aColdConnectionCreatesTheRootWithoutStartingARide() {
        let h = RideHarness()
        let surface = FakeCarPlaySurface()
        var made = 0
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { made += 1; return h.model }
        #expect(made == 1 && surface.roots == 1 && surface.delegate != nil)
        #expect(h.spy.routeRequests == 0 && h.spy.started == 0 && !h.model.isRiding)
        coordinator.disconnect()
        #expect(surface.delegate == nil && h.spy.stops == 0)
    }

    @Test func aLateRootCompletionCannotReviveADisconnectedSurface() throws {
        let h = RideHarness()
        h.spy.riddenLine = (try #require(RouteLine(points: [h.spy.origin, h.office], seconds: 1_200)), 0)
        h.startRide()
        let surface = FakeCarPlaySurface()
        surface.holdsRoot = true
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        #expect(surface.roots == 1 && surface.trips.isEmpty)
        coordinator.disconnect()
        surface.rootCompletion?(true)
        #expect(surface.delegate == nil && surface.trips.isEmpty && h.model.isRiding && h.spy.stops == 0)
    }

    @Test func anExistingRideAppearsAfterTheRootIsReady() throws {
        let h = RideHarness()
        h.spy.riddenLine = (try #require(RouteLine(points: [h.spy.origin, h.office], seconds: 1_200)), 0)
        h.startRide()
        let surface = FakeCarPlaySurface()
        surface.holdsRoot = true
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        #expect(surface.trips.isEmpty)
        surface.rootCompletion?(true)
        #expect(surface.trips.count == 1 && h.spy.started == 1)
        coordinator.disconnect()
    }

    @Test func cancellationWhileTheRootIsPendingStopsWithoutRenderingEarly() throws {
        let h = RideHarness()
        h.spy.riddenLine = (try #require(RouteLine(points: [h.spy.origin, h.office], seconds: 1_200)), 0)
        h.startRide()
        let surface = FakeCarPlaySurface()
        surface.holdsRoot = true
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        coordinator.cancelRoute()
        #expect(!h.model.isRiding && h.spy.stops == 1 && surface.renders == 0)
        surface.rootCompletion?(true)
        #expect(surface.trips.isEmpty)
        coordinator.disconnect()
    }

    @Test func duplicateRootCompletionDoesNotDuplicateAlertObservers() throws {
        let h = RideHarness()
        h.spy.riddenLine = (try #require(RouteLine(points: [h.spy.origin, h.office], seconds: 1_200)), 0)
        h.startRide()
        h.emit()
        let surface = FakeCarPlaySurface()
        surface.holdsRoot = true
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        surface.rootCompletion?(true)
        surface.rootCompletion?(true)
        let call = CompanionCall(id: UUID(), text: "Ravi needs help")
        h.model.companion.update(session: h.session, generation: RouteGeneration(0), snapshot: h.model.guidance, at: h.clock.now,
                                 eligible: true, bend: nil, calls: [call], weather: [])
        #expect(surface.alerts.filter { $0.text == call.text }.count == 1)
        coordinator.disconnect()
    }

    @Test func connectingDuringARideShowsAnAlreadyActiveGroupSOS() throws {
        let relay = FakeRelay()
        let h = RideHarness(relay: relay)
        let friend = RideHarness(relay: relay)
        h.model.group.name = "Asha"
        friend.model.group.name = "Ravi"
        h.spy.riddenLine = (try #require(RouteLine(points: [h.spy.origin, h.office], seconds: 1_200)), 0)
        h.startRide()
        h.emit()
        h.model.startGroup()
        friend.model.joinGroup(try #require(h.model.group.membership?.invite))
        friend.model.group.say(.help)
        #expect(!h.model.companion.state.calls.isEmpty)
        let surface = FakeCarPlaySurface()
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        #expect(surface.alerts.contains { $0.text == "Ravi: needs help" && $0.urgent })
        coordinator.disconnect()
    }

    @Test func endingGuidanceWithoutLeavingTheGroupKeepsItsCallUntilWithdrawn() throws {
        let relay = FakeRelay(), h = RideHarness(relay: relay), friend = RideHarness(relay: relay)
        h.model.group.name = "Asha"
        friend.model.group.name = "Ravi"
        h.startRide()
        h.emit()
        h.model.startGroup()
        friend.model.joinGroup(try #require(h.model.group.membership?.invite))
        let surface = FakeCarPlaySurface()
        surface.holdsCurrentAlerts = true
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        friend.model.group.say(.help)
        let call = try #require(surface.queuedAlerts.first?.currentText)
        h.model.stopNavigation(keepingGroup: true)
        #expect(call() == "Ravi: needs help")
        friend.model.group.say(.allGood)
        #expect(call() == nil)
        coordinator.disconnect()
    }

    @Test func anIdleMapClearsItsPositionExactlyWhenTheFixExpires() {
        let h = RideHarness()
        let sample = LocationSample(coordinate: h.office, horizontalAccuracy: 5, timestamp: h.clock.wallNow)
        h.spy.lastFix = AdmittedFix(sample: sample, measuredAt: h.clock.now, expiresAt: h.clock.now + .seconds(5))
        let surface = FakeCarPlaySurface()
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        #expect(surface.mapFix == sample)
        h.timers.advance(by: .seconds(5))
        #expect(surface.mapFix == nil)
        coordinator.disconnect()
    }

    @Test func anInaccurateOrFutureFixIsNotDrawnAsAnExactPosition() {
        for (accuracy, measured) in [(80.0, 0), (5.0, 1)] {
            let h = RideHarness()
            let sample = LocationSample(coordinate: h.office, horizontalAccuracy: accuracy, timestamp: h.clock.wallNow)
            h.spy.lastFix = AdmittedFix(sample: sample, measuredAt: h.clock.now + .seconds(measured),
                                        expiresAt: h.clock.now + .seconds(5))
            let surface = FakeCarPlaySurface()
            let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
            #expect(surface.mapFix == nil)
            coordinator.disconnect()
        }
    }

    @Test func cancellationBeforeARouteAnswerIgnoresTheLateAnswer() async {
        let h = RideHarness()
        let surface = FakeCarPlaySurface()
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        coordinator.selectDestination(.place(Favourite(label: "Office", coordinate: h.office)))
        let late = h.spy.pendingRoute
        #expect(h.spy.routeRequests == 1)
        coordinator.cancelRoute()
        #expect(h.model.stage == .choosing && h.spy.cancelled.count == 1)
        late?(.success(h.spy.options))
        await settle()
        #expect(surface.previews.isEmpty && h.spy.started == 0 && !h.model.isRiding)
        coordinator.disconnect()
    }

    @Test func cancellationDuringStartDoesNotLetTheLatePositionStartGuidance() async throws {
        let h = RideHarness()
        h.spy.line = [h.spy.origin, h.office]
        let surface = FakeCarPlaySurface()
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        coordinator.selectDestination(.place(Favourite(label: "Office", coordinate: h.office)))
        h.spy.pendingRoute?(.success(h.spy.options))
        await settle()
        #expect(surface.previews.last?.choices.count == 2)
        h.model.selectRoute(2)
        await settle()
        #expect(surface.previews.last?.choices.first?.id == 2)
        h.spy.holdStartChecks = true
        coordinator.startRoute(2)
        let late = try #require(h.spy.heldStartCheck)
        #expect(h.model.startStatus == .checking)
        coordinator.cancelRoute()
        late(.ready)
        await settle()
        #expect(h.spy.started == 0 && !h.model.isRiding && surface.trips.isEmpty)
        coordinator.disconnect()
    }

    @Test func startingAChosenRouteAndEndingItStopsTheRideAtOnce() async throws {
        let h = RideHarness()
        h.spy.line = [h.spy.origin, h.office]
        h.spy.riddenLine = (try #require(RouteLine(points: h.spy.line, seconds: 1_200)), 0)
        let surface = FakeCarPlaySurface()
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        coordinator.selectDestination(.place(Favourite(label: "Office", coordinate: h.office)))
        h.spy.pendingRoute?(.success(h.spy.options))
        await settle()
        #expect(surface.mapPreview)
        coordinator.startRoute(2)
        await settle()
        #expect(h.model.isRiding && h.spy.started == 1 && h.model.selectedRouteID == 2)
        #expect(surface.trips.count == 1 && !surface.mapPreview)
        coordinator.cancelRoute()
        #expect(!h.model.isRiding && h.model.stage == .choosing && h.spy.stops == 1)
        #expect(surface.ended == [false])
        coordinator.disconnect()
    }

    @Test func destinationListIncludesShortcutsFavouritesRecentsAndSavedRoutes() throws {
        let h = RideHarness()
        h.model.setShortcut(.home, label: "House", coordinate: h.office)
        h.model.setShortcut(.work, label: "Office", coordinate: h.fuel.coordinate)
        h.model.propose(h.fuel.coordinate, label: "Fuel")
        h.model.confirmDestination(label: "Fuel", saveAsFavourite: true)
        h.model.cancelRouteOperation()
        let file = try GPXFile.generated(points: [h.spy.origin, h.office], name: "Hills")
        #expect(h.model.routes.add(file, fallbackName: "Route", now: h.clock.wallNow) == nil)
        let route = try #require(h.model.routes.routes.first)
        let surface = FakeCarPlaySurface()
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        coordinator.showDestinations()
        #expect(surface.sections.map(\.title) == ["Shortcuts", "Favourites", "Recent", "Saved routes"])
        #expect(surface.sections[0].places.map(\.title) == ["Home", "Work"])
        #expect(surface.sections[1].places.first?.title == "Fuel" && surface.sections[2].places.first?.title == "Fuel")
        #expect(surface.sections[3].places.first?.destination == .route(SavedRouteRef(id: route.id)))
        coordinator.disconnect()
    }

    @Test func anActiveRideClearsStaleDirectionsAndSurvivesDisconnection() async throws {
        let h = RideHarness()
        h.spy.riddenLine = (try #require(RouteLine(points: [h.spy.origin, h.office], seconds: 1_200)), 0)
        h.startRide()
        let surface = FakeCarPlaySurface()
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        h.emit(metres: 800)
        await settle()
        #expect(surface.trips.count == 1 && surface.guidance?.step?.distanceMetres == 800)
        h.timers.advance(by: .seconds(5))
        await settle()
        #expect(surface.guidance == nil && surface.guidanceUpdates >= 2)
        coordinator.disconnect()
        #expect(h.model.isRiding && h.spy.stops == 0 && surface.ended == [false])
    }

    @Test func routeFailuresDoNotAskForThePhone() async {
        let h = RideHarness(), surface = FakeCarPlaySurface()
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        coordinator.selectDestination(.place(Favourite(label: "Office", coordinate: h.office)))
        h.spy.pendingRoute?(.failure(.network))
        await settle()
        #expect(surface.alerts.last?.text == "Route unavailable. Try again when stopped.")
        coordinator.disconnect()
    }

    @Test func freshnessAndReroutingClearEveryGuidanceOutput() async throws {
        let sink = FakeActivitySink(), h = RideHarness(activities: sink), surface = FakeCarPlaySurface()
        let transport = RecordingTransport(), pump = h.attachBike(transport)
        func answerDashboard() { while pump.hasWriteInFlight { pump.didCompleteWrite(on: .navigation, success: true) } }
        answerDashboard()
        let watchLink = FakeWatchLink()
        let watch = WatchCoordinator(companion: h.model.companion, clock: h.clock, crash: h.model.crashWatch, link: watchLink)
        h.spy.riddenLine = (try #require(RouteLine(points: [h.spy.origin, h.office], seconds: 1_200)), 0)
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        h.startRide()
        h.emit(metres: 250)
        h.emit(metres: 50)
        answerDashboard()
        await settle()
        await h.model.liveActivity.settle()
        #expect(h.model.health.directionEligible && surface.guidance?.step != nil)
        #expect(watchLink.snapshots.last?.guidanceIsFresh(at: h.clock.wallNow) == true)
        #expect(sink.updatedStates.last?.symbol == TurnCard.symbol(for: .turnLeft))
        #expect(transport.writes.last != TbtFrame.stop())

        for _ in 0..<4 { h.timers.advance(by: .seconds(1)); answerDashboard() }
        h.timers.advance(by: .milliseconds(999))
        answerDashboard()
        await settle()
        #expect(h.model.health.directionEligible && surface.guidance?.step != nil)
        #expect(watchLink.snapshots.last?.guidanceIsFresh(at: h.clock.wallNow) == true)
        #expect(sink.updatedStates.last?.symbol == TurnCard.symbol(for: .turnLeft))
        if case .guidance = h.model.intent {} else { Issue.record("Dashboard lost an eligible turn") }
        h.timers.advance(by: .milliseconds(1))
        await settle()
        await h.model.liveActivity.settle()
        answerDashboard()
        #expect(!h.model.health.directionEligible && surface.guidance == nil)
        if case .clear = h.model.intent {} else { Issue.record("Dashboard still has a turn after expiry") }
        #expect(transport.writes.last == TbtFrame.stop(), "the connected dashboard receives a clear")
        #expect(watchLink.snapshots.last?.guidanceIsFresh(at: h.clock.wallNow) == false)
        #expect(sink.updatedStates.last?.headline == "Guidance unavailable" && sink.updatedStates.last?.actions == nil)
        let spoken = h.speech.texts.count
        h.speech.finish()
        #expect(h.speech.texts.count == spoken, "a queued turn must not play after expiry")

        h.emit(metres: 400)
        answerDashboard()
        for _ in 0..<3 { h.timers.advance(by: .seconds(1)); answerDashboard() }
        h.model.requestReroute(.manual)
        h.spy.pendingReroute?(.success(()))
        h.emit(metres: 200, generation: 0)
        await settle()
        await h.model.liveActivity.settle()
        answerDashboard()
        #expect(h.model.companion.state.navigation == nil && surface.guidance == nil)
        #expect(watchLink.snapshots.last?.symbol == nil)
        #expect(sink.updatedStates.last?.symbol != TurnCard.symbol(for: .turnLeft) && sink.updatedStates.last?.actions == nil)
        if case .clear = h.model.intent {} else { Issue.record("Dashboard kept the replaced route's turn") }
        #expect(transport.writes.last == TbtFrame.stop(), "the old generation cannot send another arrow")
        let spokenAfterReroute = h.speech.texts.count
        h.speech.finish()
        #expect(h.speech.texts.count == spokenAfterReroute, "the replaced route must not speak later")
        h.emit(metres: 350, generation: 1)
        await settle()
        #expect(h.model.companion.state.navigation?.generation == RouteGeneration(1))
        coordinator.disconnect()
        withExtendedLifetime(watch) {}
    }

    @Test func accuracyAndFutureFixesApplyAcrossGuidanceOutputs() async throws {
        for (accuracy, future, eligible) in [(50.0, false, true), (50.1, false, false),
                                              (-1.0, false, false), (Double.nan, false, false), (5.0, true, false)] {
            let sink = FakeActivitySink(), h = RideHarness(activities: sink), surface = FakeCarPlaySurface()
            let transport = RecordingTransport(), pump = h.attachBike(transport)
            func answerDashboard() { while pump.hasWriteInFlight { pump.didCompleteWrite(on: .navigation, success: true) } }
            answerDashboard()
            let watchLink = FakeWatchLink()
            let watch = WatchCoordinator(companion: h.model.companion, clock: h.clock, crash: h.model.crashWatch, link: watchLink)
            h.spy.riddenLine = (try #require(RouteLine(points: [h.spy.origin, h.office], seconds: 1_200)), 0)
            let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
            h.startRide()
            h.emit(metres: 250)
            answerDashboard()
            h.timers.advance(by: .milliseconds(1))
            let measured = h.clock.now + (future ? .milliseconds(1) : .zero)
            let sample = LocationSample(coordinate: h.office, horizontalAccuracy: accuracy,
                                        timestamp: h.clock.wallNow.addingTimeInterval(future ? 0.001 : 0))
            let fix = AdmittedFix(sample: sample, measuredAt: measured, expiresAt: measured + .seconds(5))
            h.spy.lastFix = fix
            h.spy.onFix?(fix)
            if !eligible {
                await settle()
                await h.model.liveActivity.settle()
                answerDashboard()
                if case .clear = h.model.intent {} else { Issue.record("Dashboard retained a turn after an invalid fix") }
                #expect(transport.writes.last == TbtFrame.stop())
                #expect(surface.guidance == nil && watchLink.snapshots.last?.guidanceIsFresh(at: h.clock.wallNow) == false)
                #expect(sink.updatedStates.last?.actions == nil && sink.updatedStates.last?.symbol != TurnCard.symbol(for: .turnLeft))
            }
            h.spy.onSnapshot?(NavigationSnapshot(session: h.session, generation: RouteGeneration(0), observedAt: h.clock.now,
                                                 state: .active, step: GuidanceStep(maneuver: .turnRight, distanceMetres: 100),
                                                 remainingMetres: 4_000, remainingSeconds: 600, measurementAt: measured))
            await settle()
            await h.model.liveActivity.settle()
            answerDashboard()
            #expect(h.model.health.directionEligible == eligible, "accuracy \(accuracy), future \(future)")
            if eligible {
                #expect(surface.guidance?.step != nil && watchLink.snapshots.last?.guidanceIsFresh(at: h.clock.wallNow) == true)
                if case .guidance = h.model.intent {} else { Issue.record("Dashboard lost an eligible 50 m fix") }
            } else {
                if case .clear = h.model.intent {} else { Issue.record("Dashboard kept a turn for an invalid fix") }
                #expect(transport.writes.last == TbtFrame.stop())
                #expect(surface.guidance == nil && watchLink.snapshots.last?.guidanceIsFresh(at: h.clock.wallNow) == false)
                #expect(sink.updatedStates.last?.actions == nil && sink.updatedStates.last?.symbol != TurnCard.symbol(for: .turnLeft))
                let spoken = h.speech.texts.count
                h.speech.finish()
                #expect(h.speech.texts.count == spoken, "an ineligible fix must not release queued turn speech")
            }
            coordinator.disconnect()
            withExtendedLifetime(watch) {}
        }
    }

    @Test func arrivalFinishesOnceWithoutRestartingTheCarPlaySession() async throws {
        let h = RideHarness()
        h.spy.riddenLine = (try #require(RouteLine(points: [h.spy.origin, h.office], seconds: 1_200)), 0)
        h.startRide()
        let surface = FakeCarPlaySurface()
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        h.emit(metres: 100)
        await settle()
        h.timers.advance(by: .seconds(1))
        h.emit(.arrived)
        await settle()
        #expect(surface.trips.count == 1 && surface.ended == [true])
        coordinator.disconnect()
        #expect(surface.ended == [true])
    }

    @Test func connectingAfterConfirmedArrivalFinishesTheTripOnce() throws {
        let h = RideHarness()
        h.spy.riddenLine = (try #require(RouteLine(points: [h.spy.origin, h.office], seconds: 1_200)), 0)
        h.startRide()
        h.emit(metres: 100)
        h.timers.advance(by: .seconds(1))
        h.emit(.arrived)
        let surface = FakeCarPlaySurface()
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        #expect(surface.trips.count == 1 && surface.ended == [true])
        coordinator.disconnect()
        #expect(surface.ended == [true])
    }

    @Test func arrivalBeforeRootReadinessStillFinishesTheTripOnce() throws {
        let h = RideHarness()
        h.spy.riddenLine = (try #require(RouteLine(points: [h.spy.origin, h.office], seconds: 1_200)), 0)
        h.startRide()
        let surface = FakeCarPlaySurface()
        surface.holdsRoot = true
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        h.emit(metres: 100)
        h.timers.advance(by: .seconds(1))
        h.emit(.arrived)
        surface.rootCompletion?(true)
        #expect(surface.trips.count == 1 && surface.ended == [true])
        coordinator.disconnect()
        #expect(surface.ended == [true])
    }

    @Test func aCurrentGroupSOSCanStillAppearAfterConfirmedArrival() throws {
        let h = RideHarness()
        h.spy.riddenLine = (try #require(RouteLine(points: [h.spy.origin, h.office], seconds: 1_200)), 0)
        h.startRide()
        h.emit(metres: 100)
        let surface = FakeCarPlaySurface()
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        h.timers.advance(by: .seconds(1))
        h.emit(.arrived)
        #expect(surface.ended == [true])
        let call = CompanionCall(id: UUID(), text: "Ravi needs help")
        let snapshot = try #require(h.model.companion.state.navigation)
        h.model.companion.update(session: h.session, generation: RouteGeneration(0), snapshot: snapshot, at: h.clock.now,
                                 eligible: true, bend: nil, calls: [call], weather: [])
        #expect(surface.alerts.contains { $0.text == call.text && $0.urgent })
        coordinator.disconnect()
    }

    @Test func trafficDelayIsForwardedAsARoutineNavigationAlert() async throws {
        let h = RideHarness()
        h.spy.riddenLine = (try #require(RouteLine(points: [h.spy.origin, h.office], seconds: 1_200)), 0)
        h.model.looksForFasterRoutes = false
        h.startRide()
        let surface = FakeCarPlaySurface()
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        for (seconds, metres) in [(3_600.0, 60_000.0), (3_420, 55_000), (3_240, 50_000), (3_060, 45_000)] {
            h.wait(299)
            h.emit()
            h.wait(1)
            try #require(h.spy.checks.last).answer(RouteCheck(left: .init(seconds: seconds, metres: metres)))
        }
        await settle()
        #expect(h.model.trafficDelay != nil)
        #expect(surface.alerts.contains { $0.text.contains("Traffic ahead") && !$0.urgent })
        coordinator.disconnect()
    }

    @Test func urgentAlertsAndChangingCrashCountdownReachTheSurface() async throws {
        let h = RideHarness()
        h.spy.riddenLine = (try #require(RouteLine(points: [h.spy.origin, h.office], seconds: 1_200)), 0)
        h.startRide()
        h.emit(metres: 800)
        let surface = FakeCarPlaySurface()
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        h.timers.advance(by: .seconds(1))
        let now = h.clock.now
        let snapshot = NavigationSnapshot(session: h.session, generation: RouteGeneration(0), observedAt: now, state: .active,
                                          step: GuidanceStep(maneuver: .turnLeft, distanceMetres: 700, sequence: 1),
                                          remainingMetres: 3_900, measurementAt: now)
        let bend = SharpBend(isLeft: true, isHairpin: false, distanceMetres: 50, isHeavy: true, along: 900)
        let call = CompanionCall(id: UUID(), text: "Ravi needs help")
        let id = UUID()
        let crash = CompanionCrashAlert(id: id, text: "Crash alert: 10 seconds")
        h.model.companion.update(session: h.session, generation: RouteGeneration(0), snapshot: snapshot, at: now,
                                 eligible: true, bend: bend, calls: [call], weather: [.rain], crash: crash)
        #expect(surface.alerts.contains { $0.text == call.text && $0.urgent })
        #expect(surface.alerts.contains { $0.text.contains("Sharp bend") && $0.urgent })
        #expect(surface.alerts.contains { $0.text.contains("Rain") && !$0.urgent })
        #expect(surface.crash == crash)
        let next = CompanionCrashAlert(id: id, text: "Crash alert: 9 seconds")
        h.model.companion.update(session: h.session, generation: RouteGeneration(0), snapshot: snapshot, at: now,
                                 eligible: true, bend: bend, calls: [call], weather: [.rain], crash: next)
        await settle()
        #expect(surface.crash == next)
        h.model.companion.update(session: h.session, generation: RouteGeneration(0), snapshot: snapshot, at: now,
                                 eligible: true, bend: bend, calls: [call], weather: [.rain])
        await settle()
        #expect(surface.crash == nil)
        coordinator.disconnect()
    }

    @Test func queuedBendAndSOSAreDiscardedWhenNoLongerCurrent() throws {
        let h = RideHarness()
        h.spy.riddenLine = (try #require(RouteLine(points: [h.spy.origin, h.office], seconds: 1_200)), 0)
        h.startRide()
        h.emit()
        let surface = FakeCarPlaySurface()
        surface.holdsCurrentAlerts = true
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        h.timers.advance(by: .seconds(1))
        let now = h.clock.now
        let snapshot = NavigationSnapshot(session: h.session, generation: RouteGeneration(0), observedAt: now, state: .active,
                                          step: GuidanceStep(maneuver: .turnLeft, distanceMetres: 700, sequence: 1), measurementAt: now)
        let bend = SharpBend(isLeft: true, isHairpin: false, distanceMetres: 50, isHeavy: true, along: 900)
        let call = CompanionCall(id: UUID(), text: "Ravi needs help")
        h.model.companion.update(session: h.session, generation: RouteGeneration(0), snapshot: snapshot, at: now,
                                 eligible: true, bend: bend, calls: [call], weather: [])
        #expect(surface.queuedAlerts.count == 2)
        h.model.companion.update(session: h.session, generation: RouteGeneration(0), snapshot: snapshot, at: now,
                                 eligible: true, bend: nil, calls: [], weather: [])
        surface.flushCurrentAlerts()
        #expect(!surface.alerts.contains { $0.text == call.text || $0.text.contains("Sharp bend") })
        coordinator.disconnect()
    }

    @Test func queuedAlertsUseTheCurrentBendDistanceAndSOSName() throws {
        let h = RideHarness()
        h.spy.riddenLine = (try #require(RouteLine(points: [h.spy.origin, h.office], seconds: 1_200)), 0)
        h.startRide()
        h.emit()
        let surface = FakeCarPlaySurface()
        surface.holdsCurrentAlerts = true
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        let id = UUID()
        for (second, distance, name) in [(1, 50, "Ravi needs help"), (2, 20, "Ravi S needs help")] {
            h.timers.advance(by: .seconds(1))
            let now = h.clock.now
            let snapshot = NavigationSnapshot(session: h.session, generation: RouteGeneration(0), observedAt: now, state: .active,
                                              step: GuidanceStep(maneuver: .turnLeft, distanceMetres: 700 - second, sequence: 1), measurementAt: now)
            let bend = SharpBend(isLeft: true, isHairpin: false, distanceMetres: distance, isHeavy: true, along: 900)
            h.model.companion.update(session: h.session, generation: RouteGeneration(0), snapshot: snapshot, at: now,
                                     eligible: true, bend: bend, calls: [CompanionCall(id: id, text: name)], weather: [])
        }
        #expect(surface.queuedAlerts.count == 2)
        surface.flushCurrentAlerts()
        #expect(surface.alerts.contains { $0.text == "Ravi S needs help" })
        #expect(surface.alerts.contains { $0.text.contains(Format.distance(20)) })
        coordinator.disconnect()
    }

    @Test func aQueuedGroupSOSSharesTheRideSessionAcrossReroutes() throws {
        let h = RideHarness()
        h.spy.riddenLine = (try #require(RouteLine(points: [h.spy.origin, h.office], seconds: 1_200)), 0)
        h.startRide()
        h.emit()
        let surface = FakeCarPlaySurface()
        surface.holdsCurrentAlerts = true
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        let id = UUID()
        let call = CompanionCall(id: id, text: "Ravi needs help")
        h.model.companion.update(session: h.session, generation: RouteGeneration(0), snapshot: nil, at: h.clock.now,
                                 eligible: true, bend: nil, calls: [call], weather: [])
        #expect(surface.queuedAlerts.count == 1)
        let renamed = CompanionCall(id: id, text: "Ravi S needs help")
        h.model.companion.update(session: h.session, generation: RouteGeneration(1), snapshot: nil, at: h.clock.now,
                                 eligible: true, bend: nil, calls: [renamed], weather: [])
        #expect(surface.queuedAlerts.count == 1)
        surface.flushCurrentAlerts()
        #expect(surface.alerts.filter { $0.text == renamed.text && $0.urgent }.count == 1)
        coordinator.disconnect()
    }

    @Test func aRerouteStillInvalidatesThePreviousRoutesQueuedBend() throws {
        let h = RideHarness()
        h.spy.riddenLine = (try #require(RouteLine(points: [h.spy.origin, h.office], seconds: 1_200)), 0)
        h.startRide()
        h.emit()
        let surface = FakeCarPlaySurface()
        surface.holdsCurrentAlerts = true
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        let bend = SharpBend(isLeft: true, isHairpin: false, distanceMetres: 50, isHeavy: true, along: 900)
        h.timers.advance(by: .seconds(1))
        let first = NavigationSnapshot(session: h.session, generation: RouteGeneration(0), observedAt: h.clock.now, state: .active,
                                       measurementAt: h.clock.now)
        h.model.companion.update(session: h.session, generation: RouteGeneration(0), snapshot: first, at: h.clock.now,
                                 eligible: true, bend: bend, calls: [], weather: [])
        let previous = try #require(surface.queuedAlerts.first?.currentText)
        let rerouted = NavigationSnapshot(session: h.session, generation: RouteGeneration(1), observedAt: h.clock.now, state: .active,
                                          measurementAt: h.clock.now)
        h.model.companion.update(session: h.session, generation: RouteGeneration(1), snapshot: rerouted, at: h.clock.now,
                                 eligible: true, bend: bend, calls: [], weather: [])
        #expect(previous() == nil)
        surface.flushCurrentAlerts()
        #expect(surface.alerts.filter { $0.text.contains("Sharp bend") }.count == 1)
        coordinator.disconnect()
    }

    @Test func aQueuedGroupSOSDoesNotCrossIntoANewRideSession() throws {
        let h = RideHarness()
        h.spy.riddenLine = (try #require(RouteLine(points: [h.spy.origin, h.office], seconds: 1_200)), 0)
        h.startRide()
        h.emit()
        let surface = FakeCarPlaySurface()
        surface.holdsCurrentAlerts = true
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        let call = CompanionCall(id: UUID(), text: "Ravi needs help")
        h.model.companion.update(session: h.session, generation: RouteGeneration(0), snapshot: nil, at: h.clock.now,
                                 eligible: true, bend: nil, calls: [call], weather: [])
        let previous = try #require(surface.queuedAlerts.first?.currentText)
        h.model.companion.update(session: SessionID(), generation: RouteGeneration(0), snapshot: nil, at: h.clock.now,
                                 eligible: true, bend: nil, calls: [call], weather: [])
        #expect(previous() == nil)
        #expect(surface.queuedAlerts.count == 1)
        surface.flushCurrentAlerts()
        #expect(surface.alerts.filter { $0.text == call.text }.count == 1)
        coordinator.disconnect()
    }

    @Test func aQueuedGroupSOSCannotAppearAfterDisconnect() throws {
        let h = RideHarness()
        h.spy.riddenLine = (try #require(RouteLine(points: [h.spy.origin, h.office], seconds: 1_200)), 0)
        h.startRide()
        h.emit()
        let surface = FakeCarPlaySurface()
        surface.holdsCurrentAlerts = true
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        let call = CompanionCall(id: UUID(), text: "Ravi needs help")
        h.model.companion.update(session: h.session, generation: RouteGeneration(0), snapshot: nil, at: h.clock.now,
                                 eligible: true, bend: nil, calls: [call], weather: [])
        let previous = try #require(surface.queuedAlerts.first?.currentText)
        coordinator.disconnect()
        #expect(previous() == nil)
        surface.flushCurrentAlerts()
        #expect(surface.alerts.isEmpty)
        coordinator.connect()
        h.model.companion.update(session: h.session, generation: RouteGeneration(0), snapshot: nil, at: h.clock.now,
                                 eligible: true, bend: nil, calls: [call], weather: [])
        #expect(previous() == nil)
        surface.flushCurrentAlerts()
        #expect(surface.alerts.filter { $0.text == call.text }.count == 1)
        coordinator.disconnect()
    }

    @Test func withdrawnSOSReappearingQueuesOnlyTheNewAlert() throws {
        let h = RideHarness()
        h.spy.riddenLine = (try #require(RouteLine(points: [h.spy.origin, h.office], seconds: 1_200)), 0)
        h.startRide()
        h.emit()
        let surface = FakeCarPlaySurface()
        surface.holdsCurrentAlerts = true
        let coordinator = CarPlaySceneBootstrap.connect(surface: surface) { h.model }
        let call = CompanionCall(id: UUID(), text: "Ravi needs help")
        let snapshot = try #require(h.model.companion.state.navigation)
        h.model.companion.update(session: h.session, generation: RouteGeneration(0), snapshot: snapshot, at: h.clock.now,
                                 eligible: true, bend: nil, calls: [call], weather: [])
        #expect(surface.queuedAlerts.count == 1)
        h.model.companion.update(session: h.session, generation: RouteGeneration(0), snapshot: snapshot, at: h.clock.now,
                                 eligible: true, bend: nil, calls: [], weather: [])
        #expect(surface.queuedAlerts.isEmpty)
        h.model.companion.update(session: h.session, generation: RouteGeneration(0), snapshot: snapshot, at: h.clock.now,
                                 eligible: true, bend: nil, calls: [call], weather: [])
        surface.flushCurrentAlerts()
        #expect(surface.alerts.filter { $0.text == call.text }.count == 1)
        coordinator.disconnect()
    }
}
