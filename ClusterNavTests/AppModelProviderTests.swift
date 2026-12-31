import CoreLocation
import Foundation
import RideCore
import Testing
import UIKit
@testable import ClusterNav

/// Spy provider: counts requests and lets the test decide when they complete.
@MainActor
final class SpyProvider: LiveNavigationProvider {
    var onSnapshot: ((NavigationSnapshot) -> Void)?
    var onLongPress: ((Coordinate) -> Void)?
    var onRerouteNeeded: (() -> Void)?
    var onFix: ((AdmittedFix) -> Void)?
    var onFixHandled: ((AdmittedFix) -> Void)?
    var onPreviewRouteSelection: ((PreparedRouteHandle, RouteOption.ID) -> Void)?
    var onGroupViewChange: ((Bool) -> Void)?
    var isOffline: () -> Bool = { false }
    var onOfflineSceneChange: ((OfflineMapScene) -> Void)?
    private(set) var offlineMapVisible = false
    private(set) var offlineRecentres = 0
    private(set) var mapMoves = 0
    func setOfflineMapVisible(_ visible: Bool) { offlineMapVisible = visible }
    func recenterOfflineMap() { offlineRecentres += 1 }
    func mapMovedByRider() { mapMoves += 1 }
    let name = "Spy"
    let routingLabel = "Spy route"
    let termsNotice = "notice"
    var termsAccepted = true
    let sdkVersion: String? = nil
    let mapHostView = UIView()
    var supportsTransactionalReplacement = true
    var capabilities = NavigationCapabilities.none
    var lastFix: AdmittedFix?

    /// New-destination calculations (initial, recovery, next leg, replacement).
    var routeRequests = 0
    /// Generations of reroutes on the current session.
    var rerouteRequests: [RouteGeneration] = []
    var requests: [NavigationRouteRequest] = []
    var pendingRoute: ((Result<[RouteOption], RouteRequestFailure>) -> Void)?
    var pendingReroute: ((Result<Void, RouteRequestFailure>) -> Void)?
    var cancelled: [UUID] = []
    var discarded: [PreparedRouteHandle] = []
    var committed: [PreparedRouteHandle] = []
    var selected: [RouteOption.ID] = []
    var preparedHandle: PreparedRouteHandle?
    var line: [Coordinate] = []

    func routeLine(_ handle: PreparedRouteHandle, option: RouteOption.ID) -> [Coordinate] {
        handle == preparedHandle ? line : []
    }
    var shareHandler: ((LocationSample) -> Void)?
    var zooms: [Int] = []
    var zoomAnswer = true
    func zoomMap(by steps: Int) -> Bool {
        zooms.append(steps)
        return zoomAnswer
    }
    var markers: [GroupMarker] = []
    var meeting: Coordinate?
    var hazards: [HazardPin] = []
    var riddenLine: (line: RouteLine, along: Double)?
    var approach: RouteApproach?
    var sharpBend: SharpBend?
    var heldRoute: PlannedCandidate?
    var guess: GuidanceEstimate?
    func estimate(at instant: MonotonicInstant) -> GuidanceEstimate? { guess }
    var legs: [(from: Coordinate, to: Coordinate, answer: @MainActor (PlannedCandidate?) -> Void)] = []
    var cancelledLegs = 0
    func cancelLegCalculation() { cancelledLegs += 1 }
    func calculateLeg(from: Coordinate, to: Coordinate, preferences: RoutePreferences,
                      completion: @escaping @MainActor (PlannedCandidate?) -> Void) {
        legs.append((from, to, completion))
    }

    var checks: [(request: NavigationRouteRequest, answer: @MainActor (RouteCheck) -> Void)] = []
    var twistySearches: [@MainActor (RouteOption?) -> Void] = []
    var cancelledTwistySearches = 0
    func findTwistierRoute(_ handle: PreparedRouteHandle, completion: @escaping @MainActor (RouteOption?) -> Void) { twistySearches.append(completion) }
    func cancelTwistierSearch() { cancelledTwistySearches += 1 }
    var fasterCommitted: [PreparedRouteHandle] = []
    func checkRoute(_ request: NavigationRouteRequest, secondsLeft: Double,
                    completion: @escaping @MainActor (RouteCheck) -> Void) {
        checks.append((request, completion))
    }
    func commitFasterRoute(_ offer: FasterRouteOffer) -> Bool {
        fasterCommitted.append(offer.handle)
        return commitSucceeds
    }

    func sharePositions(with handler: ((LocationSample) -> Void)?) { shareHandler = handler }
    func showGroup(_ markers: [GroupMarker], meeting: Coordinate?) {
        self.markers = markers
        self.meeting = meeting
    }
    func showHazards(_ pins: [HazardPin]) { hazards = pins }
    var started = 0
    var stops = 0
    var startCheck = StartCheck.ready
    var commitSucceeds = true
    let origin = Coordinate(latitude: 12.97, longitude: 77.59)!
    var options = [
        RouteOption(id: 0, name: "Outer Ring Road", distanceMetres: 5_400, expectedSeconds: 1_200, hasTolls: false, hasHighways: true),
        RouteOption(id: 2, name: "Old Airport Road", distanceMetres: 5_100, expectedSeconds: 1_380, hasTolls: false, hasHighways: false),
    ]

    func requestTerms(completion: @escaping @MainActor (Bool) -> Void) { completion(true) }

    func prepareRoute(_ request: NavigationRouteRequest,
                      completion: @escaping @MainActor (Result<PreparedRoute, RouteRequestFailure>) -> Void) {
        requests.append(request)
        let handle = PreparedRouteHandle(id: UUID())
        preparedHandle = handle
        let origin = origin
        if request.reason.keepsSession {
            rerouteRequests.append(request.generation)
            let first = options[0]
            pendingReroute = { result in
                completion(result.map { PreparedRoute(handle: handle, options: [first], origin: origin) })
            }
        } else {
            routeRequests += 1
            pendingRoute = { result in
                completion(result.map { PreparedRoute(handle: handle, options: $0, origin: origin) })
            }
        }
    }

    func previewPrepared(_ handle: PreparedRouteHandle, option: RouteOption.ID) -> Bool {
        selected.append(option)
        return true
    }

    func checkStart(_ handle: PreparedRouteHandle, completion: @escaping @MainActor (StartCheck) -> Void) {
        if holdStartChecks {
            heldStartCheck = { completion($0) }
        } else {
            completion(startCheck)
        }
    }

    func commitPreparedRoute(_ handle: PreparedRouteHandle, option: RouteOption.ID) -> Bool {
        guard commitSucceeds else { return false }
        committed.append(handle)
        return true
    }

    func cancelPreparation(_ operationID: UUID) { cancelled.append(operationID) }
    var cancelledStartChecks: [PreparedRouteHandle] = []
    var heldStartCheck: ((StartCheck) -> Void)?
    /// When set, Start position checks wait until the test answers them.
    var holdStartChecks = false
    func cancelStartCheck(_ handle: PreparedRouteHandle) {
        cancelledStartChecks.append(handle)
        heldStartCheck = nil
    }
    func discardPrepared(_ handle: PreparedRouteHandle) { discarded.append(handle) }
    private(set) var recentres = 0
    func recenter() { recentres += 1 }
    func setMapVisible(_ visible: Bool) {}
    func setFollowAnimations(_ enabled: Bool) {}
    var drivingSide: DrivingSide?
    func setDrivingSide(_ side: DrivingSide) { drivingSide = side }
    /// Runs inside startGuidance(), like a real provider handling a fresh cached fix.
    var onStartGuidance: (() -> Void)?
    var onStop: (() -> Void)?
    func startGuidance() {
        started += 1
        onStartGuidance?()
    }
    var rests = 0
    func rest() { rests += 1 }
    func stop() { stops += 1; onStop?() }
}

@MainActor
struct AppModelProviderTests {
    let spy = SpyProvider()
    let timers = ManualRideTimers(clock: ManualClock())
    let model: AppModel
    let destination = Coordinate(latitude: 12.9716, longitude: 77.5946)!

    init() {
        let defaults = UserDefaults(suiteName: "AppModelProviderTests-\(UUID())")!
        model = AppModel(configuration: AppConfiguration(navigationProvider: .apple, googleAPIKey: nil,
                                                         liveNavigationAuthorized: false, provenStatusProfile: nil),
                         defaults: defaults, provider: spy, dependencies: .virtual(timers))
        model.locationAuthorization = { .authorizedWhenInUse }
    }

    @Test func aRouteTappedOnAnyProvidersMapIsSelected() throws {
        model.propose(destination)
        model.confirmDestination(label: "Office", saveAsFavourite: false)
        spy.pendingRoute?(.success(spy.options))
        let first = model.selectedRouteID, handle = try #require(spy.preparedHandle), other = try #require(spy.options.first { $0.id != first })
        spy.onPreviewRouteSelection?(PreparedRouteHandle(id: UUID()), other.id)
        #expect(model.selectedRouteID == first, "an older preview")
        spy.onPreviewRouteSelection?(handle, other.id)
        #expect(model.selectedRouteID == other.id)
    }

    @Test func anyProviderCanSayItShowsTheGroup() {
        spy.onGroupViewChange?(true)
        #expect(model.mapShowsGroup)
        spy.onGroupViewChange?(false)
        #expect(!model.mapShowsGroup)
    }

    @Test func anyProviderIsToldWhenThePhoneIsOffline() {
        let h = RideHarness()
        #expect(!h.spy.isOffline())
        h.connectivity.set(false)
        #expect(h.spy.isOffline())
    }

    /// The app makes its own provider here, as it does on a phone.
    @Test func aPhoneThatCanRouteIsNotOffline() throws {
        func provider(_ router: OnDeviceRouter?) throws -> (AppleNavigationProvider, FakeConnectivity, AppModel) {
            let connectivity = FakeConnectivity()
            let model = AppModel(configuration: AppConfiguration(navigationProvider: .apple, googleAPIKey: nil, liveNavigationAuthorized: false, provenStatusProfile: nil),
                                 defaults: UserDefaults(suiteName: UUID().uuidString)!, dependencies: .virtual(timers, connectivity: connectivity, onDeviceRouter: router))
            return (try #require(model.provider as? AppleNavigationProvider), connectivity, model)
        }
        let packs = FakePacks(), router = OnDeviceRouter(engine: FakeRouteEngine(), packs: packs, executor: .immediate)
        let (able, first, model) = try provider(router), (unable, second, other) = try provider(nil)
        #expect(!able.isOffline() && !unable.isOffline())
        first.set(false)
        second.set(false)
        #expect(!able.isOffline() && unable.isOffline())
        packs.routingTiles = nil
        router.changeTiles({}, completion: {})
        #expect(able.isOffline(), "its last map was removed")
        withExtendedLifetime((model, other)) {}
    }

    @Test func repeatedConfirmsAndScreenChangesSendOneRequest() {
        model.propose(destination)
        model.confirmDestination(label: "Office", saveAsFavourite: false)
        model.confirmDestination(label: "Office", saveAsFavourite: false)
        model.propose(destination)
        #expect(spy.routeRequests == 1)
        spy.pendingRoute?(.success(spy.options))
        model.startNavigation()
        model.startNavigation()
        #expect(spy.started == 1)
        #expect(spy.routeRequests == 1)
    }

    @Test func rerouteRightAfterTheRouteIsDebounced() {
        model.propose(destination)
        model.confirmDestination(label: "", saveAsFavourite: false)
        spy.pendingRoute?(.success(spy.options))
        model.startNavigation()
        spy.onRerouteNeeded?()
        #expect(spy.rerouteRequests.isEmpty)
    }

    @Test func reroutesAreSerialisedAndUseTheNextGeneration() async throws {
        model.propose(destination)
        model.confirmDestination(label: "", saveAsFavourite: false)
        spy.pendingRoute?(.success(spy.options))
        model.startNavigation()
        timers.advance(by: .milliseconds(2_100))
        spy.onRerouteNeeded?()
        spy.onRerouteNeeded?()
        #expect(spy.rerouteRequests == [RouteGeneration(1)], "second reroute coalesces while one is in flight")
        spy.pendingReroute?(.success(()))
        #expect(spy.routeRequests == 1)
    }

    private func snapshot(_ state: NavigationState, session: SessionID) -> NavigationSnapshot {
        NavigationSnapshot(session: session, generation: RouteGeneration(0), observedAt: timers.clock.now, state: state,
                           step: GuidanceStep(maneuver: .turnLeft, distanceMetres: 200),
                           remainingMetres: 500, remainingSeconds: 60, measurementAt: timers.clock.now)
    }

    private func guidanceIcon() -> UInt8? {
        guard case .guidance(let fields, _) = model.intent else { return nil }
        return fields.icon
    }

    @Test(arguments: ["success", "failure", "cancel", "timeout", "stop"])
    func rerouteSignalFollowsAuthorizedOperation(end: String) throws {
        model.propose(destination)
        model.confirmDestination(label: "", saveAsFavourite: false)
        spy.pendingRoute?(.success(spy.options))
        model.startNavigation()
        let session = try #require(spy.requests.first?.session)
        spy.onSnapshot?(snapshot(.active, session: session))
        model.requestReroute()
        #expect(spy.rerouteRequests.isEmpty, "two seconds after the last request at the earliest")
        #expect(guidanceIcon() == ClusterIcon.turnLeft, "on the route the turn stays")
        model.cancelRouteOperation()
        timers.advance(by: .milliseconds(2_100))
        #expect(spy.rerouteRequests.isEmpty)
        spy.onSnapshot?(snapshot(.rerouting, session: session))
        if end == "failure" { spy.onRerouteNeeded?() } else { model.requestReroute() }
        guard case .guidance(let fields, let frame) = model.intent else {
            Issue.record("authorized reroute did not produce guidance")
            return
        }
        #expect(fields.icon == 66 && frame[1] == 66 && TbtFrame.hasValidChecksum(frame))
        let oldAnswer = try #require(spy.pendingReroute)
        switch end {
        case "success": oldAnswer(.success(()))
        case "failure": oldAnswer(.failure(.network))
        case "cancel": model.cancelRouteOperation()
        case "timeout": timers.advance(by: .seconds(30))
        default: model.stopNavigation()
        }
        #expect(guidanceIcon() == nil, "the signal ends with the operation and nothing old is shown")
        oldAnswer(.success(()))
        #expect(guidanceIcon() == nil, "a late answer revives nothing")
    }

    @Test func recalculatingOnTheRouteKeepsTheTurnOnTheDashboard() throws {
        model.propose(destination)
        model.confirmDestination(label: "", saveAsFavourite: false)
        spy.pendingRoute?(.success(spy.options))
        model.startNavigation()
        let session = try #require(spy.requests.first?.session)
        timers.advance(by: .milliseconds(2_100))
        spy.onSnapshot?(snapshot(.active, session: session))
        model.requestReroute()
        #expect(spy.rerouteRequests.count == 1)
        #expect(guidanceIcon() == ClusterIcon.turnLeft, "the valid turn is not replaced by the reroute icon")
    }

    @Test func lateRouteAnswerCannotReviveAStoppedRide() async throws {
        model.propose(destination)
        model.confirmDestination(label: "", saveAsFavourite: false)
        let abandoned = try #require(spy.pendingRoute)
        model.endRideForDiagnostics()
        abandoned(.success(spy.options))
        #expect(model.stage == .choosing)
        #expect(model.routeOptions.isEmpty)

        timers.advance(by: .milliseconds(2_100))
        model.propose(destination)
        model.confirmDestination(label: "", saveAsFavourite: false)
        #expect(spy.routeRequests == 2, "the abandoned request no longer holds the gate")
        abandoned(.failure(.network))
        guard case .requesting = model.stage else {
            Issue.record("a stale failure ended the new request: \(model.stage)")
            return
        }
        spy.pendingRoute?(.success(spy.options))
        guard case .preview = model.stage else {
            Issue.record("expected preview, got \(model.stage)")
            return
        }
    }

    @Test func lateRerouteAnswerCannotChangeTheNextRide() async throws {
        model.propose(destination)
        model.confirmDestination(label: "", saveAsFavourite: false)
        spy.pendingRoute?(.success(spy.options))
        model.startNavigation()
        timers.advance(by: .milliseconds(2_100))
        spy.onRerouteNeeded?()
        let abandoned = try #require(spy.pendingReroute)
        model.stopNavigation()

        timers.advance(by: .milliseconds(2_100))
        model.propose(destination)
        model.confirmDestination(label: "", saveAsFavourite: false)
        spy.pendingRoute?(.success(spy.options))
        model.startNavigation()
        abandoned(.success(()))
        timers.advance(by: .milliseconds(2_100))
        spy.onRerouteNeeded?()
        #expect(spy.rerouteRequests == [RouteGeneration(1), RouteGeneration(1)],
                "the old reroute did not advance the new ride's route generation")
    }

    @Test func failedRouteIsNotRetriedAutomatically() {
        model.propose(destination)
        model.confirmDestination(label: "", saveAsFavourite: false)
        spy.pendingRoute?(.failure(.network))
        guard case .failed = model.stage else {
            Issue.record("expected failed stage, got \(model.stage)")
            return
        }
        #expect(spy.routeRequests == 1)
    }

    @Test func simulationModeNeverCallsTheProvider() {
        model.setSimulationMode(true)
        model.propose(destination)
        model.confirmDestination(label: "", saveAsFavourite: false)
        model.startNavigation()
        #expect(spy.routeRequests == 0)
        #expect(spy.started == 0)
        model.stopNavigation()
    }

    @Test func noticeMustBeAcceptedAndLocationAllowed() {
        spy.termsAccepted = false
        let defaults = UserDefaults(suiteName: "AppModelProviderTests-terms-\(UUID())")!
        let gated = AppModel(configuration: AppConfiguration(navigationProvider: .apple, googleAPIKey: nil,
                                                             liveNavigationAuthorized: false, provenStatusProfile: nil),
                             defaults: defaults, provider: spy, dependencies: .test())
        gated.locationAuthorization = { .denied }
        gated.propose(destination)
        gated.confirmDestination(label: "", saveAsFavourite: false)
        gated.acceptTerms()
        gated.retry()
        gated.confirmDestination(label: "", saveAsFavourite: false)
        guard case .failed(_, let message) = gated.stage else {
            Issue.record("expected location permission failure, got \(gated.stage)")
            return
        }
        #expect(message == "Location access is off. Enable it in Settings > ClusterNav > Location.")
        #expect(spy.routeRequests == 0)
    }

    @Test func choosingBetweenRoutesSendsNoNewRequest() {
        model.propose(destination)
        model.confirmDestination(label: "", saveAsFavourite: false)
        spy.pendingRoute?(.success(spy.options))
        #expect(model.routeOptions == spy.options)
        #expect(model.selectedRouteID == 0)
        model.selectRoute(2)
        model.selectRoute(99)
        #expect(model.selectedRouteID == 2)
        #expect(spy.selected == [2])
        model.startNavigation()
        model.selectRoute(0)
        #expect(spy.selected == [2], "no switching once guidance has started")
        #expect(spy.routeRequests == 1)
    }

    @Test func diagnosticsVisibilityPersistsAndHidingSelectedTabReturnsToRide() {
        let defaults = UserDefaults(suiteName: "DiagnosticsVisibility-\(UUID())")!
        let configuration = AppConfiguration(navigationProvider: .apple, googleAPIKey: nil,
                                             liveNavigationAuthorized: false, provenStatusProfile: nil)
        let first = AppModel(configuration: configuration, defaults: defaults, provider: SpyProvider(),
                             dependencies: .virtual(timers))
        #expect(!first.diagnosticsTabEnabled)
        first.diagnosticsTabEnabled = true
        #expect(defaults.bool(forKey: "diagnosticsTabEnabled"))
        let restored = AppModel(configuration: configuration, defaults: defaults, provider: SpyProvider(),
                                dependencies: .virtual(timers))
        #expect(restored.diagnosticsTabEnabled)
        restored.selectedTab = .diagnostics
        restored.diagnosticsTabEnabled = false
        #expect(restored.selectedTab == .ride)
        #expect(!defaults.bool(forKey: "diagnosticsTabEnabled"))
        restored.selectedTab = .history
        restored.diagnosticsTabEnabled = false
        #expect(restored.selectedTab == .history)
    }

    @Test func mapSelectionRequiresCurrentUnexpiredProposalAndDoesNotStart() throws {
        model.propose(destination)
        model.confirmDestination(label: "", saveAsFavourite: false)
        spy.pendingRoute?(.success(spy.options))
        let handle = try #require(spy.preparedHandle)
        model.selectPreviewRoute(PreparedRouteHandle(id: UUID()), option: 2)
        model.selectPreviewRoute(handle, option: 99)
        #expect(model.selectedRouteID == 0 && spy.selected.isEmpty)
        model.selectPreviewRoute(handle, option: 2)
        #expect(model.selectedRouteID == 2 && spy.selected == [2])
        #expect(spy.routeRequests == 1 && spy.committed.isEmpty && spy.started == 0)

        spy.holdStartChecks = true
        model.startNavigation()
        model.selectPreviewRoute(handle, option: 0)
        model.selectRoute(0)
        #expect(model.selectedRouteID == 2 && spy.selected == [2])
        timers.advance(by: .seconds(121))
        model.selectPreviewRoute(handle, option: 0)
        #expect(model.previewExpired && model.selectedRouteID == 2 && spy.selected == [2])
        #expect(spy.routeRequests == 1 && spy.committed.isEmpty && spy.started == 0)
    }

    @Test func customStatusValuesValidateRawBytes() {
        model.customRawBytes = "13=2, 17=0x01"
        #expect(model.customRawBytesError == nil)
        model.customRawBytes = "13=300"
        #expect(model.customRawBytesError != nil)
    }

    @Test func routePreferencesReachTheRequests() {
        model.routePreferences.avoidTolls = true
        model.propose(destination)
        model.confirmDestination(label: "", saveAsFavourite: false)
        #expect(spy.requests.last?.preferences == RoutePreferences(avoidTolls: true, avoidHighways: false))
    }

    @Test func homeIsOneTapAndRecentsAreRecorded() {
        model.setShortcut(.home, label: "", coordinate: destination)
        let home = try! #require(model.places.home)
        #expect(home.label == "Home")
        model.navigate(to: home)
        #expect(spy.routeRequests == 1)
        #expect(model.places.recents.first?.label == "Home")
    }

    @Test func sharedLinksProposeTheDestination() {
        model.handleIncoming("Lalbagh https://maps.apple.com/?ll=12.9498,77.5866&q=Lalbagh")
        guard case .confirming(let pending) = model.stage else {
            Issue.record("expected confirmation, got \(model.stage)")
            return
        }
        #expect(pending.label == "Lalbagh" && pending.coordinate.latitude == 12.9498)
        #expect(spy.routeRequests == 0, "a shared link never requests a route by itself")
        model.cancelDestination()
        model.handleIncoming("nothing here")
        #expect(model.linkMessage == "No location found in what was shared.")
        model.handleOpenURL(URL(string: "n250ride://open?ll=12.95,77.58&name=Office%20Gate")!)
        guard case .confirming(let fromURL) = model.stage else {
            Issue.record("expected confirmation from URL")
            return
        }
        #expect(fromURL.label == "Office Gate")
    }

    @Test func openRouteExplainsTheLockAndCanBeClosed() {
        #expect(model.diagnosticsLockReason == nil)
        model.propose(destination)
        model.confirmDestination(label: "", saveAsFavourite: false)
        spy.pendingRoute?(.success(spy.options))
        #expect(model.diagnosticsLockReason == "A route is open on the Ride tab (Choose a route).")
        #expect(model.clearTestFrame() == "A route is open on the Ride tab (Choose a route).")
        #expect(model.sendConsoleFrame(TbtFrame.stop()) == "A route is open on the Ride tab (Choose a route).")
        model.console.clearDashboard()
        #expect(model.console.entries.first?.text == "Refused: A route is open on the Ride tab (Choose a route).")
        model.endRideForDiagnostics()
        #expect(model.diagnosticsLockReason == nil)
        #expect(model.clearTestFrame() == "Bike not connected.")
    }

    @Test func submittedCallPresetsPauseTheAppsStatusPacketsUntilCallEnded() throws {
        model.setStatusProfile(.legacy55)
        let presets = BluetoothConsole.presets(statusProfile: .legacy55)
        let incoming = try #require(presets.first { $0.name.hasPrefix("Incoming call") })
        let ended = try #require(presets.first { $0.name.hasPrefix("Call ended") })
        var writes: [[UInt8]] = []
        let console = BluetoothConsole(bike: ReadyConsoleLink { [model] bytes, channel, withResponse in
            #expect(channel == ClusterGATT.generalStatus)
            #expect(withResponse)
            #expect(model.statusPaused, "Periodic status packets must be paused before submitting either preset.")
            writes.append(bytes)
            return nil
        })
        console.host = model

        #expect(!model.statusPaused)
        console.run(incoming)
        #expect(model.statusPaused)
        #expect(writes == [incoming.bytes])
        console.run(ended)
        #expect(!model.statusPaused)
        #expect(writes == [incoming.bytes, ended.bytes])
        #expect(console.entries.map(\.kind) == [.sent, .sent])
        let notes = model.console.entries.map(\.text).filter { $0.hasPrefix("App's status packets") }
        #expect(notes == ["App's status packets resumed.", "App's status packets paused for this test."])
    }

    @Test(arguments: [false, true], [false, true])
    func refusedCallPresetsOnReadyLinkRestoreThePriorHold(alreadyHeld: Bool, endsStatusTest: Bool) throws {
        model.setStatusProfile(.legacy55)
        model.holdStatusForConsole(alreadyHeld)
        let reason = "Channel not found. Explore services first."
        let console = BluetoothConsole(bike: ReadyConsoleLink { [model] _, _, _ in
            #expect(model.statusPaused)
            return reason
        })
        console.host = model
        let preset = try #require(BluetoothConsole.presets(statusProfile: .legacy55).first {
            $0.target == ClusterGATT.generalStatus && $0.endsStatusTest == endsStatusTest
        })

        console.run(preset)

        #expect(model.statusPaused == alreadyHeld)
        #expect(console.entries.map(\.kind) == [.error])
        #expect(console.entries.map(\.text) == [reason])
    }

    @Test func firmwareUpdateChannelsAreBlocked() {
        for id in ["F000FFC1-0451-4000-B000-000000000000", "f000ffc2-0451-4000-b000-000000000000",
                   "F000FFC5-0451-4000-B000-000000000000", "F000FFD1-0451-4000-B000-000000000000"] {
            #expect(BikeConnection.isBlocked(id), "\(id)")
        }
        #expect(!BikeConnection.isBlocked(BluetoothConsole.controlChannel))
        #expect(!BikeConnection.isBlocked("F000FFE1-0451-4000-B000-000000000000"))
        for service in ["FE59", "FEF5", "00001530-1212-EFDE-1523-785FEABCD123", "8D53DC1D-1DB7-4CD3-868B-8A527460AA84",
                        "1D14D6EE-FD63-4FA1-BFA4-8F47B42119F0"] {
            #expect(BikeConnection.isBlocked("DA2E7828-FBCE-4E01-AE9E-261174997C48", service: service), "\(service)")
        }
        for profile in ClusterProfile.all { #expect(!BikeConnection.isBlocked(profile.write, service: profile.service), "\(profile.name)") }
    }

    @Test func aPresetIsWrittenTheWayItsChannelTakesIt() throws {
        var acknowledged: [Bool] = []
        let alerts = GattCharacteristicInfo(id: PhonePackets.alertCharacteristic, serviceID: ClusterGATT.service, properties: .writeWithoutResponse)
        let console = BluetoothConsole(bike: ReadyConsoleLink(services: [GattServiceInfo(id: ClusterGATT.service, characteristics: [alerts])]) {
            acknowledged.append($2)
            return nil
        })
        console.host = model
        for target in [PhonePackets.alertCharacteristic, PhonePackets.missedCallCharacteristic] {
            console.run(try #require(BluetoothConsole.presets(statusProfile: .legacy55).first { $0.target == target }))
        }
        #expect(acknowledged == [false, true])
    }

    @Test func emptyButtonChannelReadsAreReportedOnce() {
        let control = BluetoothConsole.controlChannel
        model.bike.onConsoleEvent?(.read(characteristic: control, bytes: [], error: nil))
        model.bike.onConsoleEvent?(.read(characteristic: control, bytes: [], error: nil))
        model.bike.onConsoleEvent?(.read(characteristic: control, bytes: nil, error: nil))
        #expect(model.console.entries.map(\.text) == ["First sample: empty (0 bytes). Watching for changes…"])
        model.bike.onConsoleEvent?(.read(characteristic: control, bytes: [0, 1], error: nil))
        model.bike.onConsoleEvent?(.read(characteristic: control, bytes: [0, 2], error: nil))
        #expect(model.console.entries.map(\.text).prefix(2) == ["byte 1: 01→02", "Length changed 0 → 2 bytes: 00 01"])
    }
}

@MainActor
private final class ReadyConsoleLink: BluetoothConsoleLink {
    let state = BikeLinkState.ready(ClusterLinkInfo(
        navigationWriteMode: .withResponse, statusWriteMode: .withResponse, maximumWriteLength: 185))
    let gattServices: [GattServiceInfo]
    var onConsoleEvent: ((ConsoleLinkEvent) -> Void)?
    private let write: ([UInt8], String, Bool) -> String?

    init(services: [GattServiceInfo] = [], write: @escaping ([UInt8], String, Bool) -> String?) {
        gattServices = services
        self.write = write
    }

    func exploreGatt() {}
    func rawRead(_ uuid: String) -> String? { "Not configured for reads." }

    func rawWrite(_ bytes: [UInt8], to uuid: String, withResponse: Bool) -> String? {
        write(bytes, uuid, withResponse)
    }
}
