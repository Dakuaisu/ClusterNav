import CryptoKit
import Foundation
import RideCore
@testable import ClusterNav

@MainActor
final class FakeSpeech: SpeechClient {
    var onFinish: ((Int) -> Void)?
    var voiceIdentifier: String?
    var language: SpeechLanguage {
        get {
            languageQuestions += 1
            return chosen
        }
        set { chosen = newValue }
    }
    private var chosen = SpeechLanguage.english
    /// iOS may take as long as it likes to answer the first one.
    private(set) var languageQuestions = 0
    private(set) var spoken: [(text: String, tag: Int)] = []
    private(set) var stops = 0

    private(set) var wakes: [(mode: HeadsetWake, lead: Duration)] = []
    func speak(_ text: String, tag: Int, wake: HeadsetWake, lead: Duration) {
        spoken.append((text, tag))
        wakes.append((wake, lead))
    }
    func stop() { stops += 1 }
    private(set) var rebuilds = 0
    func rebuild() { rebuilds += 1 }

    /// The synthesizer finished the utterance with this tag.
    func finish(_ tag: Int? = nil) { onFinish?(tag ?? spoken.last?.tag ?? 0) }
    var texts: [String] { spoken.map(\.text) }
}

@MainActor
final class FakeAudio: AudioSessionClient {
    var onInterruption: ((Bool) -> Void)?
    var onRouteChange: ((AudioRouteChange) -> Void)?
    var onReset: (() -> Void)?
    var outputName = "Helmet"
    var isExternalOutput = true
    var isHandsFreeOutput = false
    var activationSucceeds = true
    private(set) var log: [String] = []

    func activate() -> Bool {
        log.append(activationSucceeds ? "activate" : "activate-failed")
        return activationSucceeds
    }

    func deactivate() { log.append("deactivate") }

    func headsetRemoved() {
        outputName = "iPhone"
        isExternalOutput = false
        isHandsFreeOutput = false
        onRouteChange?(.outputLost)
    }

    func headsetConnected() {
        outputName = "Helmet"
        isExternalOutput = true
        isHandsFreeOutput = false
        onRouteChange?(.outputAdded)
    }
}

@MainActor
final class FakeCalls: CallStateSource {
    var onChange: ((Bool, Bool) -> Void)?
    var callInProgress = false

    func set(_ active: Bool, another: Bool? = nil) {
        let isNew = another ?? (active && !callInProgress)
        callInProgress = active
        onChange?(active, isNew)
    }
}

@MainActor
final class FakeActivitySink: ActivitySink {
    enum Call: Equatable {
        case start(String)
        case update(headline: String, staleDate: Date?)
        case end
        case endAll(except: String?)
    }

    private(set) var calls: [Call] = []
    private(set) var updatedStates: [RideActivityAttributes.ContentState] = []
    /// Simulates a slow ActivityKit: each update waits this long before recording.
    var updateDelay: Duration = .zero

    private(set) var startedUntil: Date?
    private(set) var initialHeadline: String?
    var isGone = false

    func start(destination: String, state: RideActivityAttributes.ContentState, staleDate: Date?) -> String? {
        calls.append(.start(destination))
        startedUntil = staleDate
        initialHeadline = state.headline
        isGone = false
        return "activity"
    }

    func isShowing(_ id: String) -> Bool { !isGone }

    func update(_ id: String, state: RideActivityAttributes.ContentState, staleDate: Date?) async {
        if updateDelay > .zero { try? await Task.sleep(for: updateDelay) }
        calls.append(.update(headline: state.headline, staleDate: staleDate))
        updatedStates.append(state)
    }

    func end(_ id: String) async { calls.append(.end) }
    func endAll(except current: @MainActor () -> String?) async { calls.append(.endAll(except: current())) }

    var staleDates: [Date?] {
        calls.compactMap { if case .update(_, let date) = $0 { date } else { nil } }
    }
}

enum TestStorage {
    static func directory() -> URL {
        FileManager.default.temporaryDirectory.appendingPathComponent("ClusterNavTests-\(UUID().uuidString)", isDirectory: true)
    }
}

extension AppDependencies {
    /// Real time (for tests that rely on the route gate's debounce), fake platform services.
    @MainActor
    static func test(storage: URL = TestStorage.directory(), calls: FakeCalls = FakeCalls(),
                     speech: FakeSpeech = FakeSpeech(), audio: FakeAudio = FakeAudio()) -> AppDependencies {
        AppDependencies(clock: SystemRideClock(), timers: SystemRideTimers(), storage: storage, calls: calls,
                         speech: speech, audio: audio, liveActivities: false, activitySink: FakeActivitySink(),
                         startBluetooth: false, parking: FakeParkingLocator(), connectivity: FakeConnectivity(),
                         reminderScheduler: FakeReminderScheduler(), vaultKeys: FakeVaultKeyStore())
    }

    /// Virtual time: nothing happens until the test advances the timers.
    @MainActor
    static func virtual(_ timers: ManualRideTimers, storage: URL = TestStorage.directory(), calls: FakeCalls = FakeCalls(),
                        speech: FakeSpeech = FakeSpeech(), audio: FakeAudio = FakeAudio(),
                        activities: FakeActivitySink? = nil,
                        parking: FakeParkingLocator = FakeParkingLocator(),
                        groupTransport: GroupTransport = FakeGroupTransport(),
                        connectivity: Connectivity = FakeConnectivity(), networkBars: Int = 4, radio: FakeRadio? = nil,
                        publishWidgets: @escaping @MainActor (WidgetSnapshot) -> Bool = { _ in true },
                        onDeviceRouter: OnDeviceRouter? = nil, packs: OfflinePackStore? = nil, mapPacks: (any MapPackSource)? = nil,
                          makeMapSurface: OfflineMapController.MakeSurface? = nil,
                          reminderScheduler: FakeReminderScheduler = FakeReminderScheduler(),
                          vaultKeys: any VaultKeyStore = FakeVaultKeyStore(),
                          roadAlertQuery: RoadAlerts.Query? = nil,
                        weatherClient: (any WeatherClient)? = nil) -> AppDependencies {
        AppDependencies(clock: timers.clock, timers: timers, storage: storage, calls: calls, speech: speech, audio: audio,
                         liveActivities: activities != nil, activitySink: activities ?? FakeActivitySink(),
                         startBluetooth: radio != nil, radio: radio, parking: parking, connectivity: connectivity,
                         networkBars: { networkBars }, publishWidgets: publishWidgets, groupTransport: { groupTransport },
                         onDeviceRouter: onDeviceRouter, packs: packs, mapPacks: mapPacks, makeMapSurface: makeMapSurface,
                         reminderScheduler: reminderScheduler, vaultKeys: vaultKeys, roadAlertQuery: roadAlertQuery, weatherClient: weatherClient)
    }
}

final class FakeVaultKeyStore: VaultKeyStore, @unchecked Sendable {
    private let lock = NSLock()
    private var stored: SymmetricKey?
    private var creations = 0
    var biometricState: VaultBiometricState { .unknown }

    private func get() -> SymmetricKey {
        lock.lock(); defer { lock.unlock() }
        if let stored { return stored }
        let key = SymmetricKey(size: .bits256)
        stored = key
        creations += 1
        return key
    }
    private func hasKey() -> Bool { lock.lock(); defer { lock.unlock() }; return stored != nil }
    private func erase() { lock.lock(); defer { lock.unlock() }; stored = nil }
    var creationCount: Int { lock.lock(); defer { lock.unlock() }; return creations }
    func key(reason: String) async throws -> SymmetricKey { get() }
    func exists() async throws -> Bool { hasKey() }
    func delete() async throws { erase() }
    func rebind(reason: String) async throws {}
}

@MainActor
final class FakeReminderScheduler: ReminderScheduler {
    var permissionGranted = true
    var permissionRequests = 0
    var requests: [String: ReminderRequest] = [:]
    var deliveredIDs: [String] = []
    var holdsSchedule = false
    private var held: CheckedContinuation<Void, Never>?
    private var started: CheckedContinuation<Void, Never>?
    private var completed: CheckedContinuation<Void, Never>?

    func requestPermission() async -> Bool { permissionRequests += 1; return permissionGranted }
    func schedule(_ request: ReminderRequest) async throws {
        if holdsSchedule {
            await withCheckedContinuation { continuation in
                held = continuation
                started?.resume()
                started = nil
            }
        }
        requests[request.id] = request
        completed?.resume()
        completed = nil
    }
    func cancel(_ identifiers: [String]) { for id in identifiers { requests.removeValue(forKey: id) } }
    func pending() async -> [String] { Array(requests.keys) }
    func delivered() async -> [String] { deliveredIDs }
    func removeDelivered(_ identifiers: [String]) { deliveredIDs.removeAll { identifiers.contains($0) } }
    func waitForSchedule() async {
        if held != nil { return }
        await withCheckedContinuation { started = $0 }
    }
    func releaseSchedule() { held?.resume(); held = nil }
    func waitForCompletion() async {
        if !requests.isEmpty { return }
        await withCheckedContinuation { completed = $0 }
    }
}

@MainActor
final class FakeParkingLocator: ParkingLocator {
    var pending: (@MainActor (LocationSample?) -> Void)?
    var requests = 0

    func locate(_ completion: @escaping @MainActor (LocationSample?) -> Void) {
        requests += 1
        pending = completion
    }

    func cancel() { pending = nil }
}

/// What relay/src/index.js does, in memory: every rider in a room hears the others.
@MainActor
final class FakeRelay {
    private typealias Held = (message: String, since: MonotonicInstant)
    var members: [FakeGroupTransport] = []
    /// Version 1 says nothing itself: it neither confirms messages nor keeps one.
    var version = 2
    /// The first rider's, to tell how long a message was held.
    var clock: RideClock?
    private var kept: [ObjectIdentifier: Held] = [:]
    private var last: [ObjectIdentifier: Held] = [:]
    private var now: MonotonicInstant { clock?.now ?? MonotonicInstant(offset: .zero) }

    func greet(_ rider: FakeGroupTransport) {
        if version > 1 { rider.onText?("relay \(version)") }
        for other in members where other !== rider && other.room == rider.room {
            for held in [kept[ObjectIdentifier(other)], last[ObjectIdentifier(other)]].compactMap({ $0 }) {
                rider.onText?("\(Int(now.duration(since: held.since).seconds * 1_000)) \(held.message)")
            }
        }
    }

    func forget(_ rider: FakeGroupTransport) {
        members.removeAll { $0 === rider }
        kept[ObjectIdentifier(rider)] = nil
        last[ObjectIdentifier(rider)] = nil
    }

    func forward(_ text: String, from sender: FakeGroupTransport) {
        guard let room = sender.room, members.contains(where: { $0 === sender }), !sender.isFlooding else { return }
        let keeps = text.hasPrefix("keep "), message = keeps ? String(text.dropFirst(5)) : text
        if keeps, version == 1 {
            sender.drop()
            sender.onClose?(4_002)
            return
        }
        if keeps { kept[ObjectIdentifier(sender)] = (message, now) }
        last[ObjectIdentifier(sender)] = keeps ? nil : (message, now)
        for member in members where member !== sender && member.room == room { member.onText?("0 " + message) }
        if version > 1, sender.answers { sender.onText?("got \(message.prefix(16))") }
    }
}

@MainActor
final class FakeGroupTransport: GroupTransport {
    var onOpen: (() -> Void)?
    var onText: ((String) -> Void)?
    var onAlive: ((Int) -> Void)?
    var onClose: ((Int?) -> Void)?
    let relay: FakeRelay
    private(set) var room: URL?
    private(set) var connects = 0
    private(set) var sent: [String] = []
    var reachable = true
    /// Pings, and messages if the relay confirms those.
    var answers = true
    /// Too much at once: the relay drops what comes, while Cloudflare goes on answering pings for it.
    var isFlooding = false

    init(relay: FakeRelay = FakeRelay()) { self.relay = relay }

    func connect(to url: URL) {
        connects += 1
        room = url
        guard reachable else { return }
        relay.members.append(self)
        onOpen?()
        relay.greet(self)
    }

    func send(_ text: String) {
        sent.append(text)
        relay.forward(text, from: self)
    }

    func ping(_ number: Int) { if answers { onAlive?(number) } }

    func close(after last: String?) {
        if let last { send(last) }
        drop()
    }

    func drop() {
        relay.forget(self)
        room = nil
    }
}

@MainActor
final class FakeConnectivity: Connectivity {
    private(set) var isOnline = true
    var isExpensive = false
    var isConstrained = false
    var onChange: ((Bool) -> Void)?

    func set(_ online: Bool) {
        isOnline = online
        onChange?(online)
    }
}
