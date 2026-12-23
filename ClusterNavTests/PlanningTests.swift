import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct PlanningTests {
    let h = RideHarness()

    private func at(_ x: Double, _ y: Double) -> Coordinate { FakeDirections.point(h.office, x: x, y: y) }

    // MARK: Stop order

    private func stop(_ name: String, _ y: Double) -> RideDestination { RideDestination(coordinate: at(0, y), label: name, provenance: .saved) }

    private func locate() {
        h.spy.lastFix = AdmittedFix(sample: LocationSample(coordinate: at(0, 0), horizontalAccuracy: 5, timestamp: h.clock.wallNow),
                                    measuredAt: h.clock.now, expiresAt: h.clock.now + .seconds(5))
    }

    @Test func aShorterOrderShowsWhatItSavesByRoad() async {
        var asked = 0
        h.model.legTravel = { from, to, _ in
            asked += 1
            return LegTravel(seconds: from.distance(to: to) / 10, metres: from.distance(to: to))
        }
        let stops = [stop("C", 6_000), stop("A", 2_000), stop("B", 4_000)]
        guard case .unknown = await h.model.shorterOrder(of: stops, to: at(0, 9_000)) else { Issue.record("no position yet"); return }
        locate()
        guard case .better(let best, let saved) = await h.model.shorterOrder(of: stops, to: at(0, 9_000)) else { Issue.record("expected a better order"); return }
        #expect(best.map(\.label) == ["A", "B", "C"] && abs(saved.metres - 8_000) < 100 && abs(saved.seconds - 800) < 10)
        #expect(asked <= 8)
        #expect(await h.model.shorterOrder(of: best, to: at(0, 9_000)) == .alreadyBest)
    }

    @Test func anOrderThatIsOnlyShorterOnTheMapIsNotSuggested() async {
        locate()
        h.model.legTravel = { _, _, _ in LegTravel(seconds: 600, metres: 5_000) }
        let stops = [stop("B", 4_000), stop("A", 2_000)]
        #expect(await h.model.shorterOrder(of: stops, to: at(0, 9_000)) == .alreadyBest)
        h.model.legTravel = { _, _, _ in nil }
        guard case .unknown = await h.model.shorterOrder(of: stops, to: at(0, 9_000)) else { Issue.record("offline"); return }
    }
}
