import Foundation
import Observation
import OSLog
import RideCore

/// Why the routing engine on the phone gave no answer. Its own message isn't kept: it can hold part of the request.
enum OnDeviceEngineFailure: Error, Equatable, Sendable {
    /// Nothing is installed, or what is installed failed its check.
    case notReady
    case engine(code: Int)
}

/// A routing engine that reads tiles from the phone: JSON in and out. Its calls block, some of them for seconds, so only
/// `OnDeviceRouter` makes them, on its queue. They throw `OnDeviceEngineFailure`.
protocol RawRouteEngine: AnyObject, Sendable {
    func open(tileDirectory: URL, cacheBytes: Int) throws
    func route(_ request: String) throws -> String
    func close()
}

/// A short route that the installed tiles are known to have.
struct RouteProbe: Equatable, Sendable {
    let from: Coordinate
    let to: Coordinate

    fileprivate var request: String {
        func place(_ at: Coordinate) -> String { #"{"lat":\#(at.latitude),"lon":\#(at.longitude)}"# }
        return #"{"costing":"motorcycle","directions_type":"none","locations":[\#(place(from)),\#(place(to))]}"#
    }
}

/// The loose tiles of every installed routing pack, in one folder and from one build.
struct RoutingTiles: Equatable, Sendable {
    let directory: URL
    let buildID: String
    let probe: RouteProbe
    let largestTileBytes: Int

    /// The engine refuses a tile that is larger than its cache, and a cache as large as it likes would cost the app its memory.
    var cacheBytes: Int { min(max(200_000_000, 4 * largestTileBytes), 400_000_000) }
}

@MainActor
protocol RoutingPackSource: AnyObject {
    var routingTiles: RoutingTiles? { get }
    func routingCovers(_ place: Coordinate) -> Bool
}

/// No offline maps.
@MainActor
final class NoRoutingPacks: RoutingPackSource {
    var routingTiles: RoutingTiles? { nil }
    func routingCovers(_ place: Coordinate) -> Bool { false }
}

/// Where the engine works and where its answers go. Tests do both at once.
struct OnDeviceExecutor: Sendable {
    var work: @Sendable (@escaping @Sendable () -> Void) -> Void
    var deliver: @Sendable (@escaping @MainActor @Sendable () -> Void) -> Void

    static let live = queue("com.n250ride.on-device-router", qos: .userInitiated)

    static func queue(_ label: String, qos: DispatchQoS) -> OnDeviceExecutor {
        let queue = DispatchQueue(label: label, qos: qos)
        return OnDeviceExecutor(work: { queue.async(execute: $0) },
                                deliver: { answer in DispatchQueue.main.async { MainActor.assumeIsolated { answer() } } })
    }
}

/// Finds routes on the phone, one at a time and never on the main thread. Nothing is opened before a ride needs it.
@MainActor
@Observable
final class OnDeviceRouter {
    enum State: Equatable {
        /// No tiles are installed.
        case empty
        case idle
        /// The engine is open and has found its known route.
        case ready
        /// It hasn't, and isn't asked again until the tiles change.
        case broken(code: Int)
    }

    private(set) var state: State
    var canAnswer: Bool { state == .idle || state == .ready }

    @ObservationIgnored private let packs: RoutingPackSource
    @ObservationIgnored private let executor: OnDeviceExecutor
    @ObservationIgnored private let worker: Worker
    /// Tiles are being moved. What is asked meanwhile waits for the new ones.
    @ObservationIgnored private var changes = 0
    @ObservationIgnored private var waiting: [@MainActor () -> Void] = []

    init(engine: RawRouteEngine, packs: RoutingPackSource, executor: OnDeviceExecutor = .live) {
        self.packs = packs
        self.executor = executor
        worker = Worker(engine: engine)
        state = packs.routingTiles == nil ? .empty : .idle
    }

    func covers(_ a: Coordinate, _ b: Coordinate) -> Bool { canAnswer && packs.routingCovers(a) && packs.routingCovers(b) }

    /// `transform` works on the engine's queue too, because its answer to a long trip is large.
    func route<T: Sendable>(_ request: String, transform: @escaping @Sendable (Result<String, OnDeviceEngineFailure>) -> T,
                            completion: @escaping @MainActor (T) -> Void) {
        guard changes == 0 else { return waiting.append { [weak self] in self?.route(request, transform: transform, completion: completion) } }
        let tiles = canAnswer ? packs.routingTiles : nil
        executor.work { [weak self, worker, executor] in
            let (answer, state) = worker.route(request, on: tiles)
            let value = transform(answer)
            executor.deliver { [weak self] in
                if let state { self?.state = state }
                completion(value)
            }
        }
    }

    /// Opens the engine ahead of need: the first route off the route shouldn't have to wait for it.
    func warmUp() {
        guard changes == 0, state == .idle, let tiles = packs.routingTiles else { return }
        executor.work { [weak self, worker, executor] in
            let state = worker.open(tiles)
            executor.deliver { [weak self] in self?.state = state }
        }
    }

    /// Gives the memory back. The next route opens the engine again.
    func release() {
        guard state == .ready else { return }
        executor.work { [weak self, worker, executor] in
            worker.close()
            executor.deliver { [weak self] in if self?.state == .ready { self?.state = .idle } }
        }
    }

    /// The only way routing tiles may be added, replaced or removed: the engine keeps an index of them and files open.
    /// `change` runs while no engine does, so it should only move and delete what was prepared elsewhere.
    func changeTiles(_ change: @escaping @Sendable () -> Void, completion: @escaping @MainActor () -> Void) {
        changes += 1
        executor.work { [weak self, worker, executor] in
            worker.close()
            change()
            executor.deliver { [weak self] in
                // The source may learn of its new tiles only here.
                completion()
                guard let self else { return }
                changes -= 1
                guard changes == 0 else { return }
                state = packs.routingTiles == nil ? .empty : .idle
                let next = waiting
                waiting = []
                next.forEach { $0() }
            }
        }
    }

    /// What happens on the queue, and nowhere else: that is why it may be passed there unchecked.
    private final class Worker: @unchecked Sendable {
        private let engine: RawRouteEngine
        private var opened: RoutingTiles?
        /// Times, counts and codes only: never a place or the engine's own words.
        private static let log = Logger(subsystem: "com.n250ride", category: "routing")

        init(engine: RawRouteEngine) { self.engine = engine }

        /// The state is nil when nothing about it has changed.
        func route(_ request: String, on tiles: RoutingTiles?) -> (Result<String, OnDeviceEngineFailure>, State?) {
            guard let tiles else { return (.failure(.notReady), nil) }
            let state = open(tiles)
            guard state == .ready else { return (.failure(.notReady), state) }
            let started = ContinuousClock.now
            let answer = Result { try engine.route(request) }.mapError(Self.failure)
            switch answer {
            case .success(let json): Self.log.info("route found in \(Self.milliseconds(since: started)) ms, \(json.utf8.count) bytes")
            case .failure(let failure): Self.log.info("no route after \(Self.milliseconds(since: started)) ms: \(Self.code(failure))")
            }
            return (answer, state)
        }

        /// Bad tiles don't show when the engine opens, only when it looks for a road. So it has to find one it is known to have.
        func open(_ tiles: RoutingTiles) -> State {
            guard opened != tiles else { return .ready }
            close()
            let started = ContinuousClock.now
            do {
                try engine.open(tileDirectory: tiles.directory, cacheBytes: tiles.cacheBytes)
                _ = try engine.route(tiles.probe.request)
            } catch {
                engine.close()
                let code = Self.code(Self.failure(error))
                Self.log.error("the offline map failed its check: \(code)")
                return .broken(code: code)
            }
            opened = tiles
            Self.log.info("engine open and checked in \(Self.milliseconds(since: started)) ms")
            return .ready
        }

        func close() {
            guard opened != nil else { return }
            engine.close()
            opened = nil
        }

        private static func failure(_ error: Error) -> OnDeviceEngineFailure { error as? OnDeviceEngineFailure ?? .engine(code: -1) }

        private static func code(_ failure: OnDeviceEngineFailure) -> Int { if case .engine(let code) = failure { code } else { -1 } }

        private static func milliseconds(since start: ContinuousClock.Instant) -> Int { Int((ContinuousClock.now - start) / .milliseconds(1)) }
    }
}

enum OnDeviceEngineFactory {
    /// Nil in a build without the routing library.
    static func make() -> RawRouteEngine? {
        #if canImport(Valhalla) && canImport(ValhallaConfigModels)
        ValhallaEngine()
        #else
        nil
        #endif
    }
}
