import Foundation
import Security
import Testing
@testable import RideCore

private func dump(_ bytes: [UInt8]) -> String { bytes.map { String(format: "%02X", $0) }.joined(separator: " ") }

private func turn(_ maneuver: Maneuver, _ step: Int, _ remaining: Int = 12_345, exit: Int? = nil, road: String? = nil,
                  phase: ClusterGuidance.Phase = .turn) -> ClusterGuidance {
    ClusterGuidance(phase: phase, maneuver: maneuver, roundaboutExit: exit, stepMetres: step, remainingMetres: remaining, remainingMinutes: 7,
                    arrivalHour24: 14, arrivalMinute: 35, roadText: road)
}

@Suite("Apache packets")
struct ApacheDriverTests {
    /// Recorded from the maker's app on a 2025 RTR 160 2V.
    @Test func packetsMatchRecordedOnes() {
        #expect(dump(ApacheDriver.seal(ApacheDriver.control(step: 200, minutes: 0, remaining: 234, arrow: 3)))
                == "5A 4E EB 23 EB EB EB EB 01 E8 EA 14 EB EB EA EB EB EB 4A FF")
        #expect(dump(ApacheDriver.seal(NtorqDriver.text("Turn right", id: 0x4F))) == "5B 4F BF 9E 99 85 CB 99 82 8C 83 9F EB EB EB EB EB EB 85 FF")
        #expect(ApacheDriver().clear.map(dump) == ["5A 4E EB EB EB EB EB EB EB EB EB EB EB EB EB EB EB EB BC FF"])
    }

    @Test func arrivingShowsNothingLeft() {
        let there = turn(.arrival, 4_200, 12_345, road: "MG Road", phase: .arrived)
        #expect(ApacheDriver().display(there)!.packets == [ApacheDriver.seal(ApacheDriver.control(step: 0, minutes: 0, remaining: 0, arrow: 8, arrived: true))])
        let ntorq = NtorqDriver().display(there)!
        #expect(ntorq.packets == [NtorqDriver.control(step: 0, minutes: 0, remaining: 0, arrow: 8, rows: 1, active: true)])
        #expect(ntorq.words == [NtorqDriver.text("ARRIVED", id: 0x4F)])
        let vega = MVAgustaDriver().display(there)!
        #expect(vega.packets == [MVAgustaDriver.frame("NAVI", "Finish", "", ""), MVAgustaDriver.frame("SM", "0", "0", "0")])
        #expect(vega.opening.last == MVAgustaDriver.frame("REM", "", "0", "") && vega.words == [MVAgustaDriver.frame("SM1", "875", "0", "")])
    }

    @Test func eachTVSGetsItsOwnPacketsAndAnUnknownOneNone() {
        #expect(ClusterProfile.tvs.driver(name: "TVS123") == nil)
        #expect(ClusterProfile.tvs.driver(name: "TVS123", tvsModel: .apache160) is ApacheDriver)
        for model in [TVSModel.ntorq, .jupiter, .raider] { #expect(ClusterProfile.tvs.driver(name: "TVS123", tvsModel: model) is NtorqDriver) }
        #expect(ClusterProfile.tvs.driver(name: "TVSiQUBE123", tvsModel: .ntorq) == nil && ClusterProfile.likely(name: "TVSiQUBE123") == nil)
    }
}

@Suite("Kawasaki packets")
struct KawasakiDriverTests {
    let driver = KawasakiDriver()

    /// Wazeology's test vectors.
    @Test func packetsMatchThePublishedVectors() {
        #expect(driver.display(turn(.turnLeft, 1_900))!.packets.map(dump)
                == ["14 08 00 FF FF 05 70 00 FF FF FF FF FF 10 FF 05 71 01 00 07 6C FF FF FF FF FF FF FF FF FF FF FF FF FF FF"])
        let clear = driver.clear[0]
        #expect(clear[7] == 0x30 && clear[13] == 0xF0 && Array(clear[17...20]) == [0xFF, 0, 0, 0])
        #expect(dump(KawasakiFrame.phone(battery: 2)) == "13 0C 00 FF FF 05 00 2F 30 FF FF FF FF FF FF")
        #expect(driver.icon(turn(.roundaboutCounterClockwise, 400, exit: 2)) == 31 && driver.icon(turn(.roundaboutClockwise, 400, exit: 1)) == 18)
        #expect(driver.icon(turn(.roundaboutClockwise, 400)) == nil && driver.display(turn(.straight, 0, phase: .rerouting)) == nil)
    }

    /// A subscription may deliver an old frame before the first question is sent.
    @Test func anUnsolicitedFrameDoesNotAdvanceTheQuestions() {
        var session = KawasakiSession()
        let start = session.start()
        #expect(start == KawasakiFrame.notify.map { .listen($0) } + [.timer(milliseconds: 1)])
        #expect(session.received([0x03, 0, 0], from: "") == [])
        #expect(session.timedOut().contains(.write([0x03, 0, 0], to: KawasakiFrame.control, response: true)))
    }

    @Test func itAsksOneQuestionAtATimeAndChangesNothing() {
        var session = KawasakiSession(), asked: [UInt8] = []
        var steps = session.start()
        #expect(steps.prefix(3).allSatisfy { if case .listen = $0 { true } else { false } })
        steps = session.timedOut()
        while steps != [.ready] {
            guard case .write(let bytes, KawasakiFrame.control, true)? = steps.dropLast().last else { Issue.record("no question"); return }
            asked.append(bytes[0])
            #expect(session.received([0x4A, 1, 2, 3], from: "") == [], "telemetry is no answer")
            steps = asked.count % 3 == 0 ? session.timedOut() : session.received([0x20, 0, 0, bytes[0]], from: "")
        }
        #expect(asked == [0x03, 0x40, 0x1A, 0x1D, 0x47, 0x41, 0x1B, 0x48, 0x1E, 0x45] && !asked.contains(0x0A))
        #expect(session.timedOut() == [] && session.received([0x20, 0, 0, 0x14], from: "") == [])
    }

    @Test func aDashboardWithoutDirectionsIsRefused() {
        var session = KawasakiSession()
        _ = session.start(); _ = session.timedOut(); _ = session.timedOut()
        let answer = session.received([0x1A, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xF0, 0], from: "")
        guard case .refuse? = answer.first else { Issue.record("not refused"); return }
    }

    /// It confirms that a question arrived before it answers it.
    @Test func aRefusalCountsEvenAfterTheNextQuestionIsOnItsWay() {
        let no: [UInt8] = [0x1A, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xF0, 0]
        var session = KawasakiSession()
        _ = session.start(); _ = session.timedOut(); _ = session.timedOut(); _ = session.timedOut()
        #expect(session.received([0x20, 0, 0, 0x1A], from: "").contains(.write([0x1D, 0, 0], to: KawasakiFrame.control, response: true)))
        guard case .refuse? = session.received(no, from: "").first else { Issue.record("not refused"); return }
        while session.timedOut() != [.ready] {}
        guard case .refuse? = session.received(no, from: "").first else { Issue.record("not refused at the end"); return }
        #expect(session.received([0x1A, 0, 0], from: "") == [], "too short to say so")
    }
}

@Suite("Hero packets")
struct HeroDriverTests {
    let clock = ClusterClock(hour24: 14, minute: 35, second: 0)
    private func text(_ bytes: [UInt8]) -> String { String(decoding: bytes, as: UTF8.self) }

    /// EasyTurnbyTurn's test vectors.
    @Test func packetsMatchThePublishedVectors() {
        #expect(text(HeroDriver.navigation("E", step: 500, clock: clock, remaining: 12_345, road: "Delhi Road, Jaipur"))
                == "\n1E0500 102p35m00000012k~~~~~04Delhi Road, Jaipur\n")
        for (metres, shown) in [(430, "0450 1"), (120, "0120 1"), (80, "0080 1"), (7, "0005 1"), (-5, "0005 1"), (1_234, "01.2 k"), (996, "0001 k"),
                                (9_400, "09.4 k"), (9_600, "0010 k"), (12_400, "0012 k"), (1_050, "01.1 k"), (1_150, "01.1 k"), (1_250, "01.2 k")] { #expect(HeroDriver.distance(metres) == shown) }
        for (metres, shown) in [(850, "008501"), (1_000, "00001k"), (9_400, "009.4k"), (9_600, "00010k"), (12_345, "00012k")] {
            #expect(HeroDriver.remaining(metres) == shown)
        }
        #expect(Set([0, 999, 9_400, 999_999, 9_999_500, .max].map { HeroDriver.navigation("I", step: $0, clock: clock, remaining: $0, road: "").count }).count == 1)
        for (road, shown) in [("Short", "Short~~~~~~~~~~~~~"), ("A very long road name here", "A very long road n"),
                              ("Church Street / Kadamba Depot Rd", "Church Street Kada"), ("", "~~~~~~~~~~~~~~~~~~")] { #expect(HeroDriver.road(road) == shown) }
    }

    @Test func clearingNeverEndsWithAnArrow() {
        let clear = HeroDriver().clear.map(text)
        #expect(clear.count == 2 && clear[0].hasPrefix("\n1G00000100a00m000") && clear[1].hasPrefix("\n3"))
        #expect(HeroDriver().display(turn(.roundaboutClockwise, 200, exit: 2)) == nil)
        #expect(ClusterProfile.hero.accepts(name: "MDL0100001") && !ClusterProfile.hero.accepts(name: "MDL0200001") && !ClusterProfile.hero.accepts(name: nil))
    }

    @Test func everyPacketFromTheBikeIsPaidFor() {
        var session = HeroSession()
        #expect(session.start().last == .ready)
        #expect(session.received([10, 65, 0, 50, 101, 10], from: HeroSession.data) == [.write([1], to: HeroSession.credits, response: true)])
        #expect(session.received([5], from: HeroSession.bikeCredits) == [])
    }
}

@Suite("MV Agusta packets")
struct MVAgustaDriverTests {
    /// The shapes recorded from the maker's app.
    @Test func packetsHaveTheRecordedShape() {
        #expect(MVAgustaDriver.frame("SM", "0", "3750", "5", "") == Array("\rSM\u{1E}0\u{1E}3750\u{1E}5\u{1E}\r".utf8))
        let shown = MVAgustaDriver().display(turn(.turnLeft, 5, 3_750, road: "Rosenstraße\r\u{1E}"))!
        #expect(shown.packets == [Array("\rNAVI\u{1E}turn-left\u{1E}Rosenstrae\n\u{1E}Rosenstrae\r".utf8), Array("\rSM\u{1E}0\u{1E}3750\u{1E}5\r".utf8)])
        #expect(shown.words == [Array("\rSM1\u{1E}875\u{1E}7\u{1E}\r".utf8)])
        #expect(MVAgustaDriver.icon(turn(.roundaboutClockwise, 5, exit: 3)) == "roundabout-left-3" && MVAgustaDriver.icon(turn(.merge, 5)) == nil)
        let long = MVAgustaDriver().display(turn(.roundaboutCounterClockwise, 99_999, 9_999_999, exit: 12, road: String(repeating: "W", count: 99)))!
        #expect((long.opening + long.words + long.packets).allSatisfy { $0.count <= ClusterProfile.mvAgusta.minimumWriteLength })
        let odd = MVAgustaDriver().display(turn(.turnLeft, 5, 3_750, road: "MG\u{7F} Road"))!
        #expect(odd.packets[0] == MVAgustaDriver.frame("NAVI", "turn-left", "MG Road\n", "MG Road"))
    }
}

@Suite("Honda packets")
struct HondaDriverTests {
    /// RoadSync's own screen, recorded.
    @Test func screensHaveTheRecordedShape() {
        let title: [UInt8] = [1, 0, 5, 10] + Array("Navigating".utf8)
        let distance: [UInt8] = [0, 1, 4, 3, 1, 4, 1, 0, 5, 0, 0x2C, 0, 5] + Array("300 m".utf8) + [0, 0]
        #expect(HondaDriver().display(turn(.turnRight, 300))!.packets == [title + distance])
        #expect(HondaDriver().numbered([1, 0, 5], 3) == [1, 0x73, 5] && HondaDriver().numbered([1, 0], 127)[1] == 0xEF && HondaDriver().numbered([1, 0], 128)[1] == 0x70)
        #expect(HondaSession.assignments.map(dump).prefix(3) == ["01 01 00 05 01 07 80 00", "01 02 00 06 01 07 81 00", "01 03 00 01 02"])
        #expect(HondaSession.assignments.count == 27 && dump(HondaSession.assignments[26]) == "02 1B 00 12 27 27 27")
        #expect(HondaCrypto.crc(Array("123456789".utf8)) == [0x3D, 0xBB])
    }

    @Test func strangeNumbersAreBounded() {
        #expect(HondaDriver.distance(-5) == "0 m" && HondaDriver.distance(.max) == "99999.9 km")
        let long = HondaDriver.screen(39, String(repeating: "é", count: 200))
        #expect(long.count <= ClusterProfile.honda.minimumWriteLength)
        #expect(long[26] == 32 && long.count == 61)
        for count in [Int.min, -128, -113, -1, 0, 127, .max] { #expect((0x70...0xEF).contains(HondaDriver().numbered([1, 0], count)[1])) }
    }

    /// The bike's side of the first pairing, played by the test.
    @Test func firstPairingEndsWithAKeyThatIsUsedNextTime() throws {
        let shared = [UInt8](1...16)
        var session = HondaSession(key: nil)
        #expect(session.start() == [.read(HondaGATT.securityStatus)])
        guard case .write(let hello, HondaGATT.securityControl, true)? = session.received([0], from: HondaGATT.securityStatus).first else { Issue.record("no key sent"); return }
        #expect(hello.count == 129 && hello[0] == 2)
        let block = [UInt8](repeating: 0, count: 110) + shared + HondaCrypto.crc(shared)
        let der: [UInt8] = [0x30, 0x81, 0x89, 0x02, 0x81, 0x81, 0x00] + hello[1...] + [0x02, 0x03, 0x01, 0x00, 0x01]
        let open = try #require(SecKeyCreateWithData(Data(der) as CFData, [kSecAttrKeyType: kSecAttrKeyTypeRSA, kSecAttrKeyClass: kSecAttrKeyClassPublic] as CFDictionary, nil))
        let answer = try #require(SecKeyCreateEncryptedData(open, .rsaEncryptionRaw, Data(block) as CFData, nil) as Data?)
        let proof = session.received([UInt8](answer), from: HondaGATT.securityAnswer)
        #expect(proof.first == .write(HondaCrypto.proof(shared)!, to: HondaGATT.securityControl, response: true))
        let yes = [0, 0] + HondaCrypto.aes(0, shared, [1, 9, 0, 0, 0])!
        var steps = session.received(yes, from: HondaGATT.securityAnswer)
        #expect(steps.first == .remember(shared))
        for item in HondaSession.assignments { steps = session.received(Array(item[0...2]) + [13], from: HondaGATT.assign) }
        #expect(steps.contains(.write([0x0A, 0], to: HondaGATT.screen, response: false)))
        #expect(session.received([0x0A, 0, 1], from: HondaGATT.screen) == [.ready])

        var later = HondaSession(key: shared)
        _ = later.start()
        #expect(later.received([1], from: HondaGATT.securityStatus).first == proof.first)
    }

    /// Up to where the bike says that the phone's screen is shown.
    private func session(upToTheScreen: Bool = true) throws -> HondaSession {
        let shared = [UInt8](1...16)
        var session = HondaSession(key: shared)
        _ = session.start()
        _ = session.received([1], from: HondaGATT.securityStatus)
        _ = session.received([0, 0] + (try #require(HondaCrypto.aes(0, shared, [1, 9, 0, 0, 0]))), from: HondaGATT.securityAnswer)
        for item in HondaSession.assignments { _ = session.received(Array(item[0...2]) + [1], from: HondaGATT.assign) }
        if upToTheScreen { #expect(session.received([0x0A, 0, 1], from: HondaGATT.screen) == [.ready]) }
        return session
    }

    /// One byte for each press, after ScooterLink's notes. The dashboard sends more of them while the button is held.
    @Test func buttonsAreReportedOnceTheScreenIsUp() throws {
        var session = try session()
        let meanings: [(UInt8, HandlebarButton?)] = [(0x01, .previous), (0x02, .next), (0x03, .back), (0x04, .select), (0x05, nil), (0x06, nil), (0x07, .mute),
                                                     (0x08, .menu), (0x09, nil), (0x0A, nil), (0x00, nil), (0x0B, nil), (0xFF, nil)]
        for (byte, button) in meanings {
            let expected = button.map { [ClusterStep.button(HandlebarEvent($0, .tap))] } ?? []
            #expect(session.received([byte], from: HondaGATT.buttons) == expected, "\(byte)")
        }
        for odd in [[], [4, 0], [4, 4]] as [[UInt8]] { #expect(session.received(odd, from: HondaGATT.buttons).isEmpty) }
        #expect(session.received([4], from: HondaGATT.assign).isEmpty && ClusterProfile.honda.reportsButtons)
    }

    @Test func nothingIsReportedBeforeTheScreenIsUp() throws {
        var session = try session(upToTheScreen: false)
        #expect(session.received([4], from: HondaGATT.buttons).isEmpty)
    }

    @Test func aBikePairedElsewhereOrAWrongAnswerIsRefused() {
        var session = HondaSession(key: nil)
        _ = session.start()
        #expect(session.received([1], from: HondaGATT.securityStatus) == [.refuse(HondaSession.notPaired)])
        var other = HondaSession(key: [UInt8](1...16))
        _ = other.start(); _ = other.received([1], from: HondaGATT.securityStatus)
        guard case .refuse? = other.received([UInt8](repeating: 7, count: 18), from: HondaGATT.securityAnswer).first else { Issue.record("not refused"); return }
    }
}
