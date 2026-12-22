import Foundation
import RideCore
import Testing
@testable import ClusterNav

private final class CheckpointWrites: @unchecked Sendable {
    private let lock = NSLock()
    private var counts: [String: Int] = [:]
    func add(_ url: URL) { lock.lock(); defer { lock.unlock() }; counts[url.lastPathComponent, default: 0] += 1 }
    func count(_ name: String) -> Int { lock.lock(); defer { lock.unlock() }; return counts[name, default: 0] }
}

@MainActor
struct TrackCheckpointTests {
    let start = Date(timeIntervalSince1970: 1_700_000_000)
    let point = Coordinate(latitude: 12.97, longitude: 77.59)!

    @Test func checkpointWritesOnceWithMatchingNavigation() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        let writes = CheckpointWrites()
        let io = RecordIO(write: { data, url in writes.add(url); try RecordIO.real.write(data, url) },
                          excludeFromBackup: RecordIO.real.excludeFromBackup)
        let store = RideTrackStore(directory: directory, defaults: defaults, io: io)
        let id = RideID(), time = start.addingTimeInterval(20)
        store.setEnabled(true); store.begin(id, startedAt: start)
        let before = writes.count("\(id).json"), indexBefore = writes.count("index.json")
        let sample = LocationSample(coordinate: point, horizontalAccuracy: 5, timestamp: time)
        let measured = MonotonicInstant(offset: .zero)
        let snapshot = NavigationSnapshot(session: SessionID(), generation: RouteGeneration(0), observedAt: measured, state: .active)
        let navigation = try #require(TrackNavigation.capture(snapshot, intent: .clear(.noStep), delivery: .linkDown, linkReady: false))
        #expect(store.add(sample, now: time, awaitingNavigation: true))
        #expect(writes.count("\(id).json") == before)
        store.attachNavigation(navigation, timestamp: start)
        #expect(writes.count("\(id).json") == before)
        store.attachNavigation(navigation, timestamp: time)
        #expect(writes.count("\(id).json") == before + 1)
        #expect(writes.count("index.json") == indexBefore + 1)
        let loaded = RideTrackStore(directory: directory, defaults: defaults)
        #expect(loaded.route(id)?.segments.last?.last?.navigation == navigation)
    }

    @Test func standaloneCheckpointAndLifecycleFlushPendingOnce() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        let writes = CheckpointWrites()
        let io = RecordIO(write: { data, url in writes.add(url); try RecordIO.real.write(data, url) },
                          excludeFromBackup: RecordIO.real.excludeFromBackup)
        let store = RideTrackStore(directory: directory, defaults: defaults, io: io)
        let id = RideID()
        store.setEnabled(true); store.begin(id, startedAt: start)
        func add(_ seconds: Double, awaiting: Bool) {
            let time = start.addingTimeInterval(seconds)
            #expect(store.add(LocationSample(coordinate: point, horizontalAccuracy: 5, timestamp: time),
                              now: time, awaitingNavigation: awaiting))
        }
        let before = writes.count("\(id).json")
        add(20, awaiting: false)
        #expect(writes.count("\(id).json") == before + 1)
        add(40, awaiting: true)
        #expect(writes.count("\(id).json") == before + 1)
        store.pause()
        #expect(writes.count("\(id).json") == before + 2)
        store.resume(id, at: start.addingTimeInterval(41))
        add(61, awaiting: true)
        let priorFinish = writes.count("\(id).json")
        store.finish(id, now: start.addingTimeInterval(62))
        #expect(writes.count("\(id).json") == priorFinish + 1)
        #expect(RideTrackStore(directory: directory, defaults: defaults).route(id)?.pointCount == 3)
    }

    @Test func missingSnapshotFallsBackAndStaleCallbacksCannotFlushReplacement() async {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        let writes = CheckpointWrites()
        let io = RecordIO(write: { data, url in writes.add(url); try RecordIO.real.write(data, url) },
                          excludeFromBackup: RecordIO.real.excludeFromBackup)
        let store = RideTrackStore(directory: directory, defaults: defaults, io: io)
        let id = RideID(), replacement = RideID()
        store.setEnabled(true); store.begin(id, startedAt: start)
        func add(_ seconds: Double) {
            let time = start.addingTimeInterval(seconds)
            #expect(store.add(LocationSample(coordinate: point, horizontalAccuracy: 5, timestamp: time),
                              now: time, awaitingNavigation: true))
        }
        let before = writes.count("\(id).json")
        add(20)
        await withCheckedContinuation { continuation in DispatchQueue.main.async { continuation.resume() } }
        #expect(writes.count("\(id).json") == before + 1)
        add(40)
        store.begin(replacement, startedAt: start.addingTimeInterval(41))
        let oldCount = writes.count("\(id).json"), newCount = writes.count("\(replacement).json")
        await withCheckedContinuation { continuation in DispatchQueue.main.async { continuation.resume() } }
        #expect(writes.count("\(id).json") == oldCount)
        #expect(writes.count("\(replacement).json") == newCount)
        #expect(RideTrackStore(directory: directory, defaults: defaults).route(id)?.pointCount == 2)
    }

    @Test func unrelatedSnapshotDoesNotConsumeMatchingFix() throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        let spy = SpyProvider()
        let timers = ManualRideTimers(clock: ManualClock(wallNow: start))
        let model = AppModel(configuration: AppConfiguration(navigationProvider: .apple, googleAPIKey: nil,
                                                             liveNavigationAuthorized: false, provenStatusProfile: nil),
                             defaults: defaults, provider: spy, dependencies: .virtual(timers, storage: directory))
        model.locationAuthorization = { .authorizedWhenInUse }
        model.tracks.setEnabled(true)
        model.propose(point); model.confirmDestination(label: "", saveAsFavourite: false)
        spy.pendingRoute?(.success(spy.options)); model.startNavigation()
        let session = try #require(spy.requests.first?.session)
        let id = try #require(model.ride?.id)
        timers.advance(by: .seconds(20))
        let measured = timers.clock.now
        let sample = LocationSample(coordinate: point, horizontalAccuracy: 5, timestamp: timers.clock.wallNow)
        spy.onFix?(AdmittedFix(sample: sample, measuredAt: measured, expiresAt: measured + .seconds(5)))
        func snapshot(_ session: SessionID, _ measurement: MonotonicInstant) -> NavigationSnapshot {
            NavigationSnapshot(session: session, generation: RouteGeneration(0), observedAt: measured, state: .active,
                               step: GuidanceStep(maneuver: .unsupported, distanceMetres: 123, sequence: 7),
                               measurementAt: measurement)
        }
        spy.onSnapshot?(snapshot(SessionID(), measured))
        var wrongGeneration = snapshot(session, measured)
        wrongGeneration.generation = RouteGeneration(1)
        spy.onSnapshot?(wrongGeneration)
        spy.onSnapshot?(snapshot(session, measured + .milliseconds(-1)))
        spy.onSnapshot?(snapshot(session, measured))
        #expect(model.tracks.route(id)?.segments.last?.last?.navigation?.sequence == 7)
        #expect(RideTrackStore(directory: directory, defaults: defaults).route(id)?.segments.last?.last?.navigation?.sequence == 7)
        timers.advance(by: .seconds(1))
        let later = timers.clock.now
        let laterSample = LocationSample(coordinate: point, horizontalAccuracy: 5, timestamp: timers.clock.wallNow)
        spy.onFix?(AdmittedFix(sample: laterSample, measuredAt: later, expiresAt: later + .seconds(5)))
        timers.advance(by: .seconds(5))
        spy.onSnapshot?(NavigationSnapshot(session: session, generation: RouteGeneration(0), observedAt: later,
                                           state: .active, measurementAt: later))
        #expect(model.tracks.route(id)?.segments.last?.last?.navigation == nil)
    }
}
