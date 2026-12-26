import Testing
@testable import RideCore

@Suite("Map camera on a ride")
struct FollowCameraTests {
    private func settled(_ kmh: Double, turn: Double? = nil) -> FollowCamera {
        var camera = FollowCamera()
        for _ in 0..<30 { camera.update(speed: kmh / 3.6, metresToTurn: turn) }
        return camera
    }

    @Test func fasterMeansFurtherAwayAndMoreRoadAhead() {
        let alley = settled(20), road = settled(55), highway = settled(100)
        #expect(alley.distance < 710 && alley.pitch < 1)
        #expect(road.distance > 1_200 && road.distance < 1_500)
        #expect(highway.distance > 2_000 && highway.distance < 2_600 && highway.pitch > 40)
        #expect(alley.aheadMetres < road.aheadMetres && road.aheadMetres < highway.aheadMetres)
    }

    @Test func aStrangeSpeedMovesNothing() {
        var camera = settled(80)
        let before = camera
        for speed in [Double.nan, .infinity, -.infinity] { camera.update(speed: speed, metresToTurn: 100) }
        #expect(camera == before)
    }

    @Test func aTurnBringsItCloserWithoutAJump() {
        var camera = settled(80)
        let before = camera.distance
        camera.update(speed: 80 / 3.6, metresToTurn: 240)
        #expect(camera.distance < before && camera.distance > before * 0.6)
        #expect(settled(80, turn: 200).distance < 710)
        #expect(settled(80, turn: 900).distance > 1_900)
    }
}
