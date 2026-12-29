import Foundation
import RideCore
@testable import ClusterNav

/// An engine that says what the test tells it to, and writes down what is done with it.
final class FakeRouteEngine: RawRouteEngine, @unchecked Sendable {
    private let lock = NSLock()
    private var log: [String] = []
    private var checks: Result<String, OnDeviceEngineFailure> = .success("{}")
    private var answers: Result<String, OnDeviceEngineFailure> = .success("{}")
    private var mainThread = false

    var events: [String] { lock.withLock { log } }
    var wasOnTheMainThread: Bool { lock.withLock { mainThread } }
    /// To the route that is known to exist.
    var check: Result<String, OnDeviceEngineFailure> {
        get { lock.withLock { checks } }
        set { lock.withLock { checks = newValue } }
    }
    var answer: Result<String, OnDeviceEngineFailure> {
        get { lock.withLock { answers } }
        set { lock.withLock { answers = newValue } }
    }

    func note(_ event: String) {
        lock.withLock {
            log.append(event)
            if Thread.isMainThread { mainThread = true }
        }
    }

    func open(tileDirectory: URL, cacheBytes: Int) throws { note("open \(tileDirectory.lastPathComponent) \(cacheBytes / 1_000_000)") }

    func route(_ request: String) throws -> String {
        let isCheck = request.contains(#""directions_type":"none""#)
        note(isCheck ? "check" : "route")
        return try (isCheck ? check : answer).get()
    }

    func close() { note("close") }
}

@MainActor
final class FakePacks: RoutingPackSource {
    var routingTiles: RoutingTiles?
    var reach: (Coordinate) -> Bool = { _ in true }

    init(_ tiles: RoutingTiles? = FakePacks.tiles("one")) { routingTiles = tiles }

    func routingCovers(_ place: Coordinate) -> Bool { routingTiles != nil && reach(place) }

    static func tiles(_ name: String, largest: Int = 6_000_000) -> RoutingTiles {
        let place = Coordinate(latitude: 12.97, longitude: 77.59)!
        return RoutingTiles(directory: URL(filePath: "/tiles/\(name)"), buildID: name, probe: RouteProbe(from: place, to: FakeDirections.point(place, x: 900, y: 0)),
                            largestTileBytes: largest)
    }
}

extension OnDeviceExecutor {
    /// Both at once, for tests about what happens and not about where.
    static let immediate = OnDeviceExecutor(work: { $0() }, deliver: { answer in MainActor.assumeIsolated { answer() } })
}
