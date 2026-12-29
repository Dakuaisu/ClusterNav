import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct OnDeviceDirectionsClientTests {
    /// Work waits here until the test lets it go on, as it does on the engine's queue.
    private final class Queue: @unchecked Sendable {
        private var waiting: [@Sendable () -> Void] = []
        func add(_ work: @escaping @Sendable () -> Void) { waiting.append(work) }
        func run() {
            let now = waiting
            waiting = []
            now.forEach { $0() }
        }
    }

    private let engine = FakeRouteEngine()
    private let queue = Queue()
    private let client: OnDeviceDirectionsClient
    private let query = DirectionsQuery(origin: Coordinate(latitude: 36.044, longitude: 14.2395)!, destination: Coordinate(latitude: 36.0378, longitude: 14.2945)!,
                                        avoidTolls: false, avoidHighways: false, alternatives: false)

    init() throws {
        engine.answer = .success(String(decoding: try Fixtures.data("turns.json"), as: UTF8.self))
        client = OnDeviceDirectionsClient(router: OnDeviceRouter(engine: engine, packs: FakePacks(), executor: OnDeviceExecutor(
            work: { [queue] in queue.add($0) }, deliver: { answer in MainActor.assumeIsolated { answer() } })))
    }

    @Test func aCancelledRouteNeverAnswers() {
        var answers = 0
        client.calculate(query) { _ in answers += 1 }
        client.cancel()
        queue.run()
        #expect(answers == 0)
    }

    @Test func aNewRequestDropsTheOneBefore() {
        var answers: [String] = []
        client.calculate(query) { _ in answers.append("first") }
        client.calculate(query) { result in answers.append((try? result.get())?.first?.option.source == .onDevice ? "second" : "failed") }
        queue.run()
        #expect(answers == ["second"])
    }

    @Test func engineFailuresBecomeTheAppsOwn() {
        var failure: RouteRequestFailure?
        engine.answer = .failure(.engine(code: 442))
        client.calculate(query) { if case .failure(let why) = $0 { failure = why } }
        queue.run()
        #expect(failure == .noRoute)
    }
}
