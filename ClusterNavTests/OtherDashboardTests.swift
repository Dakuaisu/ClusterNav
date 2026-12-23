import CoreBluetooth
import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct OtherDashboardTests {
    private let link = ClusterLinkInfo(navigationWriteMode: .withResponse, statusWriteMode: nil, maximumWriteLength: 62)

    private func suzuki(_ h: RideHarness) throws -> (RecordingTransport, ClusterWritePump) {
        let driver = try #require(ClusterProfile.suzuki.driver(name: "SBM210000000")), transport = RecordingTransport()
        return (transport, h.model.bike.installValidatedLink(transport, info: link, driver: driver,
                                                             greeting: driver.greeting(firstTime: true, clock: ClusterClock(hour24: 9, minute: 0, second: 0))))
    }

    private func answerAll(_ pump: ClusterWritePump) { while pump.hasWriteInFlight { pump.didCompleteWrite(on: .navigation, success: true) } }

    @Test func aRideShowsItsTurnsOnASuzuki() throws {
        let h = RideHarness()
        let (transport, pump) = try suzuki(h)
        answerAll(pump)
        h.startRide()
        h.emit(metres: 300)
        answerAll(pump)
        let shown = try #require(transport.writes.last { $0[1] == 0x31 })
        #expect(shown[2] == 1 && Array(shown[4...8]) == Array("0300M".utf8) && transport.writes.allSatisfy { $0.count == 30 })
        #expect(DashboardIntentView.text(h.model.intent, .guidanceSubmitted) == "Dashboard: turnLeft (sent)")
        h.model.stopNavigation()
        answerAll(pump)
        #expect(transport.writes.last { $0[1] == 0x31 }?[24] == 0x30, "the arrow is taken away at the end")
    }

    @Test func parkedTestsUseTheBikesOwnMessagesAndBajajToolsAreRefused() throws {
        let h = RideHarness()
        let (transport, pump) = try suzuki(h)
        answerAll(pump)
        h.model.sendTestFrame(.turnRight, stepMetres: 250)
        answerAll(pump)
        #expect(transport.writes.last { $0[1] == 0x31 }?[2] == 4)
        let sent = transport.writes.count
        #expect(h.model.sendConsoleFrame(TbtFrame.start())?.contains("Bajaj") == true)
        h.model.sendRoundaboutProbe(rightGlyph: true, nibble: 3)
        answerAll(pump)
        #expect(transport.writes.count == sent)
        #expect(h.model.requestFreshClear() != nil)
        answerAll(pump)
        #expect(transport.writes.last?[24] == 0x30)
    }

    @Test func goingBackToABajajBringsItsFramesBack() throws {
        let h = RideHarness()
        let (_, pump) = try suzuki(h)
        answerAll(pump)
        let transport = RecordingTransport()
        let bajaj = h.attachBike(transport)
        answerAll(bajaj)
        #expect(transport.writes == [TbtFrame.stop()])
        h.startRide()
        h.emit(metres: 300)
        #expect(transport.writes.last?.count == TbtFrame.length)
    }

    @Test func bikesSavedBeforeThereWasAChoiceAreBajajOnes() {
        let defaults = UserDefaults(suiteName: UUID().uuidString)!
        defaults.set(UUID().uuidString, forKey: "rememberedBikeID")
        let h = RideHarness(defaults: defaults)
        #expect(h.model.bike.rememberedBikeID != nil && h.model.bike.profile == .bajaj)
        h.model.bike.select(DiscoveredBike(id: UUID(), name: "RE_DISP", rssi: -50))
        #expect(h.model.bike.profile == .tripper && RideHarness(defaults: defaults).model.bike.profile == .tripper)
        h.model.bike.forgetBike()
        #expect(h.model.bike.profile == .bajaj && RideHarness(defaults: defaults).model.bike.profile == .bajaj)
    }

    @Test func theBluetoothIdentifiersAreReal() {
        for profile in ClusterProfile.all {
            #expect(CBUUID(string: profile.service).uuidString == profile.service.uppercased(), "\(profile.name)")
            #expect(CBUUID(string: profile.write).uuidString == profile.write.uppercased())
        }
        #expect(CBUUID(string: "00005352-0000-1000-8000-00805F9B34FB") == CBUUID(string: ClusterProfile.tvs.write))
    }

    @Test func aReportLeavesTheSerialNumberOut() {
        #expect(DashboardReport.withoutSerial("SCS0A1234567") == "SCS0Axxxxxxx")
        #expect(DashboardReport.withoutSerial("RE_DISP") == "RE_DISP" && DashboardReport.withoutSerial("TVS12") == "TVS12")
        let text = DashboardReport(name: "SBM219876543", advertised: ["FEFB"], services: [.init(id: "FFF0", characteristics: [.init(id: "FFF1", properties: ["write"])])],
                                   longestWrite: 512, longestUnansweredWrite: 62).text
        #expect(text.contains("FFF1") && !text.contains("9876543"))
    }
}
