import Foundation
import Testing
@testable import RideCore

@Suite("Companion feed")
struct CompanionFeedTests {
    private let session = SessionID(UUID(uuidString: "00000000-0000-0000-0000-000000000001")!)
    private func time(_ seconds: Int) -> MonotonicInstant { MonotonicInstant(offset: .seconds(seconds)) }
    private func snapshot(_ seconds: Int, measured: Int? = nil, generation: Int = 0, state: NavigationState = .active,
                          distance: Int = 800, remaining: Int = 12_000, sequence: Int = 1) -> NavigationSnapshot {
        NavigationSnapshot(session: session, generation: RouteGeneration(generation), observedAt: time(seconds), state: state,
                           step: state == .active ? GuidanceStep(maneuver: .turnLeft, distanceMetres: distance, sequence: sequence) : nil,
                           remainingMetres: remaining, measurementAt: time(measured ?? seconds))
    }

    @Test func repeatedSamplesDoNotProducePeriodicEvents() {
        var feed = CompanionFeed()
        let first = snapshot(0)
        #expect(feed.update(session: session, generation: RouteGeneration(0), snapshot: first, at: time(0), eligible: true)
                == [.newStep(first.step!)])
        for second in 1...30 {
            let next = snapshot(second)
            #expect(feed.update(session: session, generation: RouteGeneration(0), snapshot: next, at: time(second), eligible: true).isEmpty)
        }
        let near = snapshot(31, distance: 300, remaining: 9_500)
        #expect(feed.update(session: session, generation: RouteGeneration(0), snapshot: near, at: time(31), eligible: true)
                == [.approach(near.step!), .distanceMilestone(10_000)])
        for second in 32...60 {
            let next = snapshot(second, distance: 250, remaining: 9_500)
            #expect(feed.update(session: session, generation: RouteGeneration(0), snapshot: next, at: time(second), eligible: true).isEmpty)
        }
    }

    @Test func staleAndRepeatedMeasurementsCannotReplaceCurrentGuidance() {
        var feed = CompanionFeed()
        let first = snapshot(0)
        _ = feed.update(session: session, generation: RouteGeneration(0), snapshot: first, at: time(0), eligible: true)
        let refresh = snapshot(1, measured: 0, distance: 10, remaining: 500)
        #expect(feed.update(session: session, generation: RouteGeneration(0), snapshot: refresh, at: time(1), eligible: true).isEmpty)
        #expect(feed.state.navigation?.step?.distanceMetres == 800)
        #expect(feed.update(session: session, generation: RouteGeneration(0), snapshot: refresh, at: time(5), eligible: true).isEmpty)
        #expect(feed.state.navigation == nil)
        let old = snapshot(6, measured: 0, distance: 10)
        #expect(feed.update(session: session, generation: RouteGeneration(0), snapshot: old, at: time(6), eligible: true).isEmpty)
        #expect(feed.state.navigation == nil)
        let fresh = snapshot(7, distance: 750)
        #expect(feed.update(session: session, generation: RouteGeneration(0), snapshot: fresh, at: time(7), eligible: true).isEmpty)
        #expect(feed.state.navigation?.step?.distanceMetres == 750)
        let regressed = snapshot(8, measured: 6, distance: 5)
        #expect(feed.update(session: session, generation: RouteGeneration(0), snapshot: regressed, at: time(8), eligible: true).isEmpty)
        #expect(feed.state.navigation?.step?.distanceMetres == 750)
    }

    @Test func aLargeDistanceJumpEmitsOnlyTheNearestCrossedMilestone() {
        var feed = CompanionFeed()
        _ = feed.update(session: session, generation: RouteGeneration(0), snapshot: snapshot(0, remaining: 120_000),
                        at: time(0), eligible: true)
        let jump = snapshot(1, remaining: 400)
        #expect(feed.update(session: session, generation: RouteGeneration(0), snapshot: jump, at: time(1), eligible: true)
                == [.distanceMilestone(500)])
        #expect(feed.update(session: session, generation: RouteGeneration(0), snapshot: snapshot(2, remaining: 400),
                            at: time(2), eligible: true).isEmpty)
    }

    @Test func routeScopeAndArrivalAreTerminalUntilReset() {
        var feed = CompanionFeed()
        let first = snapshot(0)
        _ = feed.update(session: session, generation: RouteGeneration(0), snapshot: first, at: time(0), eligible: true)
        #expect(feed.update(session: session, generation: RouteGeneration(1), snapshot: first, at: time(1), eligible: true).isEmpty)
        #expect(feed.state.navigation == nil)
        let next = snapshot(2, generation: 1, sequence: 1)
        #expect(feed.update(session: session, generation: RouteGeneration(1), snapshot: next, at: time(2), eligible: true)
                == [.newStep(next.step!)])
        let arrived = snapshot(3, generation: 1, state: .arrived, remaining: 0)
        #expect(feed.update(session: session, generation: RouteGeneration(1), snapshot: arrived, at: time(3), eligible: true) == [.arrival])
        #expect(feed.update(session: session, generation: RouteGeneration(1), snapshot: arrived, at: time(10), eligible: true).isEmpty)
        #expect(feed.state.navigation?.state == .arrived)
        #expect(feed.end() == [.stopped] && feed.state.session == nil && feed.state.navigation == nil)
        #expect(feed.end().isEmpty)
        #expect(feed.update(session: nil, generation: RouteGeneration(1), snapshot: next, at: time(10), eligible: true).isEmpty)
    }

    @Test func upcomingDestinationIsNotAConfirmedArrival() {
        var feed = CompanionFeed()
        var upcoming = snapshot(0, distance: 200)
        upcoming.step = GuidanceStep(maneuver: .arrival, distanceMetres: 200, sequence: 1)
        let events = feed.update(session: session, generation: RouteGeneration(0), snapshot: upcoming, at: time(0), eligible: true)
        #expect(events.contains(.newStep(upcoming.step!)) && events.contains(.approach(upcoming.step!)))
        #expect(!events.contains(.arrival))
        let arrived = snapshot(1, state: .arrived, remaining: 0)
        #expect(feed.update(session: session, generation: RouteGeneration(0), snapshot: arrived, at: time(1), eligible: true) == [.arrival])
    }

    @Test func regressingOrImpossibleFixesCannotIntroduceABendOrStep() {
        var feed = CompanionFeed()
        let fresh = snapshot(10)
        _ = feed.update(session: session, generation: RouteGeneration(0), snapshot: fresh, at: time(10), eligible: true)
        let bend = SharpBend(isLeft: true, isHairpin: false, distanceMetres: 50, isHeavy: true, along: 900)
        let repeated = snapshot(11, measured: 10)
        #expect(feed.update(session: session, generation: RouteGeneration(0), snapshot: repeated, at: time(11), eligible: true,
                            bend: bend).isEmpty)
        #expect(feed.state.bend == nil)
        let old = snapshot(12, measured: 9)
        #expect(feed.update(session: session, generation: RouteGeneration(0), snapshot: old, at: time(12), eligible: true,
                            bend: bend).isEmpty)
        #expect(feed.state.bend == nil)
        let impossible = snapshot(13, measured: 14, distance: 50, sequence: 2)
        #expect(feed.update(session: session, generation: RouteGeneration(0), snapshot: impossible, at: time(14), eligible: true,
                            bend: bend).isEmpty)
        #expect(feed.state.navigation?.step?.sequence == 1 && feed.state.bend == nil)
    }

    @Test func alertsAndBendsEmitOnlyOnTransitions() {
        var feed = CompanionFeed()
        let call = CompanionCall(id: UUID(), text: "Rider needs help")
        let crash = CompanionCrashAlert(id: UUID(), text: "Crash alert")
        let bend = SharpBend(isLeft: true, isHairpin: true, distanceMetres: 80, isHeavy: true, along: 1_000)
        let first = snapshot(0)
        let events = feed.update(session: session, generation: RouteGeneration(0), snapshot: first, at: time(0), eligible: true,
                                 bend: bend, calls: [call], weather: [.rain], crash: crash)
        #expect(events.contains(.groupSOS(call)) && events.contains(.weather(.rain)) && events.contains(.crash(crash)))
        #expect(events.contains(.sharpBend(bend)) && feed.state.calls == [call] && feed.state.crash == crash)
        for second in 1...10 {
            let next = snapshot(second)
            #expect(feed.update(session: session, generation: RouteGeneration(0), snapshot: next, at: time(second), eligible: true,
                                bend: bend, calls: [call], weather: [.rain], crash: crash).isEmpty)
        }
        _ = feed.update(session: session, generation: RouteGeneration(0), snapshot: snapshot(11), at: time(11), eligible: true)
        let again = feed.update(session: session, generation: RouteGeneration(0), snapshot: snapshot(12), at: time(12), eligible: true,
                                bend: bend, calls: [call], weather: [.rain], crash: crash)
        #expect(again.contains(.groupSOS(call)) && again.contains(.weather(.rain)) && again.contains(.crash(crash)))
        #expect(!again.contains(.sharpBend(bend)))
    }
}
