import Foundation
import MapKit
import RideCore
import SwiftUI
import Testing
import UIKit
@testable import ClusterNav

@MainActor
private final class InstantLocation: LocationClient {
    var onSamples: (([LocationSample]) -> Void)?
    var onAuthorizationDenied: (() -> Void)?
    private(set) var isRunning = false
    private(set) var inBackground = false
    var sample: LocationSample?
    var waits = false

    func start(background: Bool, precise: Bool) {
        (isRunning, inBackground) = (true, background)
        guard !waits else { return }
        if let sample { onSamples?([sample]) } else { onAuthorizationDenied?() }
    }

    func stop() { isRunning = false }
}

@MainActor
struct BugReportTests {
    let place = Coordinate(latitude: 12.97, longitude: 77.59)!

    @Test(arguments: [true, false])
    func aParkingAnswerDuringStartIsNotLost(_ hasFix: Bool) {
        let client = InstantLocation()
        if hasFix { client.sample = LocationSample(coordinate: place, horizontalAccuracy: 5, timestamp: Date()) }
        let locator = CoreLocationParkingLocator { client }
        var answers: [LocationSample?] = []
        locator.locate { answers.append($0) }
        #expect(answers.count == 1 && (answers.first.flatMap { $0 } != nil) == hasFix)
        #expect(!client.isRunning)
    }

    /// Paused by iOS half-way, it would take the place where the app is opened next for the bike's.
    @Test(arguments: ["found", "expired", "cancelled"]) func theAppStaysAwakeWhileItLooksForTheBike(_ ending: String) {
        let client = InstantLocation()
        client.waits = true
        var expire: (() -> Void)?, ended = 0
        let locator = CoreLocationParkingLocator(makeClient: { client }, stayAwake: { expired in
            expire = expired
            return { ended += 1 }
        })
        var answers: [LocationSample?] = []
        locator.locate { answers.append($0) }
        #expect(client.isRunning && client.inBackground && expire != nil && ended == 0 && answers.isEmpty)
        let here = LocationSample(coordinate: place, horizontalAccuracy: 5, timestamp: Date())
        switch ending {
        case "found": client.onSamples?([here])
        case "expired": expire?()
        default: locator.cancel()
        }
        #expect(!client.isRunning && ended == 1)
        client.onSamples?([here])
        #expect(answers.count == (ending == "cancelled" ? 0 : 1) && ended == 1)
        #expect(ending == "found" || answers.compactMap { $0 }.isEmpty, "nothing found later counts")
    }

    @Test func aGroupThatWasFullIsNotOfferedAgain() {
        let h = RideHarness()
        h.model.group.name = "Asha"
        // The relay opens the connection only to say so, without its greeting.
        h.groupTransport.reachable = false
        h.model.joinGroup(GroupInvite())
        h.groupTransport.onOpen?()
        h.groupTransport.onClose?(GroupRide.groupFull)
        #expect(!h.model.group.isActive && h.model.group.rejoinable == nil && h.model.group.problem != nil)
        #expect(RideHarness(storage: h.storage, defaults: h.defaults).model.group.rejoinable == nil)
    }

    /// A dropped rider's old connection can still hold their place for a while.
    @Test func aRiderAlreadyInTheGroupKeepsTryingWhenItLooksFull() {
        let h = RideHarness()
        h.model.group.name = "Asha"
        h.model.startGroup()
        h.timers.advance(by: .seconds(20))
        h.groupTransport.onClose?(GroupRide.groupFull)
        #expect(h.model.group.isActive)
        h.timers.advance(by: .seconds(5))
        #expect(h.model.group.connection == .online && h.groupTransport.connects == 2)
    }

    @Test func aFinishedCheckpointNeverLowersThePointCount() async {
        let directory = TestStorage.directory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let slow = RecordIO(write: { data, url in
            if url.lastPathComponent != "index.json" { Thread.sleep(forTimeInterval: 0.1) }
            try RecordIO.real.write(data, url)
        }, excludeFromBackup: RecordIO.real.excludeFromBackup)
        let store = RideTrackStore(directory: directory, defaults: UserDefaults(suiteName: UUID().uuidString)!, io: slow)
        let start = Date(timeIntervalSince1970: 1_700_000_000)
        store.setEnabled(true)
        store.begin(RideID(), startedAt: start)
        for second in [20.0, 21, 22] {
            store.add(LocationSample(coordinate: place, horizontalAccuracy: 5, timestamp: start.addingTimeInterval(second)),
                      now: start.addingTimeInterval(second))
        }
        #expect(store.tracks.first?.pointCount == 3)
        await store.settle()
        #expect(store.tracks.first?.pointCount == 3)
    }

    @Test func aBikeThatCantBeReachedIsNotShownAsSwitching() {
        let h = RideHarness()
        _ = h.attachBike(RecordingTransport())
        h.model.bike.select(DiscoveredBike(id: UUID(), name: "Other", rssi: -60))
        #expect(h.model.bike.state.isReady && !h.model.bike.isSwitching)
    }

    private func provider() -> AppleNavigationProvider {
        let timers = ManualRideTimers(clock: ManualClock())
        return AppleNavigationProvider(clock: timers.clock, timers: timers, defaults: UserDefaults(suiteName: UUID().uuidString)!,
                                       location: FakeLocation(), directions: FakeDirections())
    }

    @Test func edgeArrowsMoveWithThePanel() throws {
        let provider = provider()
        let map = try #require(provider.mapHostView as? MKMapView)
        map.frame = CGRect(x: 0, y: 0, width: 390, height: 800)
        map.setRegion(MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: 12.97, longitude: 77.59),
                                         latitudinalMeters: 1_000, longitudinalMeters: 1_000), animated: false)
        provider.setMapInsets(UIEdgeInsets(top: 60, left: 8, bottom: 100, right: 8))
        let south = Coordinate(latitude: 12.80, longitude: 77.59)!
        provider.showGroup([GroupMarker(id: UUID(), name: "Ravi", detail: "", slot: 0, coordinate: south, course: 0, stale: false)],
                           meeting: nil)
        func arrow() -> UIButton? {
            map.subviews.compactMap { $0 as? GroupMapLayer }.first?.subviews.compactMap { $0 as? UIButton }.first
        }
        let before = try #require(arrow()).center.y
        provider.setMapInsets(UIEdgeInsets(top: 60, left: 8, bottom: 300, right: 8))
        #expect(try #require(arrow()).center.y < before - 100)
    }

    /// What planning leaves of the map on a 6.1-inch phone, in a group.
    @Test func thereIsRoomForArrowsWhilePlanning() throws {
        let provider = provider()
        let map = try #require(provider.mapHostView as? MKMapView)
        map.frame = CGRect(x: 0, y: 0, width: 393, height: 852)
        map.setRegion(MKCoordinateRegion(center: CLLocationCoordinate2D(latitude: 12.97, longitude: 77.59),
                                         latitudinalMeters: 1_000, longitudinalMeters: 1_000), animated: false)
        let margins = UIEdgeInsets(top: 114, left: 8, bottom: 544, right: 8)
        provider.setMapInsets(margins)
        let places = [(12.80, 77.59), (13.10, 77.59), (12.97, 77.40), (12.97, 77.80)]
        provider.showGroup(places.enumerated().map { slot, place in
            GroupMarker(id: UUID(), name: "Ravi", detail: "", slot: slot, coordinate: Coordinate(latitude: place.0, longitude: place.1)!, course: 0, stale: false)
        }, meeting: nil)
        let layer = try #require(map.subviews.compactMap { $0 as? GroupMapLayer }.first)
        #expect(layer.edgeCount == 4)
        for arrow in layer.subviews {
            let name = try #require(arrow.viewWithTag(1))
            #expect(map.bounds.inset(by: margins).contains(layer.convert(name.bounds, from: name).union(arrow.frame).insetBy(dx: 12, dy: 0)))
        }
    }

    /// Arrows and routes keep clear of what stays on screen, not of news that comes and goes.
    @Test func theRowOfFriendsCoversTheMapWhileThereIsAGroup() async throws {
        final class Covered { var heights: [CGFloat] = [] }
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let h = RideHarness(), covered = Covered(), window = UIWindow(windowScene: scene)
        h.model.group.name = "Asha"
        window.rootViewController = UIHostingController(rootView: MapControls(steadyHeight: Binding(get: { covered.heights.last ?? 0 },
                                                                                                    set: { covered.heights.append($0) }))
            .environment(h.model))
        window.isHidden = false
        defer { window.isHidden = true }
        func settled(_ isDone: (CGFloat) -> Bool) async throws -> CGFloat {
            for _ in 0..<100 where !isDone(covered.heights.last ?? 0) { try await Task.sleep(for: .milliseconds(30)) }
            return covered.heights.last ?? 0
        }
        let alone = try await settled { $0 > 0 }
        h.model.startGroup()
        let together = try await settled { $0 > alone }
        #expect(together >= alone + 58)
        h.model.group.say(.fuel)
        // The banner must not change the steady height even after its animation settles.
        try await Task.sleep(for: .milliseconds(600))
        #expect(h.model.group.banner != nil && covered.heights.last == together)
        h.model.group.leave()
        #expect(try await settled { $0 == alone } == alone)
    }

    /// Since iOS 26 a confirmation dialog leaves its Cancel button out.
    @Test(arguments: ["free ride", "recording", "place on the map"])
    func aQuestionHasAWayBack(_ question: String) async throws {
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let h = RideHarness(), window = UIWindow(windowScene: scene)
        window.rootViewController = UIHostingController(rootView: RideView().environment(h.model))
        window.isHidden = false
        defer { window.isHidden = true }
        let root = try #require(window.rootViewController?.view)
        for _ in 0..<100 where root.window !== window || root.bounds.isEmpty || root.subviews.isEmpty {
            try await Task.sleep(for: .milliseconds(30))
        }
        #expect(root.window === window && !root.bounds.isEmpty && !root.subviews.isEmpty)
        if question == "place on the map" {
            h.model.propose(h.office, label: "Office")
            h.model.confirmDestination(label: "Office", saveAsFavourite: false)
            h.spy.pendingRoute?(.success(h.spy.options))
            h.model.droppedPin = .init(coordinate: h.fuel.coordinate, label: "Fuel")
        } else {
            h.model.history.setEnabled(question == "free ride")
            h.model.askAboutFreeRide()
        }
        func shown() -> UIAlertController? { window.rootViewController?.presentedViewController as? UIAlertController }
        for _ in 0..<100 where shown() == nil { try await Task.sleep(for: .milliseconds(30)) }
        let alert = try #require(shown())
        #expect(alert.preferredStyle == .alert && alert.actions.count > 1 && alert.actions.contains { $0.style == .cancel })
    }

    @Test func aRecordingIsReadWholeWhileOthersAreStillBeingSaved() async {
        let directory = TestStorage.directory()
        defer { try? FileManager.default.removeItem(at: directory) }
        let slow = RecordIO(write: { data, url in
            if url.lastPathComponent != "index.json" { Thread.sleep(forTimeInterval: 0.08) }
            try RecordIO.real.write(data, url)
        }, excludeFromBackup: RecordIO.real.excludeFromBackup)
        let store = RideTrackStore(directory: directory, defaults: UserDefaults(suiteName: UUID().uuidString)!, io: slow)
        let start = Date(timeIntervalSince1970: 1_700_000_000)
        store.setEnabled(true)
        let rides = [RideID(), RideID()]
        for ride in rides {
            store.begin(ride, startedAt: start)
            for second in [20.0, 21, 22, 43, 44] {
                store.add(LocationSample(coordinate: place, horizontalAccuracy: 5, timestamp: start.addingTimeInterval(second)),
                          now: start.addingTimeInterval(second))
            }
            store.finish(ride, now: start.addingTimeInterval(45))
        }
        let first = await store.loadRoute(rides[0])
        #expect(first?.pointCount == 5 && first?.endedAt != nil)
    }

    @Observable @MainActor final class Toggle { var on = true; var log: [Bool] = [] }

    private struct Host: View {
        let toggle: Toggle
        let view: UIView
        var body: some View {
            ZStack {
                if toggle.on {
                    ProviderMapHost(view: view)
                        .onAppear { toggle.log.append(true) }
                        .onDisappear { toggle.log.append(false) }
                        .transition(.opacity)
                }
            }
            .animation(.easeInOut(duration: 0.28), value: toggle.on)
        }
    }

    /// The one map view must survive the cockpit being opened and closed at any speed.
    @Test(arguments: [10, 60, 140, 220, 270, 290, 330, 500])
    func togglingTheCockpitNeverLosesTheMap(_ milliseconds: Int) async throws {
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let window = UIWindow(windowScene: scene)
        let toggle = Toggle(), view = UIView()
        window.rootViewController = UIHostingController(rootView: Host(toggle: toggle, view: view))
        window.isHidden = false
        defer { window.isHidden = true }
        for _ in 0..<100 where toggle.log.last != true || view.window !== window || view.frame.width == 0 {
            try await Task.sleep(for: .milliseconds(30))
        }
        #expect(toggle.log.last == true && view.window === window && view.frame.width > 0)
        for on in [false, true, false, true] {
            toggle.on = on
            try await Task.sleep(for: .milliseconds(milliseconds))
        }
        // A delayed disappearance after the final transition must not remove the map.
        try await Task.sleep(for: .milliseconds(800))
        #expect(view.window === window && view.frame.width > 0 && view.alpha == 1 && toggle.log.last == true, "\(toggle.log)")
    }

    /// On iOS 27 a list's labels claim only their icon's width. Held to that, the name and the status
    /// wrapped letter by letter into nothing and left a tall blank card.
    @Test func theConnectedBikeCardShowsItsText() async throws {
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let h = RideHarness()
        _ = h.attachBike(RecordingTransport())
        let window = UIWindow(windowScene: scene)
        window.rootViewController = UIHostingController(rootView: BikeView().environment(h.model))
        window.isHidden = false
        defer { window.isHidden = true }
        func lists(in view: UIView) -> [UICollectionView] {
            view.subviews.flatMap { ($0 as? UICollectionView).map { [$0] } ?? lists(in: $0) }
        }
        for _ in 0..<100 where (lists(in: window).first?.cellForItem(at: IndexPath(item: 0, section: 0))?.frame.height ?? 0) <= 0 {
            try await Task.sleep(for: .milliseconds(30))
        }
        let list = try #require(lists(in: window).first)
        let card = try #require(list.cellForItem(at: IndexPath(item: 0, section: 0)))
        #expect(card.frame.height < 260, "\(card.frame.height) points tall")
    }

    /// Whether a sheet is drawn again for the same place with a new name differs between versions of iOS.
    @Test func aNameThatArrivesLaterIsPutIntoTheOpenSheet() async throws {
        let scene = try #require(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let h = RideHarness()
        var found: CheckedContinuation<String?, Never>?
        h.model.namePlace = { _ in await withCheckedContinuation { found = $0 } }
        h.spy.onLongPress?(h.office)
        guard case .confirming(let pending) = h.model.stage else { Issue.record("\(h.model.stage)"); return }
        let window = UIWindow(windowScene: scene)
        window.rootViewController = UIHostingController(rootView: DestinationConfirmation(pending: pending).environment(h.model))
        window.isHidden = false
        defer { window.isHidden = true }
        func fields(in view: UIView) -> [UITextField] {
            view.subviews.flatMap { ($0 as? UITextField).map { [$0] } ?? fields(in: $0) }
        }
        for _ in 0..<200 where fields(in: window).isEmpty || found == nil { try await Task.sleep(for: .milliseconds(50)) }
        let field = try #require(fields(in: window).first)
        #expect(pending.label.isEmpty && field.text?.isEmpty != false)
        found?.resume(returning: "Lalbagh")
        for _ in 0..<200 where field.text != "Lalbagh" { try await Task.sleep(for: .milliseconds(50)) }
        #expect(field.text == "Lalbagh")
    }

    @Test func mapGesturesAreWhereTheProviderLooks() throws {
        let map = MKMapView(frame: CGRect(x: 0, y: 0, width: 300, height: 300))
        #expect(map.subviews.contains { $0.gestureRecognizers?.isEmpty == false })
    }

    @Test func aPlaceHeldAgainWaitsForItsNameAnew() {
        let h = RideHarness()
        h.model.namePlace = { _ in nil }
        func preview() {
            h.model.propose(h.office, label: "Office")
            h.model.confirmDestination(label: "Office", saveAsFavourite: nil)
            h.spy.pendingRoute?(.success(h.spy.options))
        }
        preview()
        h.spy.onLongPress?(h.fuel.coordinate)
        h.timers.advance(by: .milliseconds(600))
        h.spy.onLongPress?(h.fuel.coordinate)
        h.timers.advance(by: .milliseconds(600))
        #expect(h.model.droppedPin == nil, "the first wait is over, not the second")
        h.timers.advance(by: .milliseconds(400))
        #expect(h.model.droppedPin != nil)
    }

    @Test func aHeldPlaceIsForgottenWhenThePreviewGoesAway() {
        let h = RideHarness()
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: nil)
        h.spy.pendingRoute?(.success(h.spy.options))
        h.model.namePlace = { _ in nil }
        h.spy.onLongPress?(h.fuel.coordinate)
        #expect(h.model.droppedPin == nil)
        h.wait(1)
        #expect(h.model.droppedPin?.coordinate == h.fuel.coordinate, "asked without a name when none comes")
        h.wait()
        h.model.recalculatePreview()
        guard case .requesting = h.model.stage else { Issue.record("expected a new calculation"); return }
        #expect(h.model.droppedPin == nil, "its question would be about a route that is gone")
    }
}
