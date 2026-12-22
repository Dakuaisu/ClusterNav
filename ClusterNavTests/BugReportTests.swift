import Foundation
import MapKit
import RideCore
import Testing
import UIKit
@testable import ClusterNav

@MainActor
private final class InstantLocation: LocationClient {
    var onSamples: (([LocationSample]) -> Void)?
    var onAuthorizationDenied: (() -> Void)?
    private(set) var isRunning = false
    var sample: LocationSample?

    func start(background: Bool) {
        isRunning = true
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

    @Test func aGroupThatWasFullIsNotOfferedAgain() {
        let h = RideHarness()
        h.model.group.name = "Asha"
        h.model.joinGroup(GroupInvite())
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
}
