import Foundation
import Testing
@testable import RideCore

private func dump(_ bytes: [UInt8]) -> String { bytes.map { String(format: "%02X", $0) }.joined(separator: " ") }

private func turn(_ maneuver: Maneuver, _ step: Int, _ remaining: Int = 12_345, exit: Int? = nil, to direction: RoundaboutDirection? = nil,
                  road: String? = nil) -> ClusterGuidance {
    ClusterGuidance(maneuver: maneuver, roundaboutExit: exit, roundaboutDirection: direction, stepMetres: step, remainingMetres: remaining,
                    remainingMinutes: 25, arrivalHour24: 19, arrivalMinute: 42, roadText: road)
}

@Suite("Suzuki packets")
struct SuzukiDriverTests {
    let gixxer = SuzukiDriver(SuzukiModel(name: "SBM210000000")!)
    let access = SuzukiDriver(SuzukiModel(name: "SAS010000000")!)

    /// The expected bytes are Zuki Nav's own test vectors, made from the maker's app.
    @Test func packetsMatchThePublishedVectors() {
        #expect(gixxer.display(turn(.turnRight, 356))!.packets.map(dump)
                == ["A5 31 04 FF 30 33 35 30 4D 30 37 34 32 50 4D FF FF FF 31 32 2E 33 4B 31 31 FF FF FF 1E 7F"])
        #expect(dump(gixxer.hello("Atharva", firstTime: false))
                == "A5 36 41 74 68 61 72 76 61 00 00 00 00 00 00 00 00 00 00 00 00 00 FF FF FF FF FF 52 4A 7F")
        let clock = ClusterClock(hour24: 13, minute: 7, second: 59)
        #expect(dump(gixxer.status(clock, batteryBars: 1, signalBars: 2))
                == "A5 33 31 4E FF FF FF 32 30 31 30 37 35 39 4E 4E FF FF FF FF FF 00 00 01 FF FF FF FF AB 7F")
        #expect(dump(access.status(clock, batteryBars: 1, signalBars: 0))
                == "A5 33 31 4E FF FF FF 30 30 31 30 37 35 39 4E 4E FF FF FF FF FF FF FF FF FF FF FF FF 5A 7F")
    }

    /// Recorded from the maker's app on real bikes.
    @Test func packetsMatchRecordedOnes() {
        #expect(dump(gixxer.navigation(9, 0, 0, (0, 6), status: "5"))
                == "A5 31 09 FF 30 30 30 30 4D 31 32 30 36 41 4D FF FF FF 30 30 30 30 4D 35 31 FF FF FF 0A 7F")
        #expect(dump(gixxer.navigation(8, 120, 5_100, (17, 28)))
                == "A5 31 08 FF 30 31 32 30 4D 30 35 32 38 50 4D FF FF FF 30 35 2E 31 4B 31 31 FF FF FF 1F 7F")
        #expect(dump(gixxer.hello("ARJUN", firstTime: true))
                == "A5 36 41 52 4A 55 4E 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 FF FF FF FF FF 46 F7 7F")
    }

    @Test func distancesNeverReadTooFar() {
        func shown(_ metres: Int) -> String { let d = SuzukiFrame.distance(metres); return d.digits + d.unit }
        #expect([0, 999, 1_000, 2_580, 9_999, 10_150, 99_999, 123_400, 99_999_999].map(shown)
                == ["0000M", "0999M", "01.0K", "02.5K", "09.9K", "10.1K", "99.9K", "0123K", "9999K"])
    }

    @Test func onlyKnownDashboardsAreAccepted() {
        #expect(SuzukiModel(name: "SBM010000000")?.name == "V-Strom SX" && SuzukiModel(name: "SAS110000000")?.family == .a)
        for name in ["SCS000000000", "SBM21", "SXX210000000", "Speaker 1234", "", nil] { #expect(SuzukiModel(name: name) == nil, "\(name ?? "nil")") }
        #expect(SuzukiDriver(SuzukiModel(name: "SBS400000000")!).icon(turn(.rampLeft, 100)) == 38 && gixxer.icon(turn(.rampLeft, 100)) == 44)
    }

    @Test func namesInSmallLettersAndLongNamesAreFine() {
        #expect(SuzukiModel(name: "sbm210000000") == SuzukiModel(name: "SBM210000000"))
        for name in [String(repeating: "é", count: 20), "Zoë " + String(repeating: "\u{1F3CD}", count: 9), String(repeating: "A", count: 40)] {
            let hello = gixxer.hello(name, firstTime: true)
            #expect(hello.count == 30 && hello[22...27] == [0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0x46], "\(name)")
            #expect(String(bytes: hello[2..<22].prefix { $0 != 0 }, encoding: .utf8) != nil, "no half character")
        }
    }

    @Test func whatItCannotDrawIsNotShown() {
        #expect(gixxer.display(turn(.unsupported, 100)) == nil && gixxer.display(turn(.merge, 100)) == nil)
        #expect(gixxer.display(turn(.roundaboutClockwise, 100, exit: 2)) == nil, "the direction is unknown")
        #expect(gixxer.icon(turn(.roundaboutClockwise, 100, exit: 2, to: .straight)) == 23)
        #expect(gixxer.display(turn(.roundaboutCounterClockwise, 100, exit: 2, to: .left)) == nil)
        #expect(gixxer.clear.count == 10 && gixxer.clear.allSatisfy { $0[24] == 0x30 && $0.count == 30 })
    }
}

@Suite("TVS Ntorq packets")
struct NtorqDriverTests {
    let driver = NtorqDriver()

    /// Ntorq Companion's test vectors.
    @Test func packetsMatchThePublishedVectors() {
        #expect(NtorqDriver.control(step: 900, minutes: 3, remaining: 70_000, arrow: 3, rows: 2, active: true)
                == [0x5A, 0x4E, 0x03, 0x84, 0x00, 0x03, 0x01, 0x11, 0x70, 3, 2, 1, 0, 0, 0, 0, 0, 0, 0, 0xFF])
        #expect(NtorqDriver.control(step: 99_999, minutes: 0, remaining: 0, arrow: 7, rows: 1, active: true)[2...8] == [0xFF, 0xFF, 0, 0, 0, 0xFF, 0xFF])
        let words: [UInt8] = [0x5B, 0x4F] + Array("TAKE RIGHT".utf8) + [0, 0, 0, 0, 0, 0, 0, 0xFF]
        #expect(NtorqDriver.text("TAKE RIGHT", id: 0x4F) == words)
        #expect(driver.keepalive(clock: ClusterClock(hour24: 19, minute: 5, second: 42, day: 10, month: 12, year: 2026), batteryBars: 4)
                == [0x5B, 0x4A, 0x44, 0, 0, 2, 7, 5, 42, 1, 0, 0, 10, 12, 26, 0, 0, 0, 0, 0xFF])
        for (text, shown) in [("Hello, World!", "Hello World"), ("Café", "Cafe"), ("NH-44 <- ^", "NH-44 <- ^"), ("  a   b  ", "a b"),
                              ("काठमाडौं Road", "Road"), ("", ""), (String(repeating: "B", count: 30), String(repeating: "B", count: 17))] {
            #expect(NtorqDriver.clean(text) == shown)
        }
    }

    @Test func aTurnIsAnArrowAndItsWords() {
        let shown = driver.display(turn(.turnRight, 300, road: "MG Road"))!
        #expect(shown.packets.count == 1 && shown.packets[0][9] == 3 && shown.packets[0][10] == 2 && shown.words.map { $0[1] } == [0x4F, 0x50])
        #expect(driver.display(turn(.turnLeft, 300))!.words.count == 1)
        #expect((shown.words + shown.packets).allSatisfy { $0.count == 20 && $0[19] == 0xFF })
    }

    @Test func aRoundaboutNamesItsExitOrIsNotShown() {
        let shown = driver.display(turn(.roundaboutClockwise, 300, exit: 2, to: .left))!
        #expect(shown.name == "RNDABT X2" && shown.packets[0][9] == 7)
        #expect(driver.display(turn(.roundaboutClockwise, 300, to: .left)) == nil)
        for maneuver in Maneuver.allCases { if let arrow = NtorqDriver.arrow(maneuver) { #expect(arrow.words.count <= 10) } }
    }

    @Test func aDashboardThatWantsTheMakersKeyIsLeftAlone() {
        #expect(driver.refusal([0x9B, 0xF2] + [UInt8](repeating: 1, count: 18)) != nil)
        #expect(driver.refusal([0x5A, 0x10] + [UInt8](repeating: 0, count: 18)) == nil && driver.refusal([]) == nil)
        #expect(driver.clear.first?[11] == 0)
    }
}

@Suite("Tripper Pod packets")
struct TripperDriverTests {
    let driver = TripperDriver()
    let clock = ClusterClock(hour24: 23, minute: 51, second: 0)

    /// WazeTripper's test vectors, most of them logged on a Meteor 350.
    @Test func packetsMatchThePublishedVectors() {
        #expect(TripperFrame.crc16(Array("123456789".utf8)) == 0x29B1)
        #expect(dump(TripperFrame.showPIN) == "21 01 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 50 A7")
        #expect(dump(TripperFrame.resume) == "21 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 40 45")
        #expect(dump(TripperFrame.ping) == "03 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 45 D9")
        #expect(dump(TripperDriver.navigation(0x14, step: 167, remaining: 2_542, night: true))
                == "10 11 14 00 A7 01 01 FF FF FF 41 00 19 02 00 00 00 00 19 1A")
        #expect(dump(TripperDriver.navigation(0x14, step: 166, remaining: 2_942, night: true))
                == "10 11 14 00 A6 01 01 FF FF FF 41 00 1D 02 00 00 00 00 64 DA")
        #expect(dump(TripperDriver.navigation(0x00, step: 68, remaining: 68, night: true))
                == "10 11 00 00 44 01 21 FF FF FF 41 00 44 01 00 00 00 00 68 CA")
        #expect(dump(driver.clear[0]) == "10 11 1C 00 00 00 00 00 00 00 00 00 00 00 00 00 00 00 0B EA")
    }

    @Test func theClockIsSentAsTheMakersPhoneAppSendsIt() {
        #expect(TripperFrame.time(clock)[1...2] == [0x8B, 51])
        #expect(TripperFrame.time(ClusterClock(hour24: 0, minute: 8, second: 0))[1...2] == [0x4C, 8])
        #expect(TripperFrame.time(ClusterClock(hour24: 21, minute: 52, second: 0))[1] == 0x89)
    }

    @Test func distancesAndEmphasis() {
        #expect(TripperFrame.distance(999) == [0x03, 0xE7, 1] && TripperFrame.distance(1_000) == [0, 10, 2])
        #expect(TripperFrame.distance(22_900) == [0, 0xE5, 2] && TripperFrame.distance(-5) == [0, 0, 1])
        #expect([10, 11, 20, 21, 45, 46, 70, 71, 95, 96].map(TripperDriver.emphasis) == [0x50, 0x40, 0x40, 0x30, 0x30, 0x20, 0x20, 0x10, 0x10, 0])
    }

    @Test func roundaboutsNeedTheNumberOfTheExit() {
        #expect(driver.icon(turn(.roundaboutClockwise, 100, exit: 1)) == 0x0B && driver.icon(turn(.roundaboutClockwise, 100, exit: 9)) == 0x13)
        #expect(driver.icon(turn(.roundaboutCounterClockwise, 100, exit: 2)) == 0x33)
        #expect(driver.display(turn(.roundaboutClockwise, 100, to: .left)) == nil && driver.display(turn(.roundaboutClockwise, 100, exit: 10)) == nil)
    }

    @Test func pairingWaitsForThePodsOwnYes() {
        var (handshake, first) = TripperHandshake.begin(paired: false, clock: clock)
        #expect(first == [TripperFrame.showPIN] && handshake.step == .needsPIN(wasWrong: false))
        #expect(handshake.enter("12345") == nil && handshake.enter("12a456") == nil && handshake.enter("½23456") == nil)
        #expect(TripperFrame.pin("१२३४५६") == TripperFrame.pin("123456"), "some keyboards type digits of their own")
        #expect(handshake.enter("123456").map { Array($0[0...6]) } == [0x20] + Array("123456".utf8))
        #expect(handshake.received([0x20, 0x01], clock: clock).isEmpty && handshake.step == .checkingPIN, "a damaged answer is no answer")
        #expect(handshake.received(TripperFrame.make([0x20, 0x00]), clock: clock) == [TripperFrame.showPIN])
        #expect(handshake.step == .needsPIN(wasWrong: true))
        _ = handshake.enter("654321")
        #expect(handshake.received(TripperFrame.make([0x20, 0x01]), clock: clock).count == 3 && handshake.step == .done)
        #expect(TripperHandshake.begin(paired: true, clock: clock).1.first == TripperFrame.resume)
    }
}

@Suite("Choosing a dashboard")
struct ClusterProfileTests {
    @Test func aStrangeClockIsBounded() {
        let odd = ClusterClock(hour24: -3, minute: 400, second: -1, day: 0, month: 99, year: -5)
        #expect(odd == ClusterClock(hour24: 0, minute: 59, second: 0, day: 1, month: 12, year: 0))
        for driver in [NtorqDriver(), ApacheDriver(), TripperDriver(), OpenHUDDriver(), SuzukiDriver(SuzukiModel(name: "SBM210000000")!)] as [any ClusterDriver] {
            #expect(!driver.keepalive(clock: odd, batteryBars: -4).isEmpty)
        }
    }

    @Test func onlyADashboardThatFitsIsWrittenTo() {
        #expect(ClusterProfile.suzuki.driver(name: "Smart Scale") == nil, "FFF0 is used by many gadgets")
        #expect(ClusterProfile.suzuki.driver(name: "SBM210000000") != nil)
        #expect(ClusterProfile.tripper.driver(name: "Thermometer") == nil && ClusterProfile.tripper.driver(name: "RE_DISP") != nil)
        #expect(ClusterProfile.likely(name: "TVS12345")?.id == .tvsNtorq && ClusterProfile.likely(name: "Headphones") == nil)
        #expect(ClusterProfile.likely(name: "OpenHUD")?.id == .openHUD && ClusterProfile.openHUD.driver(name: nil) != nil, "its service is its own")
        #expect(Set(ClusterProfile.all.map(\.id)) == Set(ClusterDriverID.allCases))
    }

    /// A dashboard added without a greeting would otherwise be sent the Tripper Pod's packets.
    @Test func onlyADashboardThatAnswersOnThePhoneIsPairedLikeAPod() throws {
        for profile in ClusterProfile.all where profile.id != .bajajOTC {
            let driver = try #require(profile.driver(names: ["SBM210000000", "RE_DISP", "MDL0100001", "BRUTALE 800"], tvsModel: .ntorq), "\(profile.name)")
            let opening = profile.opening(hasSession: driver.session(key: nil) != nil)
            #expect(opening != .undefined && (opening == .podCode) == (profile.id == .tripperPod), "\(profile.name)")
        }
        let unfinished = ClusterProfile(id: .mvAgusta, name: "Write only", isExperimental: true, service: "3719", write: "2345", notify: nil,
                                        minimumWriteLength: 20, answersOnPhone: false)
        #expect(unfinished.opening(hasSession: false) == .undefined)
    }

    /// Change this list only in the commit that records the rider's report; see docs/dashboard-validation.md. Bajaj Ride
    /// Connect is the dashboard the app was written on, which is why it alone is unmarked.
    @Test func onlyDashboardsARiderHasConfirmedGoUnmarked() {
        #expect(ClusterProfile.all.filter { !$0.isExperimental }.map(\.id) == [.bajajOTC])
    }

    @Test func theNameABikeWasPickedByCountsToo() {
        #expect(ClusterProfile.suzuki.driver(names: ["SBM210000000", "BLE Device"]) != nil && ClusterProfile.suzuki.driver(names: ["Smart Scale"]) == nil)
        #expect(ClusterProfile.tripper.driver(names: ["Tripper", "RE_DISP"]) != nil && !ClusterProfile.tripper.accepts(names: []))
        #expect(ClusterProfile.bajaj.accepts(names: []) && ClusterProfile.tvs.driver(names: ["TVS12345"], tvsModel: .ntorq) != nil)
        for names in [["TVS12345", "TVS iQube"], ["IQUBE", "TVS12345"]] { #expect(ClusterProfile.tvs.driver(names: names, tvsModel: .ntorq) == nil) }
    }
}
