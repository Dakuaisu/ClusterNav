import Testing
@testable import RideCore

@Suite("Map camera on a ride")
struct FollowCameraTests {
    private func settled(_ kmh: Double, turn: Double? = nil, bias: Int = 0) -> FollowCamera {
        var camera = FollowCamera(bias: bias)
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

    @Test func aRidersStepHoldsWhateverTheSpeed() {
        for (kmh, turn) in [(20, nil), (55, nil), (110, nil), (55, 200)] as [(Double, Double?)] {
            let plain = settled(kmh, turn: turn), further = settled(kmh, turn: turn, bias: 1), closer = settled(kmh, turn: turn, bias: -1)
            #expect(abs(further.distance / plain.distance - 1.5) < 0.015 && abs(closer.distance * 1.5 / plain.distance - 1) < 0.015, "\(kmh) km/h")
            #expect(further.pitch == plain.pitch && abs(further.aheadMetres / plain.aheadMetres - 1.5) < 0.015)
        }
    }

    @Test func aStepShowsAtOnceAndStopsAtTheLimit() {
        var camera = settled(80)
        let before = camera
        #expect(camera.nudge(by: -1) && camera.bias == -1)
        #expect(abs(camera.distance * 1.5 - before.distance) < 0.01 && abs(camera.aheadMetres * 1.5 - before.aheadMetres) < 0.01, "without waiting for the next position")
        #expect(camera.nudge(by: -4) && camera.bias == -2 && !camera.nudge(by: -1))
        var two = before
        two.nudge(by: -2)
        #expect(abs(two.distance - camera.distance) < 0.01, "five steps are two")
        #expect(two.nudge(by: .max) && two.bias == 2 && !two.nudge(by: .max) && two.nudge(by: .min) && two.bias == -2)
        #expect(FollowCamera(bias: 9).bias == 2 && FollowCamera(bias: .min).bias == -2)
        #expect(abs(settled(0, bias: -2).distance - 311) < 1 && abs(settled(300, bias: 2).distance - 5_670) < 1, "the closest and the furthest there is")
        #expect(FollowCamera(bias: 1).distance == 1_050, "a new camera starts with the step")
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
