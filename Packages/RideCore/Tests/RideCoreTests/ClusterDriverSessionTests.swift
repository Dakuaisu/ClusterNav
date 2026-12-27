import Foundation
import Testing
@testable import RideCore

private final class Recorder: ClusterWriteTransport {
    var writes: [[UInt8]] = []
    var limit = 244
    func maximumWriteLength(for mode: WriteMode) -> Int { limit }
    var canSendWriteWithoutResponse = true
    func write(_ bytes: [UInt8], to channel: ClusterChannel, mode: WriteMode) { writes.append(bytes) }
}

private struct OpeningDriver: ClusterDriver {
    var profile: ClusterProfile { .mvAgusta }
    var keepaliveInterval: Duration { .seconds(60) }
    var repeatInterval: Duration { .seconds(60) }
    var clear: [[UInt8]] { [[9]] }
    var clearsOnConnect: Bool { false }
    func display(_ guidance: ClusterGuidance) -> ClusterDisplay? {
        guidance.phase == .rerouting ? ClusterDisplay(name: "lost", packets: [[5]])
            : ClusterDisplay(name: "test", opening: [[1]], words: [[4]], packets: [[2, UInt8(guidance.stepMetres / 10)]])
    }
    func keepalive(clock: ClusterClock, batteryBars: Int) -> [UInt8] { [3] }
}

@Suite("Other dashboards on a ride")
struct ClusterDriverSessionTests {
    let clock = ManualClock(wallNow: Date(timeIntervalSince1970: 1_798_000_000))
    fileprivate let transport = Recorder()
    let session = SessionID()

    private func link(_ driver: (any ClusterDriver)?, acknowledged: Bool, clear: [[UInt8]]? = nil) -> (SessionCoordinator, ClusterWritePump) {
        let coordinator = SessionCoordinator(clock: clock, configuration: SessionConfiguration(timeZone: TimeZone(identifier: "Asia/Kolkata")!))
        let pump = ClusterWritePump(transport: transport, clock: clock, link: ClusterLinkInfo(
            navigationWriteMode: acknowledged ? .withResponse : .withoutResponse, statusWriteMode: nil, maximumWriteLength: 244),
                                    clear: clear ?? driver?.clear ?? [TbtFrame.stop()])
        coordinator.linkReady(pump, driver: driver, greeting: driver?.greeting(firstTime: true, clock: ClusterClock(hour24: 9, minute: 0, second: 0)) ?? [])
        return (coordinator, pump)
    }

    /// Answers every write until nothing is waiting.
    private func answerAll(_ pump: ClusterWritePump) { while pump.hasWriteInFlight { pump.didCompleteWrite(on: .navigation, success: true) } }

    private func snapshot(_ maneuver: Maneuver, _ metres: Int, state: NavigationState = .active, exit: Int? = nil, road: String? = nil) -> NavigationSnapshot {
        NavigationSnapshot(session: session, generation: RouteGeneration(0), observedAt: clock.now, state: state,
                           step: GuidanceStep(maneuver: maneuver, roundaboutExit: exit, distanceMetres: metres, roadText: road),
                           remainingMetres: 5_000, remainingSeconds: 600, measurementAt: clock.now)
    }

    @Test func aSuzukiIsGreetedClearedAndThenGuided() throws {
        let driver = SuzukiDriver(try #require(SuzukiModel(name: "SBM210000000")))
        let (coordinator, pump) = link(driver, acknowledged: true)
        #expect(transport.writes.count == 1 && transport.writes[0][1] == 0x36, "one at a time, the greeting first")
        for _ in 0..<10 {
            pump.didCompleteWrite(on: .navigation, success: true)
            #expect(!coordinator.clearAcknowledged)
        }
        pump.didCompleteWrite(on: .navigation, success: true)
        #expect(coordinator.clearAcknowledged && transport.writes[1...10].allSatisfy { $0[1] == 0x31 && $0[24] == 0x30 })
        answerAll(pump)
        coordinator.beginSession(session)
        _ = coordinator.receive(snapshot(.turnLeft, 300))
        answerAll(pump)
        let shown = try #require(transport.writes.last { $0[1] == 0x31 })
        #expect(shown[2] == 1 && shown[24] == 0x31 && coordinator.intent.isGuidance)
        // A turn it can't draw takes the old arrow away.
        clock.advance(by: .seconds(1))
        _ = coordinator.receive(snapshot(.merge, 200))
        answerAll(pump)
        #expect(coordinator.intent == .clear(.unsupportedManeuver) && transport.writes.last?[24] == 0x30)
    }

    @Test func theKeepaliveCarriesOnWithAndWithoutARide() throws {
        let driver = SuzukiDriver(try #require(SuzukiModel(name: "SBM210000000")))
        let (coordinator, pump) = link(driver, acknowledged: true)
        answerAll(pump)
        transport.writes = []
        for _ in 0..<10 {
            clock.advance(by: .seconds(1))
            coordinator.tick()
            answerAll(pump)
        }
        #expect(transport.writes.count == 5 && transport.writes.allSatisfy { $0[1] == 0x33 })
        #expect(coordinator.nextDeadline != nil)
    }

    @Test func staleGuidanceIsTakenOffEveryDashboard() throws {
        for driver in [SuzukiDriver(SuzukiModel(name: "SBM210000000")!), NtorqDriver(), TripperDriver()] as [any ClusterDriver] {
            let (coordinator, pump) = link(driver, acknowledged: false)
            coordinator.beginSession(session)
            _ = coordinator.receive(snapshot(.turnLeft, 300))
            #expect(coordinator.intent.isGuidance)
            transport.writes = []
            clock.advance(by: .seconds(5))
            coordinator.tick()
            #expect(coordinator.intent == .clear(.stale) && transport.writes.contains(driver.clear.last!), "\(driver.profile.name)")
            pump.reset()
            coordinator.linkLost()
        }
    }

    @Test func ntorqWordsAreNotRepeatedWithEveryArrow() {
        let (coordinator, _) = link(NtorqDriver(), acknowledged: false)
        coordinator.beginSession(session)
        func words(_ metres: Int, _ road: String = "MG Road") -> Int {
            transport.writes = []
            clock.advance(by: .seconds(1))
            _ = coordinator.receive(snapshot(.turnLeft, metres, road: road))
            let sent = transport.writes.filter { $0[1] == 0x4F || $0[1] == 0x50 || $0[1] == 0x4E }
            #expect(sent.last?[1] == 0x4E, "the arrow comes last")
            return sent.count - 1
        }
        #expect(words(300) == 2 && words(290) == 2 && words(280) == 0 && words(270) == 0)
        #expect(words(260, "Ring Road") == 2)
    }

    @Test func aTripperIsNotSentAPictureItCannotLeaveOnConnecting() {
        let (coordinator, _) = link(TripperDriver(), acknowledged: false)
        #expect(transport.writes == [TripperFrame.ping])
        coordinator.beginSession(session)
        transport.writes = []
        for second in 0..<6 {
            clock.advance(by: .seconds(1))
            _ = coordinator.receive(snapshot(.roundaboutClockwise, 300 - second * 10, exit: 2))
        }
        #expect(transport.writes.allSatisfy { $0[1] == 0x11 && $0[2] == 0x0C }, "no pings between arrows")
        coordinator.endSession()
        #expect(transport.writes.last == TripperDriver().clear[0])
    }

    @Test func packetsThatBelongTogetherStayTogether() {
        let pump = ClusterWritePump(transport: transport, clock: clock, link: ClusterLinkInfo(
            navigationWriteMode: .withResponse, statusWriteMode: .withResponse, maximumWriteLength: 244), clear: [[9], [9]])
        var events: [ClusterWriteEvent] = []
        pump.onEvent = { events.append($0) }
        pump.submitNavigation([[1], [2], [3]])
        pump.submitNavigation([[4], [5]])
        pump.submitNavigation([[6], [7]])
        pump.submitStatus([8])
        pump.submitKeepalive([10])
        pump.didCompleteWrite(on: .navigation, success: true)
        pump.didCompleteWrite(on: .navigation, success: true)
        #expect(transport.writes == [[1], [2], [3]])
        pump.submitClear()
        pump.didCompleteWrite(on: .navigation, success: true)
        pump.didCompleteWrite(on: .navigation, success: true)
        #expect(transport.writes == [[1], [2], [3], [9], [9]] && events.isEmpty, "half a clear is no clear")
        pump.didCompleteWrite(on: .navigation, success: true)
        #expect(events == [.clearAcknowledged])
    }

    @Test func aClearThatFailsHalfWayStartsOver() {
        let pump = ClusterWritePump(transport: transport, clock: clock, link: ClusterLinkInfo(
            navigationWriteMode: .withResponse, statusWriteMode: nil, maximumWriteLength: 244), clear: [[1], [2]])
        var acknowledged = 0
        pump.onEvent = { if $0 == .clearAcknowledged { acknowledged += 1 } }
        pump.submitClear()
        pump.didCompleteWrite(on: .navigation, success: true)
        pump.didCompleteWrite(on: .navigation, success: false)
        #expect(transport.writes == [[1], [2], [1]] && acknowledged == 0)
        pump.didCompleteWrite(on: .navigation, success: true)
        pump.didCompleteWrite(on: .navigation, success: true)
        #expect(acknowledged == 1)
    }

    @Test func aNewLinkGetsTheOpeningAgainEvenWithoutAClear() {
        let (coordinator, pump) = link(OpeningDriver(), acknowledged: true)
        answerAll(pump)
        coordinator.beginSession(session)
        _ = coordinator.receive(snapshot(.turnLeft, 300))
        answerAll(pump)
        #expect(transport.writes.filter { $0 == [1] }.count == 1)
        coordinator.linkLost()
        let next = ClusterWritePump(transport: transport, clock: clock, link: ClusterLinkInfo(
            navigationWriteMode: .withResponse, statusWriteMode: nil, maximumWriteLength: 244), clear: [[9]])
        coordinator.linkReady(next, driver: OpeningDriver())
        answerAll(next)
        #expect(transport.writes.filter { $0 == [1] }.count == 2)
    }

    @Test func theOpeningAndWordsSurviveNewerGuidance() {
        let (coordinator, pump) = link(OpeningDriver(), acknowledged: true)
        coordinator.beginSession(session)
        for metres in [300, 290, 280] {
            clock.advance(by: .milliseconds(100))
            _ = coordinator.receive(snapshot(.turnLeft, metres))
        }
        #expect(transport.writes == [[3]], "the bike hasn't answered the first write yet")
        answerAll(pump)
        #expect(transport.writes == [[3], [1], [4], [2, 28]])
    }

    @Test func aRideThatBeginsOffTheRouteStillGetsItsOpening() {
        let (coordinator, pump) = link(OpeningDriver(), acknowledged: true)
        coordinator.beginSession(session)
        coordinator.beginReroute(id: UUID(), session: session)
        _ = coordinator.receive(snapshot(.turnLeft, 300, state: .rerouting))
        answerAll(pump)
        #expect(transport.writes.last == [5])
        clock.advance(by: .milliseconds(100))
        _ = coordinator.receive(snapshot(.turnLeft, 300))
        answerAll(pump)
        #expect(transport.writes.suffix(3) == [[1], [4], [2, 30]])
    }

    @Test func aFailedWriteBringsTheOpeningAndWordsBack() {
        let (coordinator, pump) = link(OpeningDriver(), acknowledged: true)
        answerAll(pump)
        coordinator.beginSession(session)
        _ = coordinator.receive(snapshot(.turnLeft, 300))
        #expect(transport.writes.last == [1])
        pump.didCompleteWrite(on: .navigation, success: false)
        clock.advance(by: .milliseconds(100))
        _ = coordinator.receive(snapshot(.turnLeft, 290))
        answerAll(pump)
        #expect(transport.writes.suffix(3) == [[1], [4], [2, 29]])
    }

    @Test func aPacketTooLongForTheLinkBringsTheOpeningAndWordsBack() {
        let (coordinator, pump) = link(OpeningDriver(), acknowledged: true)
        answerAll(pump)
        coordinator.beginSession(session)
        transport.limit = 1
        _ = coordinator.receive(snapshot(.turnLeft, 300))
        answerAll(pump)
        #expect(!transport.writes.contains([1]), "none of it is sent")
        transport.limit = 244
        clock.advance(by: .milliseconds(100))
        _ = coordinator.receive(snapshot(.turnLeft, 290))
        answerAll(pump)
        #expect(transport.writes.suffix(3) == [[1], [4], [2, 29]])
    }

    @Test func disconnectingWaitsLongEnoughForALongClear() throws {
        let driver = SuzukiDriver(try #require(SuzukiModel(name: "SBM210000000")))
        let (coordinator, pump) = link(driver, acknowledged: true)
        answerAll(pump)
        transport.writes = []
        var released = 0
        coordinator.clearForLinkRelease { released = transport.writes.count }
        for _ in 0..<9 {
            clock.advance(by: .milliseconds(200))
            coordinator.tick()
            pump.didCompleteWrite(on: .navigation, success: true)
        }
        #expect(released == 0 && transport.writes.count == 10, "nine of ten answered after 1.8 seconds")
        pump.didCompleteWrite(on: .navigation, success: true)
        #expect(released == 10)
    }

    @Test func aNegativeDistanceIsNotDrawn() {
        let (coordinator, _) = link(NtorqDriver(), acknowledged: false)
        coordinator.beginSession(session)
        _ = coordinator.receive(snapshot(.turnLeft, -1))
        #expect(coordinator.intent == .clear(.missingProgress))
    }
}
