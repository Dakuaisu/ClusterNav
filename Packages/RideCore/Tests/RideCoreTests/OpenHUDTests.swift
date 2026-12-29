import Foundation
import Testing
@testable import RideCore

/// The bytes that the app's driver and the decoder in hud/decoder are both checked against.
struct OpenHUDVectors: Decodable {
    struct UUIDs: Decodable { var service, frame, events: String }
    struct Case: Decodable {
        struct Input: Decodable {
            var phase, maneuver: String
            var stepMetres, remainingMetres, remainingMinutes, arrivalHour24, arrivalMinute: Int
            var roadText, roundaboutDirection: String?
            var roundaboutExit: Int?
            struct Bend: Decodable { var isLeft, isHairpin: Bool }
            var bend: Bend?
            var groupNeedsHelp: Bool?
        }
        var name: String
        var seq: Int
        var input: Input
        /// Nil when the display has no picture for it.
        var frames: [String]?
    }
    struct Heartbeat: Decodable { var name, frame: String; var seq, hour, minute, second, batteryBars: Int; var groupNeedsHelp: Bool }
    struct Clear: Decodable { var seq: Int; var frame: String }
    struct Event: Decodable {
        struct Fields: Decodable { var type: String; var major, minor, capabilities, buttons, button, percent: Int?; var press: String?; var charging: Bool? }
        var name, hex: String
        var fields: Fields
    }

    var uuids: UUIDs
    var cases: [Case]
    var heartbeats: [Heartbeat]
    var clear: Clear
    var events: [Event]

    static let url = Bundle.module.url(forResource: "open-hud-v1", withExtension: "json", subdirectory: "open-hud")!
    static let shared = try! JSONDecoder().decode(OpenHUDVectors.self, from: Data(contentsOf: url))
}

@Suite("Open HUD frames")
struct OpenHUDTests {
    /// A package can't reach outside its folder for a resource, so there are two copies.
    @Test func theVectorsAreTheOnesInTheHUDFolder() throws {
        var root = URL(filePath: #filePath)
        for _ in 0..<5 { root.deleteLastPathComponent() }
        #expect(try Data(contentsOf: root.appending(path: "hud/vectors/open-hud-v1.json")) == Data(contentsOf: OpenHUDVectors.url))
        #expect(OpenHUDVectors.shared.cases.count == 18)
    }

    // MARK: Bytes

    private let driver = OpenHUDDriver()
    private let vectors = OpenHUDVectors.shared

    private func guidance(_ i: OpenHUDVectors.Case.Input) throws -> ClusterGuidance {
        let phases: [String: ClusterGuidance.Phase] = ["turn": .turn, "rerouting": .rerouting, "arrived": .arrived]
        return ClusterGuidance(phase: try #require(phases[i.phase]), maneuver: try #require(Maneuver(rawValue: i.maneuver)),
                               roundaboutExit: i.roundaboutExit, roundaboutDirection: i.roundaboutDirection.flatMap(RoundaboutDirection.init),
                               stepMetres: i.stepMetres, remainingMetres: i.remainingMetres, remainingMinutes: i.remainingMinutes,
                               arrivalHour24: i.arrivalHour24, arrivalMinute: i.arrivalMinute, roadText: i.roadText,
                               bend: i.bend.map { .init(isLeft: $0.isLeft, isHairpin: $0.isHairpin) }, groupNeedsHelp: i.groupNeedsHelp ?? false)
    }

    private func frame(_ text: String) -> [UInt8] { bytes(text.replacing(" ", with: "")) }

    @Test func everyCaseInTheVectorsIsEncodedByteForByte() throws {
        for vector in vectors.cases {
            let display = driver.display(try guidance(vector.input))
            guard let frames = vector.frames else { #expect(display == nil, "\(vector.name)"); continue }
            let shown = try #require(display, "\(vector.name)")
            let sent = (shown.opening + shown.words + shown.packets).enumerated().map { driver.numbered($1, vector.seq + $0) }
            #expect(sent == frames.map(frame), "\(vector.name)")
        }
    }

    @Test func theHeartbeatAndTheClearMatchTheVectors() {
        for vector in vectors.heartbeats {
            let clock = ClusterClock(hour24: vector.hour, minute: vector.minute, second: vector.second)
            #expect(driver.numbered(driver.keepalive(clock: clock, batteryBars: vector.batteryBars, groupNeedsHelp: vector.groupNeedsHelp), vector.seq) == frame(vector.frame), "\(vector.name)")
        }
        #expect(driver.clear.map { driver.numbered($0, vectors.clear.seq) } == [frame(vectors.clear.frame)])
    }

    @Test func everyEventInTheVectorsIsRead() throws {
        for vector in vectors.events {
            let f = vector.fields
            let expected: OpenHUDEvent = switch f.type {
            case "hello": .hello(major: UInt8(try #require(f.major)), minor: UInt8(try #require(f.minor)), capabilities: UInt8(try #require(f.capabilities)),
                                 buttons: UInt8(try #require(f.buttons)))
            case "button": .button(UInt8(try #require(f.button)), isLong: f.press == "long")
            default: .battery(percent: f.percent.map(UInt8.init), isCharging: f.charging == true)
            }
            #expect(OpenHUDEvent(frame(vector.hex)) == expected, "\(vector.name)")
        }
        for bad in [[], [0x81, 1, 0], [0x82, 0, 1], [0x82, 9, 1], [0x82, 1, 0], [0x82, 1, 3], [0x82, 1], [0x83], [0x01, 0, 0], [0x84, 1, 1]] as [[UInt8]] {
            #expect(OpenHUDEvent(bad) == nil, "\(bad)")
        }
    }

    /// The numbers are fixed for ever, and a display shows no arrow for one it doesn't know.
    @Test func everyManeuverHasItsOwnNumberAndUnsupportedHasNone() {
        let numbers = Maneuver.allCases.filter { $0 != .unsupported }.compactMap(OpenHUDDriver.icon)
        #expect(numbers.sorted() == Array(1...21) && OpenHUDDriver.icon(.unsupported) == nil)
    }

    @Test func noFrameIsLongerThanTwentyBytes() throws {
        for maneuver in Maneuver.allCases {
            let long = ClusterGuidance(maneuver: maneuver, roundaboutExit: 3, stepMetres: .max, remainingMetres: .max, remainingMinutes: .max, arrivalHour24: .max,
                                       arrivalMinute: .max, roadText: String(repeating: "ಬೆಂಗಳೂರು ", count: 200))
            guard let shown = driver.display(long) else { continue }
            #expect((shown.words + shown.packets).allSatisfy { $0.count <= 20 } && shown.words.count <= 3 && !shown.words.isEmpty)
            let text = shown.words.flatMap { $0.dropFirst(4) }
            #expect(text.count <= 48 && String(decoding: text, as: UTF8.self).utf8.elementsEqual(text), "never cut inside a character")
        }
    }

    @Test func everyFrameIsNumberedInItsSecondByte() throws {
        let shown = try #require(driver.display(try guidance(vectors.cases[0].input)))
        let clock = ClusterClock(hour24: 9, minute: 0, second: 0)
        for packet in shown.words + shown.packets + driver.clear + [driver.keepalive(clock: clock, batteryBars: 3)] {
            for (count, number) in [(0, 0), (5, 5), (256, 0), (-1, 255), (Int.max, 255), (Int.min, 0)] as [(Int, UInt8)] {
                let sent = driver.numbered(packet, count)
                #expect(sent[1] == number && sent.count == packet.count && sent[0] == packet[0] && sent.dropFirst(2) == packet.dropFirst(2))
            }
        }
        #expect(driver.numbered([4], 9) == [4] && driver.numbered([], 9).isEmpty)
    }

    /// A display keeps the last text, and shows it only with an arrow that names it.
    @Test func theSameRoadAlwaysHasTheSameNumberAndNeverZero() {
        #expect(OpenHUDDriver.textID(Array("MG Road".utf8)) == 183)
        var seen: Set<UInt8> = []
        for n in 0..<2_000 {
            let id = OpenHUDDriver.textID(Array("Road \(n)".utf8))
            #expect(id == OpenHUDDriver.textID(Array("Road \(n)".utf8)) && id != 0)
            seen.insert(id)
        }
        #expect(seen.count > 250)
    }

    /// `BikeConnection` compares these with what iOS writes, which is in capitals.
    @Test func theProfileUsesTheUUIDsOfTheVectors() {
        let profile = ClusterProfile.openHUD
        #expect(profile.service == vectors.uuids.service && profile.write == vectors.uuids.frame && profile.notify == vectors.uuids.events)
        #expect([profile.service, profile.write, profile.notify!].allSatisfy { $0 == $0.uppercased() && UUID(uuidString: $0) != nil })
        #expect(profile.isExperimental && profile.minimumWriteLength == 20 && !profile.answersOnPhone)
    }

    // MARK: The first words

    private func event(_ name: String) -> [UInt8] { frame(vectors.events.first { $0.name == name }!.hex) }

    @Test func aDisplayIsReadyOnceItSaysVersionOne() {
        var session = OpenHUDSession()
        #expect(session.start() == [.listen(OpenHUD.events), .read(OpenHUD.events), .timer(milliseconds: 5_000)])
        #expect(session.received(event("hello"), from: OpenHUD.events) == [.ready])
        #expect(session.received(event("hello"), from: OpenHUD.events).isEmpty && session.timedOut().isEmpty, "read and notified, it comes twice")
    }

    @Test func aDisplayOfAnotherVersionIsRefused() {
        var session = OpenHUDSession()
        #expect(session.received(event("hello-of-another-version"), from: OpenHUD.events) == [.refuse(OpenHUDSession.wrongVersion)])
    }

    @Test func aSilentDisplayIsRefused() {
        var session = OpenHUDSession()
        _ = session.start()
        #expect(session.timedOut() == [.refuse(OpenHUDSession.silent)])
    }

    @Test func aPressOnTheDisplayIsPassedOnOnceItIsReady() {
        var session = OpenHUDSession()
        #expect(session.received(event("short-press"), from: OpenHUD.events).isEmpty, "not before it has said hello")
        _ = session.received(event("hello"), from: OpenHUD.events)
        #expect(session.received(event("short-press"), from: OpenHUD.events) == [.button(HandlebarEvent(.select, .press(.short)))])
        #expect(session.received(event("long-press"), from: OpenHUD.events) == [.button(HandlebarEvent(.back, .press(.long)))])
        for bad in [[0x82, 9, 1], [0x82, 1, 3], [0x82, 0, 1], [0x82, 1]] as [[UInt8]] { #expect(session.received(bad, from: OpenHUD.events).isEmpty) }
        let all = (1...8).flatMap { session.received([0x82, $0, 1], from: OpenHUD.events) }
        #expect(all == [.select, .back, .next, .previous, .up, .down, .left, .right].map { .button(HandlebarEvent($0, .press(.short))) }, "the order in the specification")
        #expect(ClusterProfile.all.filter(\.reportsButtons).map(\.id) == [.openHUD])
    }

    @Test func whatADisplaySaysBeforeItsHelloIsIgnored() {
        var session = OpenHUDSession()
        for early in ["short-press", "battery"] { #expect(session.received(event(early), from: OpenHUD.events).isEmpty) }
        #expect(session.received(event("hello"), from: OpenHUD.frame).isEmpty, "not from there")
        #expect(session.received([], from: OpenHUD.events).isEmpty && session.received([0x81, 1], from: OpenHUD.events).isEmpty)
        #expect(session.received(event("hello"), from: OpenHUD.events) == [.ready])
    }
}

/// With the pump that numbers the frames, as on a real link.
@Suite("Open HUD on a link")
struct OpenHUDLinkTests {
    private let clock = ManualClock()
    private let transport = Recorder()
    private let session = SessionID()
    private let coordinator: SessionCoordinator
    private let pump: ClusterWritePump

    init() {
        let driver = OpenHUDDriver()
        coordinator = SessionCoordinator(clock: clock, configuration: SessionConfiguration(timeZone: TimeZone(identifier: "Asia/Kolkata")!))
        pump = ClusterWritePump(transport: transport, clock: clock, link: ClusterLinkInfo(navigationWriteMode: .withResponse, statusWriteMode: nil, maximumWriteLength: 20),
                                clear: driver.clear, numbered: { driver.numbered($0, $1) })
        coordinator.linkReady(pump, driver: driver, greeting: [])
        answerAll()
    }

    private func answerAll() { while pump.hasWriteInFlight { pump.didCompleteWrite(on: .navigation, success: true) } }

    private func guide(_ metres: Int, road: String? = "MG Road") {
        _ = coordinator.receive(NavigationSnapshot(session: session, generation: RouteGeneration(0), observedAt: clock.now, state: .active,
                                                   step: GuidanceStep(maneuver: .turnLeft, distanceMetres: metres, roadText: road),
                                                   remainingMetres: 5_000, remainingSeconds: 600, measurementAt: clock.now))
        answerAll()
    }

    private func pass(_ seconds: Int) {
        for _ in 0..<seconds * 10 {
            clock.advance(by: .milliseconds(100))
            coordinator.tick()
            answerAll()
        }
    }

    @Test func framesOnALinkCountUpWithoutGaps() {
        coordinator.beginSession(session)
        guide(300)
        pass(4)
        guide(260)
        #expect(transport.writes.map { $0[1] } == (0..<transport.writes.count).map { UInt8($0) })
        #expect(transport.writes.first?[0] == 4 && Set(transport.writes.map { $0[0] }) == [1, 2, 3, 4])
    }

    /// Without it the display says "no data" after six seconds.
    @Test func aDisplayGetsItsHeartbeatWithAndWithoutARide() {
        transport.writes = []
        pass(10)
        let quiet = transport.writes.filter { $0[0] == 3 }.count
        coordinator.beginSession(session)
        transport.writes = []
        for metres in stride(from: 300, to: 200, by: -10) {
            guide(metres)
            pass(1)
        }
        let riding = transport.writes.filter { $0[0] == 3 }.count
        #expect((4...6).contains(quiet) && (4...6).contains(riding), "\(quiet) \(riding)")
    }

    @Test func aBendIsSentAtOnceAndTakenAwayAgain() throws {
        coordinator.beginSession(session)
        guide(1_500)
        transport.writes = []
        coordinator.bend = .init(isLeft: true, isHairpin: false)
        answerAll()
        #expect(try #require(transport.writes.last { $0[0] == 1 })[15] == 0x03, "without waiting for the next position")
        transport.writes = []
        coordinator.bend = .init(isLeft: true, isHairpin: false)
        #expect(transport.writes.isEmpty, "nothing new")
        coordinator.bend = nil
        answerAll()
        #expect(try #require(transport.writes.last { $0[0] == 1 })[15] == 0)
    }

    /// Riding without a destination there are no arrows, and only the heartbeat goes to the display.
    @Test func aCallForHelpReachesTheDisplayWithoutARoute() throws {
        pass(3)
        transport.writes = []
        coordinator.groupNeedsHelp = true
        pass(2)
        #expect(try #require(transport.writes.last { $0[0] == 3 }).last == 0x08 && !transport.writes.contains { $0[0] == 1 })
        coordinator.groupNeedsHelp = false
        pass(2)
        #expect(transport.writes.last { $0[0] == 3 }?.last == 0)
    }

    @Test func otherDashboardsShowTheSameWithOrWithoutABend() throws {
        let others: [any ClusterDriver] = [NtorqDriver(), ApacheDriver(), TripperDriver(), KawasakiDriver(), HeroDriver(), HondaDriver(), MVAgustaDriver(),
                                           SuzukiDriver(try #require(SuzukiModel(name: "SBM210000000")))]
        var plain = ClusterGuidance(maneuver: .turnLeft, stepMetres: 300, remainingMetres: 5_000, remainingMinutes: 10, arrivalHour24: 9, arrivalMinute: 30, roadText: "MG Road")
        let before = others.map { $0.display(plain) }
        (plain.bend, plain.groupNeedsHelp) = (.init(isLeft: true, isHairpin: true), true)
        #expect(others.map { $0.display(plain) } == before && before.allSatisfy { $0 != nil })
        let clock = ClusterClock(hour24: 9, minute: 0, second: 0)
        for driver in others {
            #expect(driver.keepalive(clock: clock, batteryBars: 3, groupNeedsHelp: true) == driver.keepalive(clock: clock, batteryBars: 3), "\(driver.profile.name)")
        }
    }

    @Test func theRoadNameGoesFirstAndIsNotSentWithEveryArrow() {
        coordinator.beginSession(session)
        func types(_ metres: Int) -> [UInt8] {
            transport.writes = []
            clock.advance(by: .seconds(1))
            guide(metres)
            return transport.writes.map { $0[0] }.filter { $0 != 3 }
        }
        #expect(types(300) == [2, 1] && types(290) == [2, 1] && types(280) == [1] && types(270) == [1])
    }
}
