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

private final class TrackWriteThreads: @unchecked Sendable {
    private let lock = NSLock()
    private var recorded: [Bool] = []
    func add() { lock.lock(); defer { lock.unlock() }; recorded.append(Thread.isMainThread) }
    func reset() { lock.lock(); defer { lock.unlock() }; recorded = [] }
    var values: [Bool] { lock.lock(); defer { lock.unlock() }; return recorded }
}

private final class TrackWriteFailure: @unchecked Sendable {
    private let lock = NSLock()
    private var failing = false
    func enable() { lock.lock(); defer { lock.unlock() }; failing = true }
    func disable() { lock.lock(); defer { lock.unlock() }; failing = false }
    var isEnabled: Bool { lock.lock(); defer { lock.unlock() }; return failing }
}

private final class TrackWriteBarrier: @unchecked Sendable {
    private let lock = NSLock()
    private var mode = 0
    let completed = DispatchSemaphore(value: 0)

    func arm(failing: Bool) { lock.lock(); defer { lock.unlock() }; mode = failing ? 1 : 2 }
    func write(_ data: Data, to url: URL) throws {
        lock.lock()
        let mode = mode
        lock.unlock()
        guard url.lastPathComponent != "index.json", mode != 0 else { return try RecordIO.real.write(data, url) }
        if mode == 1 {
            completed.signal()
            throw CocoaError(.fileWriteOutOfSpace)
        }
        try RecordIO.real.write(data, url)
        completed.signal()
    }
}

@MainActor
struct TrackCheckpointTests {
    let start = Date(timeIntervalSince1970: 1_700_000_000)
    let point = Coordinate(latitude: 12.97, longitude: 77.59)!

    /// A pause and finish must save the latest fixes without encoding them on the UI thread.
    @Test func pauseAndFinishWriteTracksOffTheMainThread() async throws {
        let directory = TestStorage.directory(), defaults = UserDefaults(suiteName: UUID().uuidString)!
        defer { try? FileManager.default.removeItem(at: directory) }
        let threads = TrackWriteThreads()
        let io = RecordIO(write: { data, url in
            if url.lastPathComponent != "index.json" { threads.add() }
            try RecordIO.real.write(data, url)
        }, excludeFromBackup: RecordIO.real.excludeFromBackup)
        let store = RideTrackStore(directory: directory, defaults: defaults, io: io), id = RideID()
        store.setEnabled(true)
        store.begin(id, startedAt: start)
        store.add(LocationSample(coordinate: point, horizontalAccuracy: 5, timestamp: start), now: start)
        threads.reset()
        store.pause()
        await store.settle()
        #expect(threads.values == [false])
        #expect(RideTrackStore(directory: directory, defaults: defaults).route(id)?.pointCount == 1)
        store.resume(id, at: start.addingTimeInterval(1))
        threads.reset()
        store.finish(id, now: start.addingTimeInterval(2))
        #expect(store.tracks.first?.endedAt == start.addingTimeInterval(2))
        await store.settle()
        #expect(threads.values == [false])
        #expect(RideTrackStore(directory: directory, defaults: defaults).route(id)?.endedAt == start.addingTimeInterval(2))
    }

    /// Closing a draft left by a stopped app can involve a large track file too.
    @Test func closingAbandonedDraftsWritesOffTheMainThread() async throws {
        let directory = TestStorage.directory(), defaults = UserDefaults(suiteName: UUID().uuidString)!
        defer { try? FileManager.default.removeItem(at: directory) }
        let threads = TrackWriteThreads()
        let io = RecordIO(write: { data, url in
            if url.lastPathComponent != "index.json" { threads.add() }
            try RecordIO.real.write(data, url)
        }, excludeFromBackup: RecordIO.real.excludeFromBackup)
        let id = RideID(), first = RideTrackStore(directory: directory, defaults: defaults, io: io)
        first.setEnabled(true)
        first.begin(id, startedAt: start)
        first.add(LocationSample(coordinate: point, horizontalAccuracy: 5, timestamp: start), now: start)
        first.flush()
        let reopened = RideTrackStore(directory: directory, defaults: defaults, io: io)
        threads.reset()
        reopened.closeAbandonedDrafts()
        await reopened.settle()
        #expect(threads.values == [false])
        #expect(RideTrackStore(directory: directory, defaults: defaults).route(id)?.endedAt == start)
    }

    /// A failed ending must be corrected after the queued write has completed.
    @Test func aFailedQueuedFinishCorrectsThePublishedTrack() async {
        let directory = TestStorage.directory(), defaults = UserDefaults(suiteName: UUID().uuidString)!
        defer { try? FileManager.default.removeItem(at: directory) }
        let failure = TrackWriteFailure()
        let io = RecordIO(write: { data, url in
            if url.lastPathComponent != "index.json", failure.isEnabled { throw CocoaError(.fileWriteOutOfSpace) }
            try RecordIO.real.write(data, url)
        }, excludeFromBackup: RecordIO.real.excludeFromBackup)
        let store = RideTrackStore(directory: directory, defaults: defaults, io: io), id = RideID()
        store.setEnabled(true)
        store.begin(id, startedAt: start)
        failure.enable()
        store.finish(id, now: start.addingTimeInterval(2))
        #expect(store.tracks.first?.endedAt == start.addingTimeInterval(2))
        await store.settle()
        #expect(store.tracks.first?.endedAt == nil && store.tracks.first?.complete == false && store.problem != nil)
    }

    /// A late failure for a deleted track must not alter a replacement recording.
    @Test func aLateFinishFailureDoesNotReplaceANewRecording() async {
        let directory = TestStorage.directory(), defaults = UserDefaults(suiteName: UUID().uuidString)!
        defer { try? FileManager.default.removeItem(at: directory) }
        let failure = TrackWriteFailure()
        let io = RecordIO(write: { data, url in
            if url.lastPathComponent != "index.json", failure.isEnabled { throw CocoaError(.fileWriteOutOfSpace) }
            try RecordIO.real.write(data, url)
        }, excludeFromBackup: RecordIO.real.excludeFromBackup)
        let store = RideTrackStore(directory: directory, defaults: defaults, io: io), id = RideID()
        store.setEnabled(true)
        store.begin(id, startedAt: start)
        failure.enable()
        store.finish(id, now: start.addingTimeInterval(2))
        #expect(store.delete(id))
        failure.disable()
        let later = start.addingTimeInterval(100)
        store.begin(id, startedAt: later)
        await store.settle()
        #expect(store.isRecording && store.tracks.first?.startedAt == later && store.tracks.first?.endedAt == nil)
    }

    /// A restart between the payload write and its callback must see the file's real state.
    @Test(arguments: [true, false])
    func aRestartBeforeFinishCallbackKeepsTheTrackState(_ fails: Bool) {
        let directory = TestStorage.directory(), defaults = UserDefaults(suiteName: UUID().uuidString)!
        defer { try? FileManager.default.removeItem(at: directory) }
        let barrier = TrackWriteBarrier()
        let io = RecordIO(write: { data, url in try barrier.write(data, to: url) }, excludeFromBackup: RecordIO.real.excludeFromBackup)
        let store = RideTrackStore(directory: directory, defaults: defaults, io: io), id = RideID()
        store.setEnabled(true)
        store.begin(id, startedAt: start)
        barrier.arm(failing: fails)
        let ended = start.addingTimeInterval(2)
        store.finish(id, now: ended)
        #expect(barrier.completed.wait(timeout: .now() + 5) == .success)
        let reopened = RideTrackStore(directory: directory, defaults: defaults)
        if fails {
            reopened.resume(id, at: start.addingTimeInterval(3))
            #expect(reopened.isRecording, "the draft file is still resumable")
        } else {
            #expect(reopened.tracks.first?.endedAt == ended, "the completed file is not shown as a draft")
        }
    }

    /// A failed index write must not leave a finished track permanently listed as a draft.
    @Test func aFinishedTrackRepairsAnUnwrittenFinishMarker() async {
        let directory = TestStorage.directory(), defaults = UserDefaults(suiteName: UUID().uuidString)!
        defer { try? FileManager.default.removeItem(at: directory) }
        let failure = TrackWriteFailure()
        let io = RecordIO(write: { data, url in
            if url.lastPathComponent == "index.json", failure.isEnabled { throw CocoaError(.fileWriteOutOfSpace) }
            try RecordIO.real.write(data, url)
        }, excludeFromBackup: RecordIO.real.excludeFromBackup)
        let store = RideTrackStore(directory: directory, defaults: defaults, io: io), id = RideID()
        store.setEnabled(true)
        store.begin(id, startedAt: start)
        store.describe(id, RideAbout(title: "Office"))
        failure.enable()
        let ended = start.addingTimeInterval(2)
        store.finish(id, now: ended)
        await store.settle()
        let reopened = RideTrackStore(directory: directory, defaults: defaults)
        #expect(reopened.tracks.first?.endedAt == ended && reopened.tracks.first?.about?.title == "Office")
        #expect(reopened.route(id)?.endedAt == ended)
    }

    @Test func checkpointWritesOnceWithMatchingNavigation() async throws {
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
        await store.settle()
        #expect(writes.count("\(id).json") == before + 1)
        #expect(writes.count("index.json") == indexBefore + 1)
        let loaded = RideTrackStore(directory: directory, defaults: defaults)
        #expect(loaded.route(id)?.segments.last?.last?.navigation == navigation)
    }

    @Test func standaloneCheckpointAndLifecycleFlushPendingOnce() async throws {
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
        await store.settle()
        #expect(writes.count("\(id).json") == before + 1)
        add(40, awaiting: true)
        #expect(writes.count("\(id).json") == before + 1)
        store.pause()
        await store.settle()
        #expect(writes.count("\(id).json") == before + 2)
        store.resume(id, at: start.addingTimeInterval(41))
        add(61, awaiting: true)
        let priorFinish = writes.count("\(id).json")
        store.finish(id, now: start.addingTimeInterval(62))
        await store.settle()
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
        await store.settle()
        #expect(writes.count("\(id).json") == before + 1)
        add(40)
        store.begin(replacement, startedAt: start.addingTimeInterval(41))
        let oldCount = writes.count("\(id).json"), newCount = writes.count("\(replacement).json")
        await withCheckedContinuation { continuation in DispatchQueue.main.async { continuation.resume() } }
        #expect(writes.count("\(id).json") == oldCount)
        #expect(writes.count("\(replacement).json") == newCount)
        #expect(RideTrackStore(directory: directory, defaults: defaults).route(id)?.pointCount == 2)
    }

    @Test func unrelatedSnapshotDoesNotConsumeMatchingFix() async throws {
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
        let fix = AdmittedFix(sample: sample, measuredAt: measured, expiresAt: measured + .seconds(5))
        spy.lastFix = fix
        spy.onFix?(fix)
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
        await model.tracks.settle()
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

    /// A checkpoint still being written must not outlive what the rider did next.
    @Test func slowCheckpointNeverOverwritesTheEndingOrRevivesADeletedTrack() async throws {
        let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: directory) }
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        let slow = RecordIO(write: { data, url in
            if url.lastPathComponent != "index.json" { Thread.sleep(forTimeInterval: 0.08) }
            try RecordIO.real.write(data, url)
        }, excludeFromBackup: RecordIO.real.excludeFromBackup)
        let store = RideTrackStore(directory: directory, defaults: defaults, io: slow)
        store.setEnabled(true)
        func ride(_ id: RideID) {
            store.begin(id, startedAt: start)
            for second in [20.0, 21, 22] {
                store.add(LocationSample(coordinate: point, horizontalAccuracy: 5, timestamp: start.addingTimeInterval(second)),
                          now: start.addingTimeInterval(second))
            }
        }
        let finished = RideID(), deleted = RideID()
        ride(finished)
        store.finish(finished, now: start.addingTimeInterval(23))
        ride(deleted)
        #expect(store.delete(deleted))
        await store.settle()

        let reloaded = RideTrackStore(directory: directory, defaults: defaults)
        #expect(reloaded.route(finished)?.pointCount == 3 && reloaded.route(finished)?.endedAt != nil)
        #expect(await reloaded.loadRoute(finished) == reloaded.route(finished))
        #expect(reloaded.route(deleted) == nil && !reloaded.tracks.contains { $0.id == deleted })
    }
}
