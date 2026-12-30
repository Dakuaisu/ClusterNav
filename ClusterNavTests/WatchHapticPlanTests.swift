import Foundation
import Testing
@testable import ClusterNav

struct WatchHapticPlanTests {
    @Test func navigationPatternsRequireTheWatchSessionToBeActive() {
        for cue in [WatchCue.left, .right, .maneuver, .sharpBend, .groupSOS, .crash, .arrival] {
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

    @Test func possibleCrashHasASeparateHapticFromGroupSOS() {
        let crash = WatchCue.crash.haptic(navigationActive: true)
        let sos = WatchCue.groupSOS.haptic(navigationActive: true)
        #expect(crash != nil)
        #expect(sos == .failure && crash != sos)
        #expect(crash?.pulses == [.init(haptic: .failure, delay: .zero), .init(haptic: .failure, delay: .seconds(1))])
        #expect(sos?.pulses == [.init(haptic: .failure, delay: .zero)])
        #expect(WatchCue.crash.haptic(navigationActive: false) == nil)
    }

    @Test func delayedCrashPulseRequiresTheSameFreshActiveIncident() {
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        let id = UUID()
        let session = UUID()
        var snapshot = WatchSnapshot(stream: UUID(), revision: 1, capturedAt: now, scope: nil,
                                     symbol: nil, distance: nil, guidanceExpiresAt: nil,
                                     crash: WatchCrash(id: id, deadline: now.addingTimeInterval(30)))
        #expect(snapshot.crashHapticIsCurrent(id, navigationActive: true, expectedSession: session,
                                             currentSession: session, expectedRide: nil, at: now))
        #expect(!snapshot.crashHapticIsCurrent(id, navigationActive: false, expectedSession: session,
                                              currentSession: nil, expectedRide: nil, at: now))
        #expect(!snapshot.crashHapticIsCurrent(UUID(), navigationActive: true, expectedSession: session,
                                              currentSession: session, expectedRide: nil, at: now))
        #expect(!snapshot.crashHapticIsCurrent(id, navigationActive: true, expectedSession: session, currentSession: session,
                                              expectedRide: nil, at: now.addingTimeInterval(5.001)))
        snapshot.crash = nil
        #expect(!snapshot.crashHapticIsCurrent(id, navigationActive: true, expectedSession: session,
                                              currentSession: session, expectedRide: nil, at: now))
    }

    @Test func duplicateCrashCuesDoNotReplayTheSameIncident() {
        var state = WatchCrashHapticState()
        let first = UUID()
        let second = UUID()
        let initial = state.begin(first)
        let repeated = state.begin(first)
        let next = state.begin(second)
        let older = state.begin(first)
        #expect(initial && !repeated && next && !older)
    }

    @Test func delayedCrashPulseCannotCrossAWatchSessionRestart() {
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        let incident = UUID()
        let firstSession = UUID()
        let nextSession = UUID()
        let snapshot = WatchSnapshot(stream: UUID(), revision: 1, capturedAt: now, scope: nil,
                                     symbol: nil, distance: nil, guidanceExpiresAt: nil,
                                     crash: WatchCrash(id: incident, deadline: now.addingTimeInterval(30)))
        #expect(snapshot.crashHapticIsCurrent(incident, navigationActive: true, expectedSession: firstSession,
                                             currentSession: firstSession, expectedRide: nil, at: now))
        #expect(!snapshot.crashHapticIsCurrent(incident, navigationActive: true, expectedSession: firstSession,
                                              currentSession: nextSession, expectedRide: nil, at: now))
    }

    @Test func delayedCrashPulseCannotCrossARideButSurvivesAReroute() {
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        let incident = UUID()
        let watchSession = UUID()
        let ride = UUID()
        let otherRide = UUID()
        func snapshot(_ rideID: UUID, generation: Int) -> WatchSnapshot {
            WatchSnapshot(stream: UUID(), revision: 1, capturedAt: now,
                          scope: WatchScope(session: rideID, generation: generation),
                          symbol: nil, distance: nil, guidanceExpiresAt: nil,
                          crash: WatchCrash(id: incident, deadline: now.addingTimeInterval(30)))
        }
        #expect(snapshot(ride, generation: 0).crashHapticIsCurrent(incident, navigationActive: true,
                expectedSession: watchSession, currentSession: watchSession, expectedRide: ride, at: now))
        #expect(snapshot(ride, generation: 1).crashHapticIsCurrent(incident, navigationActive: true,
                expectedSession: watchSession, currentSession: watchSession, expectedRide: ride, at: now))
        #expect(!snapshot(otherRide, generation: 0).crashHapticIsCurrent(incident, navigationActive: true,
                expectedSession: watchSession, currentSession: watchSession, expectedRide: ride, at: now))
    }
}
