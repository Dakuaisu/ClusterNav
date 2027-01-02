import Foundation
import Testing
@testable import RideCore

@Suite("Ride health")
struct RideHealthTests {
    func input(_ position: RideHealthInput.Position = .measured(age: .seconds(1), accuracy: 8),
               state: NavigationState = .active, route: RideHealthInput.RouteStatus = .ok,
               link: RideHealthInput.Link = .ready, delivery: DashboardDelivery = .guidanceSubmitted,
               intent: DashboardIntent = .clear(.noSession), voice: RideHealthInput.Voice = .ok,
               phase: RideHealthInput.Phase = .navigating) -> RideHealthInput {
        RideHealthInput(phase: phase, position: position, navigationState: state, intent: intent, route: route,
                        link: link, delivery: delivery, voice: voice)
    }

    @Test func healthyRideIsEligible() {
        let health = RideHealthEvaluator.evaluate(input())
        #expect(health.directionEligible && health.severity == .ok && health.items.isEmpty)
    }

    @Test func bikeLossIsNotGPSLoss() {
        let phone = RideHealthEvaluator.evaluate(input(link: .notPaired))
        #expect(phone.primary.message == "Bike not connected - follow the phone.")
        #expect(phone.directionEligible && phone.primary.action == nil)
        let bike = RideHealthEvaluator.evaluate(input(link: .down))
        #expect(bike.directionEligible, "phone guidance continues without the bike")
        #expect(bike.primary.kind == .dashboard && bike.primary.action == .reconnectBike)
        let gps = RideHealthEvaluator.evaluate(input(.measured(age: .seconds(5), accuracy: 8)))
        #expect(!gps.directionEligible, "a measurement exactly five seconds old is stale")
        #expect(gps.primary.kind == .position)
    }

    @Test func positionOutranksEverythingElse() {
        let health = RideHealthEvaluator.evaluate(input(.permissionDenied, route: .failed("No route found."),
                                                        link: .down, voice: .held("Headset disconnected.")))
        #expect(health.primary.kind == .position && health.primary.action == .openSettings)
        #expect(health.items.map(\.kind) == [.position, .route, .dashboard, .voice])
        #expect(!health.directionEligible)
    }

    /// A future measurement is no more trustworthy than a missing position.
    @Test func aFuturePositionDoesNotPermitDirections() {
        let future = RideHealthEvaluator.evaluate(input(.measured(age: .milliseconds(-1), accuracy: 8)))
        let missing = RideHealthEvaluator.evaluate(input(.none))
        #expect(future == missing)
    }

    /// A measurement made now is not in the future.
    @Test func aPositionMeasuredNowCanPermitDirections() {
        let health = RideHealthEvaluator.evaluate(input(.measured(age: .zero, accuracy: 8)))
        #expect(health.directionEligible)
    }

    /// Arrival remains visible even when the last measurement is in the future.
    @Test func aFuturePositionDoesNotUndoArrival() {
        let future = RideHealthEvaluator.evaluate(input(.measured(age: .milliseconds(-1), accuracy: 8), state: .arrived))
        let missing = RideHealthEvaluator.evaluate(input(.none, state: .arrived))
        #expect(future == missing)
    }

    @Test func imprecisePositionSuppressesDirections() {
        #expect(!RideHealthEvaluator.evaluate(input(.measured(age: .seconds(1), accuracy: 70))).directionEligible)
    }

    @Test(arguments: [50.0, 50.1])
    func accuracyBoundaryControlsDirectionEligibility(_ accuracy: Double) {
        #expect(RideHealthEvaluator.evaluate(input(.measured(age: .seconds(1), accuracy: accuracy))).directionEligible == (accuracy == 50))
    }

    @Test func failedRerouteKeepsAnOnRouteRiderGuided() {
        let failed = RideHealthEvaluator.evaluate(input(route: .failed("Network error.")))
        #expect(failed.primary.action == .retryRoute)
        #expect(failed.directionEligible, "back on the old route with a fresh fix")
        #expect(!RideHealthEvaluator.evaluate(input(state: .rerouting, route: .failed("Network error."))).directionEligible)
    }

    /// Indoors, with the ignition off.
    @Test func havingArrivedStaysTrue() {
        let health = RideHealthEvaluator.evaluate(input(.measured(age: .seconds(600), accuracy: 8), state: .arrived,
                                                        link: .down, voice: .held("Headset disconnected.")))
        #expect(health.directionEligible && health.items.isEmpty, "\(health.items)")
        #expect(health.primary.message == "You've arrived.")
        #expect(RideHealthEvaluator.evaluate(input(.none, state: .arrived)).items.isEmpty)
        #expect(RideHealthEvaluator.evaluate(input(.permissionDenied, state: .arrived)).primary.action == .openSettings)
    }

    @Test func unsupportedTurnSaysFollowThePhone() {
        let health = RideHealthEvaluator.evaluate(input(intent: .clear(.unsupportedManeuver)))
        #expect(health.items.contains { $0.message.contains("follow the phone") })
        #expect(health.directionEligible)
    }

    @Test func transportAcknowledgementIsNotRiderConfirmation() {
        let pending = RideHealthEvaluator.evaluate(input(delivery: .clearHandedOffWithoutResponse))
        #expect(pending.items.first?.message.contains("not yet confirmed") == true)
        let uncertain = RideHealthEvaluator.evaluate(input(delivery: .deliveryUncertain))
        #expect(uncertain.primary.kind == .dashboard && uncertain.primary.severity == .warning)
    }

    @Test func aStrangeAccuracyOrAgeIsNoPosition() {
        for accuracy in [Double.nan, -1, .infinity, 1e300] {
            let health = RideHealthEvaluator.evaluate(input(.measured(age: .seconds(1), accuracy: accuracy)))
            #expect(!health.directionEligible && health.primary.kind == .position, "\(accuracy): \(health.primary)")
        }
        #expect(RideHealthEvaluator.evaluate(input(.measured(age: .seconds(Int64.max / 4), accuracy: 5))).primary.kind == .position)
    }

    @Test func theSpeakerIsOfferedOnlyWhereItHelps() {
        #expect(RideHealthEvaluator.evaluate(input(voice: .held("Headset disconnected.", speakerCanHelp: true))).items.last?.action == .allowSpeaker)
        #expect(RideHealthEvaluator.evaluate(input(voice: .held("Voice paused by another app."))).items.last?.action == nil)
    }

    @Test func confirmationsAreExplained() {
        #expect(RideHealthEvaluator.evaluate(input(phase: .atStop)).primary.action == .confirmLeg)
        #expect(RideHealthEvaluator.evaluate(input(phase: .recoveryOffered)).primary.action == .resumeRide)
        #expect(!RideHealthEvaluator.evaluate(input(phase: .atStop)).directionEligible)
    }
}

@Suite("Clear delivery")
struct ClearDeliveryTests {
    let clock = ManualClock()

    @Test func deliveryStatesAreHonest() {
        let transport = FakeTransport()
        let coordinator = SessionCoordinator(clock: clock)
        #expect(coordinator.delivery == .linkDown)
        let pump = ClusterWritePump(transport: transport, clock: clock, link: responseLink)
        coordinator.linkReady(pump)
        #expect(coordinator.delivery == .clearPending && !coordinator.clearAcknowledged)
        pump.didCompleteWrite(on: .navigation, success: true)
        #expect(coordinator.delivery == .clearTransportAcknowledged && coordinator.clearAcknowledged)
        coordinator.showDiagnosticFrame(frame(icon: ClusterIcon.turnLeft, step: 300))
        pump.didCompleteWrite(on: .navigation, success: true)
        coordinator.clearDiagnosticFrame()
        #expect(coordinator.delivery == .clearPending && !coordinator.clearAcknowledged,
                "a new clear resets the acknowledgement of the old one")
        clock.advance(by: .seconds(3))
        coordinator.tick()
        #expect(coordinator.delivery == .deliveryUncertain && !coordinator.clearAcknowledged)
        coordinator.linkLost()
        #expect(coordinator.delivery == .linkDown)
    }

    @Test func aClearAnsweredAfterNewGuidanceDoesNotSayTheDashboardIsClear() {
        let transport = FakeTransport()
        let coordinator = SessionCoordinator(clock: clock)
        let pump = ClusterWritePump(transport: transport, clock: clock, link: responseLink)
        coordinator.linkReady(pump)
        coordinator.beginSession(SessionID())
        coordinator.receive(NavigationSnapshot(
            session: coordinator.session!, generation: coordinator.generation, observedAt: clock.now, state: .active,
            step: GuidanceStep(maneuver: .turnLeft, distanceMetres: 300), remainingMetres: 4_000, remainingSeconds: 600,
            measurementAt: clock.now))
        #expect(coordinator.delivery == .guidanceSubmitted && transport.writes.count == 1, "it waits behind the clear")
        pump.didCompleteWrite(on: .navigation, success: true)
        #expect(coordinator.delivery == .guidanceSubmitted && transport.writes.count == 2)
    }

    @Test func withoutResponseIsNeverAcknowledged() {
        let transport = FakeTransport()
        let coordinator = SessionCoordinator(clock: clock)
        coordinator.linkReady(ClusterWritePump(transport: transport, clock: clock, link: ClusterLinkInfo(
            navigationWriteMode: .withoutResponse, statusWriteMode: nil, maximumWriteLength: 244)))
        #expect(coordinator.delivery == .clearHandedOffWithoutResponse && !coordinator.clearAcknowledged)
    }

    @Test func nextDeadlineCoversFreshnessResendAndTimeout() {
        let transport = FakeTransport()
        let coordinator = SessionCoordinator(clock: clock)
        #expect(coordinator.nextDeadline == nil, "nothing to do: no wake needed")
        let pump = ClusterWritePump(transport: transport, clock: clock, link: responseLink)
        coordinator.linkReady(pump)
        #expect(coordinator.nextDeadline == MonotonicInstant(offset: .seconds(3)), "the clear's write timeout")
        pump.didCompleteWrite(on: .navigation, success: true)
        #expect(coordinator.nextDeadline == nil)
        coordinator.beginSession(SessionID())
        coordinator.receive(NavigationSnapshot(
            session: coordinator.session!, generation: coordinator.generation, observedAt: clock.now, state: .active,
            step: GuidanceStep(maneuver: .turnLeft, distanceMetres: 300), remainingMetres: 4_000, remainingSeconds: 600,
            measurementAt: clock.now))
        pump.didCompleteWrite(on: .navigation, success: true)
        #expect(coordinator.nextDeadline == MonotonicInstant(offset: .milliseconds(800)), "the next resend")
    }
}
