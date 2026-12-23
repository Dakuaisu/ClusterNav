import Testing
@testable import RideCore

@Suite("Best order of stops")
struct StopOrderTests {
    private func metres(_ order: [Int], _ stops: [Coordinate], _ end: Coordinate) -> Double {
        let way = [at(0, 0)] + order.map { stops[$0] } + [end]
        return zip(way, way.dropFirst()).reduce(0) { $0 + $1.0.distance(to: $1.1) }
    }

    @Test func stopsAlongTheWayAreVisitedInTurn() {
        let stops = [at(0, 6_000), at(0, 2_000), at(0, 8_000), at(0, 4_000)]
        #expect(StopPlanner.bestOrder(of: stops, from: at(0, 0), to: at(0, 10_000)) == [1, 3, 0, 2])
        #expect(StopPlanner.bestOrder(of: [at(5, 5)], from: at(0, 0), to: at(0, 10)) == [0])
    }

    @Test func noOtherOrderIsShorter() {
        let stops = [at(3_000, 500), at(-2_000, 4_000), at(1_000, 7_000), at(4_000, 3_000), at(-500, 1_000), at(2_500, 5_500)]
        let end = at(500, 9_000)
        let best = StopPlanner.bestOrder(of: stops, from: at(0, 0), to: end)
        #expect(best.sorted() == Array(0..<6))
        func orders(_ left: [Int]) -> [[Int]] { left.isEmpty ? [[]] : left.flatMap { i in orders(left.filter { $0 != i }).map { [i] + $0 } } }
        #expect(metres(best, stops, end) <= orders(Array(0..<6)).map { metres($0, stops, end) }.min()! + 0.01)
    }
}
