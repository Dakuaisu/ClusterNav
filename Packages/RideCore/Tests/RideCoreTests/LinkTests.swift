import Testing
@testable import RideCore

final class FakeTransport: ClusterWriteTransport {
    struct Write: Equatable {
        var bytes: [UInt8]
        var channel: ClusterChannel
        var mode: WriteMode
    }

    var maximumLength = 244
    var canSendWriteWithoutResponse = true
    private(set) var writes: [Write] = []

    func maximumWriteLength(for mode: WriteMode) -> Int { maximumLength }

    func write(_ bytes: [UInt8], to channel: ClusterChannel, mode: WriteMode) {
        writes.append(Write(bytes: bytes, channel: channel, mode: mode))
    }

    var navigationWrites: [[UInt8]] { writes.filter { $0.channel == .navigation }.map(\.bytes) }
}

func frame(icon: UInt8, step: Int) -> [UInt8] {
    try! TbtFrame.encode(TbtFields(frameType: .navigation, icon: icon, isAM: true, stepMetres: step,
                                   totalMetres: 5_000, etaHour: 10, etaMinute: 0))
}

let responseLink = ClusterLinkInfo(navigationWriteMode: .withResponse, statusWriteMode: .withResponse, maximumWriteLength: 244)

@Suite("Write pump")
struct WritePumpTests {
    @Test func heldCompletionKeepsOneWriteOutstandingAndLatestWins() {
        let clock = ManualClock()
        let transport = FakeTransport()
        let pump = ClusterWritePump(transport: transport, clock: clock, link: responseLink)

        pump.submitNavigation(frame(icon: ClusterIcon.straight, step: 1_000))
        #expect(transport.writes.count == 1)
        for i in 1...20 {
            clock.advance(by: .milliseconds(100))
            pump.tick()
            pump.submitNavigation(frame(icon: ClusterIcon.turnLeft, step: 1_000 - i * 10))
        }
        #expect(clock.now.offset == .seconds(2))
        #expect(transport.writes.count == 1, "only one response write may be outstanding")

        pump.didCompleteWrite(on: .navigation, success: true)
        #expect(transport.writes.count == 2)
        #expect(transport.writes[1].bytes == frame(icon: ClusterIcon.turnLeft, step: 800))

        pump.didCompleteWrite(on: .navigation, success: true)
        #expect(transport.writes.count == 2, "intermediate frames were coalesced")
        #expect(pump.isIdle)
    }

    @Test func stopTakesPriorityOverPendingGuidance() {
        let transport = FakeTransport()
        let pump = ClusterWritePump(transport: transport, clock: ManualClock(), link: responseLink)
        var events: [ClusterWriteEvent] = []
        pump.onEvent = { events.append($0) }

        pump.submitNavigation(frame(icon: ClusterIcon.straight, step: 900))
        pump.submitNavigation(frame(icon: ClusterIcon.turnLeft, step: 800))
        pump.submitStatus([1, 2, 3])
        pump.submitClear()
        pump.didCompleteWrite(on: .navigation, success: true)
        #expect(transport.writes[1].bytes == TbtFrame.stop())
        pump.didCompleteWrite(on: .navigation, success: true)
        #expect(events.contains(.clearAcknowledged))
        #expect(transport.writes[2].channel == .status)
        pump.didCompleteWrite(on: .status, success: true)
        #expect(transport.navigationWrites.count == 2, "the superseded turn-left frame is never sent")
    }

    @Test func freshGuidanceAfterClearIsSentAfterIt() {
        let transport = FakeTransport()
        let pump = ClusterWritePump(transport: transport, clock: ManualClock(), link: responseLink)
        pump.submitStatus([9])
        pump.submitClear()
        pump.submitNavigation(frame(icon: ClusterIcon.turnRight, step: 300))
        pump.didCompleteWrite(on: .status, success: true)
        pump.didCompleteWrite(on: .navigation, success: true)
        #expect(transport.navigationWrites == [TbtFrame.stop(), frame(icon: ClusterIcon.turnRight, step: 300)])
    }

    @Test func insufficientWriteLengthSendsNothing() {
        let transport = FakeTransport()
        transport.maximumLength = 20
        let pump = ClusterWritePump(transport: transport, clock: ManualClock(), link: responseLink)
        var events: [ClusterWriteEvent] = []
        pump.onEvent = { events.append($0) }
        pump.submitNavigation(frame(icon: ClusterIcon.turnLeft, step: 300))
        #expect(transport.writes.isEmpty)
        #expect(events == [.rejectedTooLarge(.navigation, size: 48, maximum: 20)])
    }

    @Test func failuresReportUnhealthyOnce() {
        let transport = FakeTransport()
        let pump = ClusterWritePump(transport: transport, clock: ManualClock(), link: responseLink)
        var events: [ClusterWriteEvent] = []
        pump.onEvent = { events.append($0) }
        for step in [300, 290, 280, 270] {
            pump.submitNavigation(frame(icon: ClusterIcon.turnLeft, step: step))
            pump.didCompleteWrite(on: .navigation, success: false)
        }
        #expect(events == [.failed(.navigation), .failed(.navigation), .failed(.navigation),
                           .unhealthy(consecutiveFailures: 3), .failed(.navigation)])
    }

    @Test func timeoutStallsThePumpUntilTheLinkIsReplaced() {
        let clock = ManualClock()
        let transport = FakeTransport()
        let pump = ClusterWritePump(transport: transport, clock: clock, link: responseLink)
        var events: [ClusterWriteEvent] = []
        pump.onEvent = { events.append($0) }
        pump.submitNavigation(frame(icon: ClusterIcon.turnLeft, step: 300))
        #expect(pump.nextDeadline == MonotonicInstant(offset: .seconds(3)))
        clock.advance(by: .milliseconds(2_999))
        pump.tick()
        #expect(pump.hasWriteInFlight, "just under the 3 s timeout")
        clock.advance(by: .milliseconds(1))
        pump.tick()
        #expect(events == [.timedOut(.navigation)])
        #expect(pump.stalled && pump.nextDeadline == nil)
        pump.submitNavigation(frame(icon: ClusterIcon.turnLeft, step: 290))
        pump.didCompleteWrite(on: .navigation, success: true)
        #expect(transport.writes.count == 1, "nothing more is sent on a link whose ordering is unknown")
        #expect(events == [.timedOut(.navigation)], "a late answer is credited to nothing")
    }

    @Test func failedClearIsSentAgain() {
        let transport = FakeTransport()
        let pump = ClusterWritePump(transport: transport, clock: ManualClock(), link: responseLink)
        var events: [ClusterWriteEvent] = []
        pump.onEvent = { events.append($0) }
        pump.submitClear()
        pump.didCompleteWrite(on: .navigation, success: false)
        #expect(transport.navigationWrites == [TbtFrame.stop(), TbtFrame.stop()])
        pump.didCompleteWrite(on: .navigation, success: true)
        #expect(events == [.failed(.navigation), .clearAcknowledged])
        #expect(pump.isIdle)
    }

    @Test func timedOutClearIsNeverReportedAcknowledged() {
        let clock = ManualClock()
        let transport = FakeTransport()
        let pump = ClusterWritePump(transport: transport, clock: clock, link: responseLink)
        var events: [ClusterWriteEvent] = []
        pump.onEvent = { events.append($0) }
        pump.submitClear()
        clock.advance(by: .seconds(3))
        pump.tick()
        pump.didCompleteWrite(on: .navigation, success: true)
        #expect(events == [.timedOut(.navigation)], "the late answer does not acknowledge the clear")
        #expect(transport.navigationWrites == [TbtFrame.stop()])
    }

    @Test func onlyTheLatestClearCanBeAcknowledged() {
        let transport = FakeTransport()
        let pump = ClusterWritePump(transport: transport, clock: ManualClock(), link: responseLink)
        var events: [ClusterWriteEvent] = []
        pump.onEvent = { events.append($0) }
        pump.submitClear()
        pump.submitClear()
        pump.didCompleteWrite(on: .navigation, success: true)
        #expect(events.isEmpty, "the first clear's answer arrived while a newer clear waits")
        pump.didCompleteWrite(on: .navigation, success: true)
        #expect(events == [.clearAcknowledged])
    }

    @Test func newerGuidanceReplacesAFailedClear() {
        let transport = FakeTransport()
        let pump = ClusterWritePump(transport: transport, clock: ManualClock(), link: responseLink)
        pump.submitClear()
        let fresh = frame(icon: ClusterIcon.turnLeft, step: 300)
        pump.submitNavigation(fresh)
        pump.didCompleteWrite(on: .navigation, success: false)
        #expect(transport.navigationWrites == [TbtFrame.stop(), fresh])
    }

    @Test func resetPurgesAndIgnoresLateCompletion() {
        let transport = FakeTransport()
        let pump = ClusterWritePump(transport: transport, clock: ManualClock(), link: responseLink)
        var events: [ClusterWriteEvent] = []
        pump.onEvent = { events.append($0) }
        pump.submitClear()
        pump.submitNavigation(frame(icon: ClusterIcon.turnLeft, step: 300))
        pump.reset()
        pump.didCompleteWrite(on: .navigation, success: true)
        #expect(events.isEmpty, "a clear in flight at link loss is never reported delivered")
        #expect(transport.writes.count == 1)
        #expect(pump.isIdle)
    }

    @Test func withoutResponseHonoursReadiness() {
        let transport = FakeTransport()
        transport.canSendWriteWithoutResponse = false
        let link = ClusterLinkInfo(navigationWriteMode: .withoutResponse, statusWriteMode: nil, maximumWriteLength: 244)
        let pump = ClusterWritePump(transport: transport, clock: ManualClock(), link: link)
        var events: [ClusterWriteEvent] = []
        pump.onEvent = { events.append($0) }

        pump.submitClear()
        pump.submitStatus([1])
        #expect(transport.writes.isEmpty)
        transport.canSendWriteWithoutResponse = true
        pump.transportReadyForWriteWithoutResponse()
        #expect(transport.writes.map(\.bytes) == [TbtFrame.stop()])
        #expect(events == [.clearHandedOff], "without-response clears are never claimed acknowledged")
    }

    @Test func aClearCutsOffAUnitThatHasBegun() {
        let transport = FakeTransport()
        let pump = ClusterWritePump(transport: transport, clock: ManualClock(), link: responseLink)
        pump.submitNavigation([[1], [2], [3]])
        pump.submitClear()
        pump.didCompleteWrite(on: .navigation, success: true)
        #expect(transport.navigationWrites == [[1], TbtFrame.stop()], "an old arrow must not be drawn before the clear")
    }

    @Test func aUnitWithAPacketThatDoesNotFitIsNotBegun() {
        let transport = FakeTransport()
        transport.maximumLength = 2
        let pump = ClusterWritePump(transport: transport, clock: ManualClock(), link: responseLink)
        var events: [ClusterWriteEvent] = []
        pump.onEvent = { events.append($0) }
        pump.submitNavigation([[1], [2, 2, 2], [3]])
        #expect(transport.writes.isEmpty && pump.isIdle)
        #expect(events == [.rejectedTooLarge(.navigation, size: 3, maximum: 2)])
    }

    @Test func aChannelThatTakesNothingTimesOutLikeAWriteWithoutAnAnswer() {
        let clock = ManualClock(), transport = FakeTransport()
        transport.canSendWriteWithoutResponse = false
        let pump = ClusterWritePump(transport: transport, clock: clock, link: ClusterLinkInfo(
            navigationWriteMode: .withoutResponse, statusWriteMode: nil, maximumWriteLength: 244))
        var events: [ClusterWriteEvent] = []
        pump.onEvent = { events.append($0) }
        #expect(pump.nextDeadline == nil)
        pump.submitNavigation([1])
        #expect(pump.nextDeadline == MonotonicInstant(offset: .seconds(3)))
        clock.advance(by: .seconds(2))
        pump.submitNavigation([2])
        #expect(pump.nextDeadline == MonotonicInstant(offset: .seconds(3)), "newer guidance doesn't start the wait again")
        transport.canSendWriteWithoutResponse = true
        pump.tick()
        #expect(transport.navigationWrites == [[2]] && pump.nextDeadline == nil, "ready again, even when nobody said so")
        transport.canSendWriteWithoutResponse = false
        pump.submitNavigation([3])
        clock.advance(by: .seconds(3))
        pump.tick()
        #expect(events == [.timedOut(.navigation)] && pump.stalled && pump.nextDeadline == nil)
    }

    @Test func statusIsNotHeldUpByAnArrowChannelThatIsFull() {
        let transport = FakeTransport()
        transport.canSendWriteWithoutResponse = false
        let pump = ClusterWritePump(transport: transport, clock: ManualClock(), link: ClusterLinkInfo(
            navigationWriteMode: .withoutResponse, statusWriteMode: .withResponse, maximumWriteLength: 244))
        pump.submitNavigation([1])
        pump.submitStatus([9])
        #expect(transport.writes.map(\.bytes) == [[9]])
        pump.didCompleteWrite(on: .status, success: true)
        transport.canSendWriteWithoutResponse = true
        pump.transportReadyForWriteWithoutResponse()
        #expect(transport.writes.map(\.bytes) == [[9], [1]])
    }
}

@Suite("GATT validation and reconnect policy")
struct LinkPolicyTests {
    @Test func validatesDiscoveredCharacteristics() {
        let ok = ClusterGATT.validate(serviceFound: true, navigation: [.write], status: [.writeWithoutResponse]) { _ in 244 }
        #expect(ok == .success(ClusterLinkInfo(navigationWriteMode: .withResponse, statusWriteMode: .withoutResponse,
                                               maximumWriteLength: 244)))
        #expect(ClusterGATT.validate(serviceFound: false, navigation: nil, status: nil) { _ in 244 } == .failure(.serviceNotFound))
        #expect(ClusterGATT.validate(serviceFound: true, navigation: nil, status: [.write]) { _ in 244 }
            == .failure(.characteristicNotFound(ClusterGATT.navigation)))
        #expect(ClusterGATT.validate(serviceFound: true, navigation: [.read], status: nil) { _ in 244 }
            == .failure(.characteristicNotWritable(ClusterGATT.navigation)))
        #expect(ClusterGATT.validate(serviceFound: true, navigation: [.write], status: nil) { _ in 20 }
            == .failure(.writeLengthTooSmall(required: 48, available: 20)))
        #expect(ClusterGATT.validate(serviceFound: true, navigation: [.write], status: [.write]) { _ in 50 }
            == .success(ClusterLinkInfo(navigationWriteMode: .withResponse, statusWriteMode: nil, maximumWriteLength: 50)),
                "arrows fit, the status packet doesn't")
    }

    @Test func reconnectBackoffIsBounded() {
        let policy = ReconnectPolicy()
        #expect(policy.delay(beforeAttempt: 1) == .seconds(1))
        #expect(policy.delay(beforeAttempt: 4) == .seconds(4))
        #expect(policy.delay(beforeAttempt: 20) == .seconds(5), "longer than that iOS may not let the app wait")
        #expect(policy.delay(beforeAttempt: 300) == .seconds(5))
        #expect(policy.delay(beforeAttempt: 301) == nil)
    }
}
