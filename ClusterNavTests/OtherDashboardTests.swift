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

    @Test func aBikeKeepsTheNameItWasPickedBy() {
        let h = RideHarness()
        h.model.bike.select(DiscoveredBike(id: UUID(), name: "SBM210000000", rssi: -50))
        #expect([h, RideHarness(defaults: h.defaults)].allSatisfy { $0.model.bike.rememberedBikeName == "SBM210000000" })
        h.model.bike.forgetBike()
        #expect([h, RideHarness(defaults: h.defaults)].allSatisfy { $0.model.bike.rememberedBikeName == nil })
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

    @Test func colourBajajsAreToldApart() {
        let favourites = CBUUID(string: "0910676E-6972-6565-6E69-676E4543544F"), music = CBUUID(string: "0610676E-6972-6565-6E69-676E4543544F")
        #expect(BikeConnection.hasColourScreen(name: "Pulsar", characteristics: [favourites]) && BikeConnection.hasColourScreen(name: "NS400Z", characteristics: []))
        let playlist = CBUUID(string: "0510676E-6972-6565-6E69-676E4543544F")
        #expect(!BikeConnection.hasColourScreen(name: "PULSAR0000", characteristics: [playlist, music]), "a Pulsar N160")
        #expect(!BikeConnection.hasColourScreen(name: "DOMINAR0000", characteristics: [music]) && !BikeConnection.hasColourScreen(name: nil, characteristics: []))
    }

    private func model(_ defaults: UserDefaults) -> AppModel {
        AppModel(configuration: AppConfiguration(navigationProvider: .apple, googleAPIKey: nil, liveNavigationAuthorized: false,
                                                 provenStatusProfile: .legacy55),
                 defaults: defaults, provider: SpyProvider(), dependencies: .test())
    }

    /// The sizes of the first packets a newly connected dashboard gets.
    private func connect(_ model: AppModel, _ name: String) throws -> [Int] {
        model.bike.select(DiscoveredBike(id: UUID(), name: name, rssi: -50))
        let transport = RecordingTransport()
        let info = ClusterLinkInfo(navigationWriteMode: .withResponse, statusWriteMode: .withResponse, maximumWriteLength: 244)
        let pump = model.bike.installValidatedLink(transport, info: info, driver: model.bike.profile.driver(name: name))
        for channel in [ClusterChannel.navigation, .status, .navigation] { pump.didCompleteWrite(on: channel, success: true) }
        return transport.writes.map(\.count)
    }

    @Test func onlyOneColourBajajsGetThePhonesBatteryByThemselves() throws {
        let defaults = try #require(UserDefaults(suiteName: UUID().uuidString))
        #expect(try connect(model(defaults), "PULSAR0000").contains(55))
        #expect(model(defaults).statusProfile == .legacy55)
        #expect(try connect(model(defaults), "NS400Z").allSatisfy { $0 == TbtFrame.length })
        #expect(model(defaults).statusProfile == nil, "remembered before it connects again")
        let suzuki = model(defaults)
        #expect(try connect(suzuki, "SBM210000000").allSatisfy { $0 == 30 } && suzuki.statusProfile == nil)
    }

    @Test func whatTheRiderChoseForTheBatteryIsKept() throws {
        let defaults = try #require(UserDefaults(suiteName: UUID().uuidString))
        let first = model(defaults)
        first.setStatusProfile(nil)
        #expect(first.statusProfile == nil && model(defaults).statusProfile == nil, "off stays off")
        #expect(try connect(model(defaults), "PULSAR0000").allSatisfy { $0 == TbtFrame.length })
        model(defaults).setStatusProfile(.v2_89)
        #expect(try connect(model(defaults), "NS400Z").contains(89))
    }

    @Test func anMVAgustaIsToldOfTheRideOnceAndNotWhereItGoes() throws {
        let h = RideHarness(), transport = RecordingTransport()
        let driver = try #require(ClusterProfile.mvAgusta.driver(name: "BRUTALE"))
        let info = ClusterLinkInfo(navigationWriteMode: .withResponse, statusWriteMode: nil, maximumWriteLength: 180)
        let pump = h.model.bike.installValidatedLink(transport, info: info, driver: driver)
        answerAll(pump)
        h.startRide()
        for metres in [300, 280, 260] { h.emit(metres: metres); answerAll(pump) }
        let sent = transport.writes.map { String(decoding: $0, as: UTF8.self) }
        #expect(sent.filter { $0.hasPrefix("\rDEST") } == ["\rDEST\u{1E}\u{1E}0.000000\u{1E}0.000000\r"])
        #expect(sent.filter { $0.hasPrefix("\rNAVI\u{1E}turn-left") }.count >= 3)
    }

    @Test func aRideShowsItsTurnsOnAHomeBuiltDisplay() throws {
        let h = RideHarness(), transport = RecordingTransport()
        let driver = try #require(ClusterProfile.openHUD.driver(name: "OpenHUD"))
        let pump = h.model.bike.installValidatedLink(transport, info: link, driver: driver)
        answerAll(pump)
        h.startRide()
        h.emit(metres: 300)
        answerAll(pump)
        let shown = try #require(transport.writes.last { $0[0] == 1 })
        #expect(shown.count == 20 && shown[2] == 1 && shown[3] == 2 && Array(shown[5...7]) == [0x2C, 0x01, 0x00], "a left turn in 300 metres")
        #expect(shown[15] == 0 && shown[16] == 0, "no bend, no camera, and no limit that the app doesn't know")
        h.model.stopNavigation()
        answerAll(pump)
        #expect(transport.writes.last { $0[0] != 3 }?.first == 4)
        #expect(transport.writes.map { $0[1] } == (0..<transport.writes.count).map { UInt8(truncatingIfNeeded: $0) }, "numbered without gaps")
    }

    @Test func aHomeBuiltDisplayIsNotCalledSomeoneElsesWork() {
        let own = BikeView.experimentalNote(for: .openHUD), others = BikeView.experimentalNote(for: .suzuki)
        #expect(own.contains("nobody has run it on a board") && !own.contains("what others have published"))
        #expect(others.contains("what others have published") && others.contains("Check this bike"))
    }

    @Test func aBikesKeyIsForgottenWithIt() {
        let bike = UUID()
        BikeKeys.save([1, 2, 3], for: bike)
        let first = BikeKeys.load(bike)
        BikeKeys.save([4, 5], for: bike)
        let second = BikeKeys.load(bike)
        BikeKeys.delete(bike)
        #expect(BikeKeys.load(bike) == nil && (first == nil && second == nil || first == [1, 2, 3] && second == [4, 5]))
    }

    @Test func aPodsReplyServiceCanBeOfferedAgainAfterAFailure() {
        var adds = 0, results: [Bool] = []
        let replies = PodReplies(addService: { adds += 1 }, received: { _ in })
        replies.start { results.append($0) }
        #expect(adds == 0, "waits for the radio")
        for state in [CBManagerState.unknown, .resetting] { replies.radioChanged(to: state) }
        #expect(results.isEmpty, "it is only starting")
        replies.radioChanged(to: .poweredOn)
        replies.serviceAdded(false)
        #expect(adds == 1 && results == [false] && !replies.isReady)
        replies.start { results.append($0) }
        replies.start { results.append($0) }
        #expect(adds == 2, "one request at a time")
        replies.serviceAdded(true)
        #expect(results == [false, true] && replies.isReady)
        replies.start { results.append($0) }
        #expect(results == [false, true, true] && adds == 2, "already there")
        replies.radioChanged(to: .poweredOff)
        #expect(!replies.isReady && adds == 2)
        replies.radioChanged(to: .poweredOn)
        replies.serviceAdded(true)
        #expect(adds == 3 && replies.isReady && results.count == 3)
        replies.stop()
        #expect(!replies.isReady)
    }

    @Test(arguments: [CBManagerState.poweredOff, .unauthorized, .unsupported])
    func aPhoneThatCannotOfferTheReplyServiceSaysSoAtOnce(_ state: CBManagerState) {
        var results: [Bool] = []
        let replies = PodReplies(addService: { Issue.record("offered") }, received: { _ in })
        replies.start { results.append($0) }
        replies.radioChanged(to: state)
        #expect(results == [false])
        replies.start { results.append($0) }
        #expect(results == [false, false])
    }

    @Test func forgettingABikeRemovesWhatWasLearnedAboutIt() throws {
        let h = RideHarness(), id = UUID()
        let report = BikeCapabilityReport(appVersion: "1", calibration: BikeCapabilityReport.calibration, date: Date())
        try RecordFile<[String: BikeCapabilityReport]>(directory: h.storage, name: "bike-reports.json", schemaVersion: 1, maxBytes: 64 * 1_024)
            .save([id.uuidString: report])
        let again = RideHarness(storage: h.storage, defaults: h.defaults)
        again.model.bike.select(DiscoveredBike(id: id, name: "Pulsar", rssi: -50))
        #expect(again.model.setup.savedReport(for: id) != nil)
        again.model.forgetBike()
        #expect(again.model.setup.savedReport(for: id) == nil && again.model.bike.rememberedBikeID == nil)
        #expect(RideHarness(storage: h.storage, defaults: h.defaults).model.setup.savedReport(for: id) == nil)
    }
}
