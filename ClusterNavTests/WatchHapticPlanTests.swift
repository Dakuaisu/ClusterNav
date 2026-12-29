import Testing
@testable import ClusterNav

struct WatchHapticPlanTests {
    @Test func navigationPatternsRequireTheWatchSessionToBeActive() {
        for cue in [WatchCue.left, .right, .maneuver, .sharpBend, .groupSOS, .arrival] {
            #expect(cue.haptic(navigationActive: false) == nil)
        }
    }

    @Test func activeSessionUsesThePlannedDistinctPatterns() {
        #expect(WatchCue.left.haptic(navigationActive: true) == .leftTurn)
        #expect(WatchCue.right.haptic(navigationActive: true) == .rightTurn)
        #expect(WatchCue.maneuver.haptic(navigationActive: true) == .maneuver)
        #expect(WatchCue.sharpBend.haptic(navigationActive: true) == .notification)
        #expect(WatchCue.groupSOS.haptic(navigationActive: true) == .failure)
        #expect(WatchCue.arrival.haptic(navigationActive: true) == .success)
        #expect(WatchCue.weather.haptic(navigationActive: true) == nil)
        #expect(WatchCue.stopped.haptic(navigationActive: true) == nil)
    }
}
