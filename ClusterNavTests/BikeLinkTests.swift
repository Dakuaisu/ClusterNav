import CoreBluetooth
import CoreTelephony
import Foundation
import Security
import Testing
@testable import ClusterNav
@testable import RideCore

/// The link to the bike from the first tap to the first arrow, with a made-up radio.
@MainActor
struct BikeLinkTests {
    // MARK: Connecting

    @Test func aBajajIsConnectedClearedAndReady() {
        let bike = FakeBike(name: "Pulsar"), h = LinkHarness([bike])
        h.pick(bike)
        h.open(bike, .bajaj)
        #expect(h.link.state.isReady && h.radio.connects == [bike.identifier])
        #expect(h.states.first == .connecting && h.states.contains(.discovering))
        #expect(bike.writes == [.init(bytes: TbtFrame.stop(), characteristic: ClusterGATT.navigation, acknowledged: true)])
        #expect(!h.coordinator.clearAcknowledged)
        bike.answer(h.link)
        #expect(h.coordinator.clearAcknowledged)
    }

    @Test func aLostLinkIsTriedAgainAndThenLeftStanding() {
        let (h, bike) = LinkHarness.ready("Pulsar")
        h.lose(bike)
        #expect(h.link.state == .reconnecting(attempt: 1) && h.radio.connects.count == 1)
        h.pass(.seconds(1))
        #expect(h.radio.connects.count == 2)
        h.pass(.seconds(60))
        #expect(h.link.state == .reconnecting(attempt: 1) && h.radio.connects.count == 2, "iOS keeps waiting for it")
    }

    @Test func aFirstConnectionIsGivenUpAfterAWhile() {
        let bike = FakeBike(name: "Pulsar"), h = LinkHarness([bike])
        h.pick(bike)
        h.pass(.seconds(15))
        #expect(h.link.state == .reconnecting(attempt: 1) && h.radio.cancels == [bike.identifier])
    }

    // MARK: A bike iOS no longer knows

    private func remembered(_ bike: FakeBike, known: Bool = false, state: CBManagerState = .poweredOn) -> LinkHarness {
        let first = LinkHarness([bike])
        first.pick(bike)
        return LinkHarness(known ? [bike] : [], defaults: first.defaults, state: state)
    }

    @Test func aForgottenBikeIsLookedForInTheAir() {
        let bike = FakeBike(name: "Pulsar"), h = remembered(bike)
        h.link.connectRemembered()
        #expect(h.link.state == .connecting && h.radio.isScanning && h.radio.connects.isEmpty)
        h.link.found(FakeBike(name: "Headphones"), advertised: nil, rssi: -40)
        #expect(h.link.discovered.isEmpty && h.radio.connects.isEmpty, "the rider didn't ask for a list")
        bike.name = nil
        h.link.found(bike, advertised: nil, rssi: -60)
        #expect(h.radio.connects == [bike.identifier] && !h.radio.isScanning, "found without a name too")
        h.open(bike, .bajaj)
        #expect(h.link.state.isReady)
    }

    @Test func aBikeThatIsNotThereIsSaidSoOnlyToARiderWhoAsked() {
        let bike = FakeBike(name: "Pulsar"), h = remembered(bike)
        h.link.connectRemembered()
        h.pass(.seconds(15))
        #expect(h.link.state == .failed(.connectTimeout) && !h.radio.isScanning)
        h.link.radioChanged()
        #expect(h.link.state == .connecting && h.radio.isScanning, "after a start or when Bluetooth comes on")
        h.pass(.seconds(15))
        #expect(h.link.state == .idle && !h.radio.isScanning)
        h.link.resumeIfGivenUp()
        #expect(h.radio.isScanning, "again when the rider opens the app")
        h.link.disconnect()
        #expect(h.link.state == .idle && !h.radio.isScanning)
        h.link.resumeIfGivenUp()
        #expect(!h.radio.isScanning, "not after Disconnect")
    }

    @Test func aBikeAnotherAppHoldsIsTakenOver() {
        let bike = FakeBike(name: "Pulsar"), h = remembered(bike)
        h.radio.elsewhere = [(ClusterGATT.service, bike)]
        h.link.connectRemembered()
        #expect(h.radio.connects == [bike.identifier] && !h.radio.isScanning)
    }

    @Test(arguments: [CBPeripheralState.connected.rawValue, CBPeripheralState.disconnected.rawValue])
    func aConnectionIOSGivesBackIsKept(_ state: Int) throws {
        let bike = FakeBike(name: "Pulsar"), h = remembered(bike, known: true, state: .unknown)
        bike.state = try #require(CBPeripheralState(rawValue: state))
        h.link.restored([FakeBike(name: "Other"), bike])
        #expect(bike.delegate === h.link && h.radio.connects.isEmpty, "iOS hasn't turned the radio on yet")
        h.radio.state = .poweredOn
        h.link.radioChanged()
        #expect(bike.serviceSearches == (bike.state == .connected ? 1 : 0) && h.radio.connects.count == (bike.state == .connected ? 0 : 1))
        h.open(bike, .bajaj)
        #expect(h.link.state.isReady)
    }

    @Test(arguments: [CBPeripheralState.connected.rawValue, CBPeripheralState.disconnected.rawValue])
    func aConnectionIOSGivesBackIsKeptWhenItIsInNoList(_ state: Int) throws {
        let bike = FakeBike(name: "Pulsar"), h = remembered(bike, state: .unknown)
        bike.state = try #require(CBPeripheralState(rawValue: state))
        h.link.restored([bike])
        h.radio.state = .poweredOn
        h.link.radioChanged()
        #expect(h.radio.scans == 0, "a connected bike doesn't advertise, so a scan would never find it")
        h.open(bike, .bajaj)
        #expect(h.link.state.isReady)
    }

    @Test func restorationReleasesOtherLinksOnlyOnceTheRadioIsOn() {
        let bike = FakeBike(name: "Pulsar"), other = FakeBike(name: "Other"), h = remembered(bike, state: .unknown)
        bike.state = .connected
        other.state = .connecting
        h.link.restored([other, bike])
        #expect(h.radio.cancels.isEmpty && h.states.isEmpty)
        h.radio.state = .poweredOn
        h.link.radioChanged()
        h.open(bike, .bajaj)
        h.lose(bike)
        #expect(h.radio.cancels == [other.identifier])
        #expect(h.states.map(\.isReady) == [false, true, false])
    }

    @Test func forgettingWhileBluetoothIsOffKeepsTheReasonAndReleasesTheBike() {
        let h = LinkHarness()
        weak var forgotten: FakeBike?
        do {
            let bike = FakeBike(name: "Pulsar")
            forgotten = bike
            bike.state = .connected
            h.radio.bikes = [bike]
            h.pick(bike)
            h.open(bike, .bajaj)
            bike.answerAll(h.link)
            h.radio.bikes = []
            h.radio.state = .poweredOff
            h.link.radioChanged()
            h.link.forgetBike()
        }
        #expect(h.link.state == .unavailable(.poweredOff))
        #expect(forgotten == nil)
    }

    // MARK: Scanning

    @Test func anotherBikeCanBeLookedForWhileTheOldOneIsAway() {
        let (h, bike) = LinkHarness.ready("Pulsar")
        let other = FakeBike(name: "Dominar")
        h.radio.bikes.append(other)
        h.lose(bike)
        h.pass(.seconds(2))
        h.link.scan()
        #expect(h.link.state == .scanning && h.radio.isScanning)
        h.pass(.seconds(10))
        #expect(h.link.state == .reconnecting(attempt: 1) && !h.radio.isScanning && h.radio.cancels.isEmpty, "still waiting for the first")
        h.link.scan()
        h.link.found(other, advertised: "Dominar", rssi: -50)
        h.pick(other)
        #expect(h.link.state == .connecting && !h.radio.isScanning && h.radio.cancels == [bike.identifier])
        #expect(h.radio.connects.last == other.identifier)
    }

    @Test(arguments: [false, true]) func theOldBikeIsLetGoBeforeAnUnknownOneIsLookedFor(_ isReady: Bool) {
        let old = FakeBike(name: "Pulsar"), other = FakeBike(name: "Dominar"), h = LinkHarness([old])
        h.pick(old)
        if isReady {
            h.open(old, .bajaj)
            old.answerAll(h.link)
        }
        h.pick(other)
        #expect(h.link.isSwitching == isReady && h.radio.isScanning != isReady)
        old.answerAll(h.link)
        #expect(h.radio.cancels == [old.identifier] && h.radio.isScanning && h.link.state == .connecting)
        h.link.connected(old.identifier)
        #expect(h.link.state == .connecting, "the old one no longer counts")
        h.link.found(other, advertised: "Dominar", rssi: -50)
        #expect(h.radio.connects.last == other.identifier && !h.radio.isScanning)
    }

    @Test func theOldBikeFailingDoesNotEndTheScanForAnother() {
        let bike = FakeBike(name: "Pulsar"), h = LinkHarness([bike])
        h.pick(bike)
        for _ in 0..<300 {
            h.link.failedToConnect(bike.identifier)
            h.pass(.seconds(5))
        }
        #expect(h.link.state == .reconnecting(attempt: 300))
        h.link.scan()
        h.link.failedToConnect(bike.identifier)
        #expect(h.link.state == .scanning && h.radio.isScanning)
        h.pass(.seconds(10))
        #expect(h.link.state == .idle && !h.radio.isScanning)
        let connects = h.radio.connects.count
        h.link.resumeIfGivenUp()
        #expect(h.radio.connects.count == connects + 1, "the rider picked no other")
    }

    @Test func theOldBikeComingBackEndsTheScan() {
        let (h, bike) = LinkHarness.ready("Pulsar")
        h.lose(bike)
        h.pass(.seconds(2))
        h.link.scan()
        h.open(bike, .bajaj)
        bike.answerAll(h.link)
        #expect(h.link.state.isReady && !h.radio.isScanning)
        h.pass(.seconds(12))
        #expect(h.link.state.isReady)
    }

    /// Its name says nothing, so a scan would list it as a bike of no particular kind.
    @Test func tappingTheConnectedBikeChangesNothing() {
        let bike = FakeBike(name: "Ninja"), h = LinkHarness([bike])
        h.pick(bike)
        h.open(bike, .kawasaki, with: KawasakiFrame.notify.map { ($0, .notify) })
        #expect(h.link.profile == .kawasaki)
        h.pick(bike)
        #expect(h.link.profile == .kawasaki && h.radio.connects.count == 1 && h.radio.cancels.isEmpty)
    }

    @Test func disconnectingStopsAScan() {
        let bike = FakeBike(name: "Pulsar"), h = remembered(bike, known: true)
        h.link.scan()
        h.link.disconnect()
        #expect(h.link.state == .idle && !h.radio.isScanning)
    }

    @Test func aScanAskedForBeforeTheRadioIsOnIsForgottenWhenItGoesOff() {
        let h = LinkHarness(state: .unknown)
        h.link.scan()
        h.radio.state = .poweredOff
        h.link.radioChanged()
        h.radio.state = .poweredOn
        h.link.radioChanged()
        #expect(h.radio.scans == 0 && h.link.state == .idle)
        let waiting = LinkHarness(state: .unknown)
        waiting.link.scan()
        waiting.radio.state = .poweredOn
        waiting.link.radioChanged()
        #expect(waiting.link.state == .scanning)
    }

    @Test func eachDeviceIsListedOnceUnderItsBestName() {
        let bike = FakeBike(name: nil), h = LinkHarness([bike])
        h.radio.elsewhere = [(ClusterGATT.service, bike), (HondaGATT.security, bike), (ClusterProfile.honda.service, bike)]
        h.link.scan()
        #expect(h.link.discovered.map(\.name) == [BikeConnection.unnamed])
        bike.name = "Pulsar"
        h.link.found(bike, advertised: "", rssi: -50)
        #expect(h.link.discovered.map(\.name) == ["Pulsar"], "an empty advertised name says nothing")
    }

    @Test func aStandInForANameIsNotKept() {
        let bike = FakeBike(name: nil), h = LinkHarness([bike])
        h.link.select(DiscoveredBike(id: bike.identifier, name: BikeConnection.unnamed, rssi: 0))
        #expect(h.link.rememberedBikeName == nil)
        h.open(bike, .bajaj)
        bike.name = "Pulsar"
        h.link.nameChanged(bike.identifier)
        #expect(h.link.rememberedBikeName == "Pulsar" && LinkHarness(defaults: h.defaults).link.rememberedBikeName == "Pulsar")
        h.defaults.set(BikeConnection.unnamed, forKey: "rememberedBikeName")
        #expect(LinkHarness(defaults: h.defaults).link.rememberedBikeName == nil, "kept by an earlier version")
    }

    // MARK: Forgetting and starting over

    @Test func aForgottenBikeKeepsItsNameUntilItsLastClearIsOut() {
        let (h, bike) = LinkHarness.ready("SBM210000000", .suzuki)
        h.link.forgetBike()
        #expect(h.link.state.isReady && h.link.rememberedBikeName == "SBM210000000" && h.link.profile == .suzuki)
        #expect(LinkHarness(defaults: h.defaults).link.rememberedBikeID == nil, "closing the app now doesn't bring it back")
        bike.answerAll(h.link)
        #expect(h.link.state == .idle && h.link.rememberedBikeID == nil && h.link.rememberedBikeName == nil && h.link.profile == .bajaj)
        #expect(h.coordinator.driver == nil && h.radio.cancels == [bike.identifier])
    }

    @Test func anotherTVSModelTakesTheOldArrowAwayInItsOwnPackets() {
        let (h, bike) = LinkHarness.ready("TVS123", .tvs, tvs: .ntorq)
        h.link.chooseTVSModel(.apache160)
        bike.answerAll(h.link)
        #expect(bike.writes.last?.bytes == NtorqDriver().clear.last && h.radio.cancels.count == 1)
        #expect(h.link.state == .connecting && !h.link.isSwitching && h.radio.connects.count == 1, "the end of the old link is reported first")
        h.link.disconnected(bike.identifier)
        h.pass(.seconds(1))
        #expect(h.link.state == .connecting && h.radio.connects.count == 2)
        h.open(bike, .tvs)
        bike.answerAll(h.link)
        #expect(bike.writes.contains { $0.bytes == ApacheDriver().clear[0] })
    }

    // MARK: Several services

    private func hondaServices(_ takes: CBCharacteristicProperties = .write) -> [CBMutableService] {
        [FakeBike.service(ClusterProfile.honda.service, [(HondaGATT.screen, takes.union(.notify)), (HondaGATT.buttons, .notify)]),
         FakeBike.service(HondaGATT.security, [(HondaGATT.securityControl, takes), (HondaGATT.securityAnswer, .read), (HondaGATT.securityStatus, .read)]),
         FakeBike.service(HondaGATT.assignment, [(HondaGATT.assign, takes.union(.notify))])]
    }

    private let hondaIDs = [ClusterProfile.honda.service, HondaGATT.security, HondaGATT.assignment]

    /// On a second connection iOS still has the lists of the first one, before the bike has sent them again.
    @Test func aHondaIsAskedOnlyOnceAllItsServicesAreRead() {
        let bike = FakeBike(name: "HONDA BTU"), h = LinkHarness([bike])
        h.pick(bike)
        bike.appear(to: h.link, hondaServices())
        for id in hondaIDs {
            #expect(bike.reads.isEmpty)
            bike.report(id, to: h.link)
        }
        #expect(bike.reads == [HondaGATT.securityStatus])
    }

    @Test func aHondaWithoutOneOfItsServicesIsLeftAlone() {
        let bike = FakeBike(name: "HONDA BTU"), h = LinkHarness([bike])
        h.pick(bike)
        bike.appear(to: h.link, Array(hondaServices().dropLast()))
        #expect(h.link.state == .failed(.serviceNotFound) && bike.writes.isEmpty && bike.reads.isEmpty)
    }

    private let shared = [UInt8](1...16)

    /// The bike's side of the first pairing.
    private func pair(_ h: LinkHarness, _ bike: FakeBike, _ takes: CBCharacteristicProperties) throws {
        h.pick(bike)
        bike.appear(to: h.link, hondaServices(takes))
        hondaIDs.forEach { bike.report($0, to: h.link) }
        bike.say([0], on: HondaGATT.securityStatus, to: h.link)
        let hello = try #require(bike.writes.last)
        #expect(hello.characteristic == HondaGATT.securityControl && hello.bytes.count == 129)
        bike.answerAll(h.link)
        let der: [UInt8] = [0x30, 0x81, 0x89, 0x02, 0x81, 0x81, 0x00] + hello.bytes[1...] + [0x02, 0x03, 0x01, 0x00, 0x01]
        let kind = [kSecAttrKeyType: kSecAttrKeyTypeRSA, kSecAttrKeyClass: kSecAttrKeyClassPublic] as CFDictionary
        let open = try #require(SecKeyCreateWithData(Data(der) as CFData, kind, nil))
        let block = [UInt8](repeating: 0, count: 110) + shared + HondaCrypto.crc(shared)
        let answer = try #require(SecKeyCreateEncryptedData(open, .rsaEncryptionRaw, Data(block) as CFData, nil) as Data?)
        bike.say([UInt8](answer), on: HondaGATT.securityAnswer, to: h.link)
        try agree(h, bike)
    }

    @Test func aHondasButtonReachesTheApp() throws {
        let bike = FakeBike(name: "HONDA BTU"), h = LinkHarness([bike])
        var presses: [HandlebarEvent] = []
        h.link.onButton = { presses.append($0) }
        try pair(h, bike, .write)
        #expect(h.link.state.isReady && presses.isEmpty)
        for byte in [0x04, 0x09, 0x05] as [UInt8] { bike.say([byte], on: HondaGATT.buttons, to: h.link) }
        #expect(presses == [HandlebarEvent(.select, .tap)] && h.link.state.isReady)
    }

    private func agree(_ h: LinkHarness, _ bike: FakeBike) throws {
        #expect(bike.writes.last?.bytes == HondaCrypto.proof(shared))
        bike.answerAll(h.link)
        bike.say([0, 0] + (try #require(HondaCrypto.aes(0, shared, [1, 9, 0, 0, 0]))), on: HondaGATT.securityAnswer, to: h.link)
        for id in [HondaGATT.assign, HondaGATT.buttons, HondaGATT.screen] { h.link.listening(bike.identifier, to: id, true) }
        for item in HondaSession.assignments {
            #expect(bike.writes.last?.bytes == item)
            bike.answerAll(h.link)
            bike.say(Array(item[0...2]) + [1], on: HondaGATT.assign, to: h.link)
        }
        bike.answerAll(h.link)
        h.pass(.milliseconds(300))
        #expect(bike.writes.last?.bytes == [0x0A, 0])
        bike.answerAll(h.link)
        bike.say([0x0A, 0, 1], on: HondaGATT.screen, to: h.link)
    }

    @Test(arguments: [CBCharacteristicProperties.write, .writeWithoutResponse, [.write, .writeWithoutResponse]].map(\.rawValue))
    func aHondaIsPairedWhicheverKindOfWriteItTakes(_ takes: UInt) throws {
        let bike = FakeBike(name: "HONDA BTU"), h = LinkHarness([bike])
        try pair(h, bike, CBCharacteristicProperties(rawValue: takes))
        #expect(h.link.state.isReady && bike.dropped.isEmpty)
    }

    /// The keychain may refuse, as it does in a test without a signature.
    @Test func aHondasKeyIsThereForTheNextConnection() throws {
        let bike = FakeBike(name: "HONDA BTU"), h = LinkHarness([bike])
        try pair(h, bike, .write)
        h.lose(bike)
        h.pass(.seconds(1))
        bike.appear(to: h.link, hondaServices())
        hondaIDs.forEach { bike.report($0, to: h.link) }
        bike.say([1], on: HondaGATT.securityStatus, to: h.link)
        try agree(h, bike)
        #expect(h.link.state.isReady)
        h.link.forgetBike()
        bike.answerAll(h.link)
        #expect(BikeKeys.load(bike.identifier) == nil)
    }

    @Test func aChannelThatCannotBeWrittenToEndsTheAttempt() {
        let bike = FakeBike(name: "HONDA BTU"), h = LinkHarness([bike])
        h.pick(bike)
        var services = hondaServices()
        services[1] = FakeBike.service(HondaGATT.security, [(HondaGATT.securityControl, .read), (HondaGATT.securityAnswer, .read), (HondaGATT.securityStatus, .read)])
        bike.appear(to: h.link, services)
        hondaIDs.forEach { bike.report($0, to: h.link) }
        bike.say([0], on: HondaGATT.securityStatus, to: h.link)
        #expect(h.link.state == .failed(.characteristicNotWritable(HondaGATT.securityControl)))
    }

    // MARK: Answers during and after the setup

    @Test func aSessionWriteWaitsForBluetoothCapacity() {
        let bike = FakeBike(name: "HONDA BTU"), h = LinkHarness([bike])
        h.pick(bike)
        bike.appear(to: h.link, hondaServices(.writeWithoutResponse))
        hondaIDs.forEach { bike.report($0, to: h.link) }
        bike.canSendWriteWithoutResponse = false
        bike.say([0], on: HondaGATT.securityStatus, to: h.link)
        #expect(bike.writes.isEmpty)
        bike.canSendWriteWithoutResponse = true
        h.link.readyToWrite(bike.identifier)
        #expect(bike.writes.count == 1 && bike.writes.first?.characteristic == HondaGATT.securityControl)
    }

    @Test func aKawasakisNoIsHeardAtOnce() {
        let bike = FakeBike(name: "KAWASAKI"), h = LinkHarness([bike])
        h.pick(bike)
        h.open(bike, .kawasaki, with: KawasakiFrame.notify.map { ($0, .notify) })
        KawasakiFrame.notify.forEach { h.link.listening(bike.identifier, to: $0, true) }
        for asked in [UInt8(0x03), 0x40, 0x1A] {
            h.pass(.milliseconds(100))
            #expect(bike.writes.last?.bytes.first == asked)
            bike.answerAll(h.link)
            bike.say([0x20, 0, 0, asked], on: KawasakiFrame.notify[0], to: h.link)
        }
        bike.say([0x1A] + [UInt8](repeating: 0, count: 11) + [0xF0, 0], on: KawasakiFrame.notify[0], to: h.link)
        guard case .failed(.refused) = h.link.state else { Issue.record("\(h.link.state)"); return }
        #expect(bike.writes.count == 3, "nothing more is asked")
    }

    @Test func aHeroThatStopsAnsweringIsConnectedAgain() {
        let bike = FakeBike(name: "MDL0100001"), h = LinkHarness([bike])
        h.pick(bike)
        h.open(bike, .hero, with: [(HeroSession.data, .notify), (HeroSession.credits, .write), (HeroSession.bikeCredits, .notify)])
        for id in [HeroSession.bikeCredits, HeroSession.data] { h.link.listening(bike.identifier, to: id, true) }
        #expect(!h.link.state.isReady, "it hasn't taken the first credits yet")
        bike.answerAll(h.link)
        #expect(h.link.state.isReady)
        bike.say([10, 65, 10], on: HeroSession.data, to: h.link)
        #expect(bike.writes.last?.characteristic == HeroSession.credits)
        h.pass(.milliseconds(2_900))
        #expect(h.link.state.isReady)
        h.pass(.milliseconds(200))
        #expect(h.link.state == .reconnecting(attempt: 1))
    }

    @Test func aBikeThatRefusesAPacketWhileItIsForgottenIsStillForgotten() {
        let bike = FakeBike(name: "MDL0100001"), h = LinkHarness([bike])
        h.pick(bike)
        h.open(bike, .hero, with: [(HeroSession.data, .notify), (HeroSession.credits, .write), (HeroSession.bikeCredits, .notify)])
        for id in [HeroSession.bikeCredits, HeroSession.data] { h.link.listening(bike.identifier, to: id, true) }
        bike.answerAll(h.link)
        bike.say([10, 65, 10], on: HeroSession.data, to: h.link)
        h.link.forgetBike()
        #expect(h.link.state.isReady, "its last clear is still on the way")
        h.link.wrote(bike.identifier, to: HeroSession.credits, error: "no")
        #expect(h.link.state == .idle && h.link.rememberedBikeID == nil && h.radio.cancels == [bike.identifier])
        h.link.scan()
        #expect(h.link.state == .scanning)
    }

    @Test func aSuzukiThatRefusedItsGreetingIsGreetedAsNewAgain() throws {
        let bike = FakeBike(name: "SBM210000000"), h = LinkHarness([bike])
        func greeting() -> [UInt8]? { bike.writes.last { $0.bytes[1] == 0x36 }?.bytes }
        h.pick(bike)
        h.open(bike, .suzuki)
        #expect(greeting()?[27] == UInt8(ascii: "F"))
        bike.answer(h.link, error: "no")
        for known in [false, true] {
            h.lose(bike)
            h.pass(.seconds(1))
            h.open(bike, .suzuki)
            #expect(greeting()?[27] == UInt8(ascii: known ? "R" : "F"))
            bike.answerAll(h.link)
        }
    }

    @Test func howLongTheBikeTakesIsMeasuredOnlyWhenItAnswers() {
        let bike = FakeBike(name: "Pulsar"), h = LinkHarness([bike])
        var measured = 0
        h.link.onWriteAnswered = { _ in measured += 1 }
        h.pick(bike)
        h.open(bike, .bajaj)
        bike.answer(h.link, error: "no")
        #expect(measured == 0)
        bike.answer(h.link)
        #expect(measured == 1)
    }

    // MARK: A Tripper Pod

    private func pod() throws -> (LinkHarness, FakeBike) {
        let bike = FakeBike(name: "RE_DISP"), h = LinkHarness([bike])
        h.pick(bike)
        #expect(h.link.state == .connecting && h.radio.connects.isEmpty, "the phone's own service comes first")
        try offerReplies(h)
        h.open(bike, .tripper)
        return (h, bike)
    }

    private func offerReplies(_ h: LinkHarness) throws {
        let replies = try #require(h.link.replies)
        replies.radioChanged(to: .poweredOn)
        replies.serviceAdded(true)
    }

    @Test func aPodIsPairedWithItsCodeOnePacketAtATime() throws {
        let (h, bike) = try pod()
        #expect(h.link.state == .needsCode(wasWrong: false))
        h.pass(.milliseconds(200))
        #expect(bike.writes.map(\.bytes) == [TripperFrame.showPIN])
        h.pass(.milliseconds(2_200))
        #expect(bike.writes.count == 1, "it hasn't confirmed that one yet")
        bike.answer(h.link)
        #expect(h.link.enterCode("123456"))
        h.pass(.milliseconds(200))
        #expect(h.link.state == .checkingCode && bike.writes.last?.bytes == TripperFrame.pin("123456"))
        bike.answer(h.link)
        h.link.replies?.received(TripperFrame.make([0x20, 0x01]))
        for _ in 0..<3 {
            let sent = bike.writes.count
            h.pass(.milliseconds(400))
            #expect(bike.writes.count == sent + 1 && !h.link.state.isReady)
            bike.answer(h.link)
        }
        h.pass(.milliseconds(400))
        #expect(h.link.state.isReady)
        // Next time it needs no code.
        h.lose(bike)
        h.pass(.seconds(1))
        h.open(bike, .tripper)
        h.pass(.milliseconds(200))
        #expect(bike.writes.last?.bytes == TripperFrame.resume)
    }

    @Test func aPodThatRefusesAPacketIsNotCalledPaired() throws {
        let (h, bike) = try pod()
        h.pass(.milliseconds(200))
        bike.answer(h.link, error: "no")
        #expect(h.link.state == .reconnecting(attempt: 1))
        h.pass(.seconds(1))
        h.open(bike, .tripper)
        h.pass(.milliseconds(200))
        #expect(bike.writes.last?.bytes == TripperFrame.showPIN)
        h.pass(.seconds(5))
        #expect(h.link.state == .reconnecting(attempt: 2), "nor one that stops answering")
    }

    @Test func aPodThatConnectsBeforeThePhoneIsReadyWaitsForIt() throws {
        let bike = FakeBike(name: "RE_DISP"), h = LinkHarness([bike])
        h.pick(bike)
        bike.state = .connected
        h.link.connected(bike.identifier)
        #expect(h.link.state == .connecting && bike.serviceSearches == 0)
        try offerReplies(h)
        #expect(h.link.state == .discovering && bike.serviceSearches == 1)
        h.open(bike, .tripper)
        #expect(h.link.state == .needsCode(wasWrong: false) && bike.serviceSearches == 1)
        waitPastTheFirstLimit(h, bike)
        #expect(h.link.state == .needsCode(wasWrong: false) && h.radio.cancels.isEmpty, "the first wait must not end the link")
    }

    /// iOS can bring the connection back before it says that Bluetooth is on for the phone's own service.
    @Test func aPodThatIOSGivesBackIsNotDroppedLater() throws {
        let bike = FakeBike(name: "RE_DISP"), h = remembered(bike, known: true, state: .unknown)
        h.link.restored([bike])
        h.radio.state = .poweredOn
        h.link.radioChanged()
        bike.state = .connected
        h.link.connected(bike.identifier)
        try offerReplies(h)
        h.open(bike, .tripper)
        #expect(h.link.state == .needsCode(wasWrong: false))
        waitPastTheFirstLimit(h, bike)
        #expect(h.link.state == .needsCode(wasWrong: false) && h.radio.cancels.isEmpty, "the first wait must not end the link")
    }

    /// Sixteen seconds in which the Pod answers every packet, as it does while its rider reads the code.
    private func waitPastTheFirstLimit(_ h: LinkHarness, _ bike: FakeBike) {
        for _ in 0..<40 {
            h.pass(.milliseconds(400))
            bike.answerAll(h.link)
        }
    }

    @Test func theReplyServiceIsOfferedAgainAfterItNeverCame() throws {
        let bike = FakeBike(name: "RE_DISP"), h = LinkHarness([bike])
        h.pick(bike)
        try #require(h.link.replies).radioChanged(to: .poweredOn)
        #expect(h.offers.count == 1)
        h.pass(.seconds(15))
        #expect(h.link.state == .reconnecting(attempt: 1))
        h.pass(.seconds(1))
        #expect(h.offers.count == 2)
        try #require(h.link.replies).serviceAdded(true)
        #expect(h.radio.connects == [bike.identifier])
    }

    @Test func aPhoneWithoutTheReplyServiceSaysSoAtOnce() throws {
        let bike = FakeBike(name: "RE_DISP"), h = LinkHarness([bike])
        h.pick(bike)
        try #require(h.link.replies).radioChanged(to: .unauthorized)
        #expect(h.link.state == .reconnecting(attempt: 1) && h.offers.count == 0)
    }

    @Test func aNewCodeIsAskedForOnlyAfterThePodIsCleared() throws {
        let (h, bike) = try pod()
        h.defaults.set([bike.identifier.uuidString], forKey: "bikesThatKnowThisPhone")
        h.lose(bike)
        h.pass(.seconds(1))
        h.open(bike, .tripper)
        for _ in 0..<5 { h.pass(.milliseconds(400)); bike.answerAll(h.link) }
        #expect(h.link.state.isReady)
        h.link.pairAgain()
        #expect(bike.writes.last?.bytes == TripperDriver().clear[0] && h.link.state.isReady)
        bike.answerAll(h.link)
        h.pass(.seconds(1))
        h.open(bike, .tripper)
        #expect(h.link.state == .needsCode(wasWrong: false))
        h.link.forgetBike()
        #expect(h.link.replies == nil)
    }

    // MARK: A display the rider built

    private static let hello: [UInt8] = [0x81, 1, 0, 3, 1, 0, 1, 0]

    @Test func aHomeBuiltDisplayIsReadyOnceItHasSaidHello() {
        let bike = FakeBike(name: "OpenHUD"), h = LinkHarness([bike])
        h.pick(bike)
        h.open(bike, .openHUD)
        #expect(bike.listens.contains(OpenHUD.events) && bike.reads.contains(OpenHUD.events) && !h.link.state.isReady && bike.writes.isEmpty)
        bike.say(Self.hello, on: OpenHUD.events, to: h.link)
        #expect(h.link.state.isReady && bike.writes.first?.bytes == [0x04, 0x00])
        bike.answerAll(h.link)
        h.pass(.seconds(3))
        bike.answerAll(h.link)
        #expect(bike.writes.count > 1 && Array(bike.writes[1].bytes.prefix(2)) == [0x03, 0x01], "then its heartbeat")
    }

    @Test func aPressOnTheDisplayReachesTheApp() {
        let bike = FakeBike(name: "OpenHUD"), h = LinkHarness([bike])
        var presses: [HandlebarEvent] = []
        h.link.onButton = { presses.append($0) }
        h.pick(bike)
        h.open(bike, .openHUD)
        bike.say([0x82, 1, 2], on: OpenHUD.events, to: h.link)
        #expect(presses.isEmpty)
        bike.say(Self.hello, on: OpenHUD.events, to: h.link)
        bike.say([0x82, 1, 2], on: OpenHUD.events, to: h.link)
        #expect(presses == [HandlebarEvent(.select, .press(.long))] && h.link.state.isReady)
    }

    @Test func aDisplayOfAnotherVersionIsLeftAlone() {
        let bike = FakeBike(name: "OpenHUD"), h = LinkHarness([bike])
        h.pick(bike)
        h.open(bike, .openHUD)
        bike.say([0x81, 2, 0, 3, 1, 0, 1, 0], on: OpenHUD.events, to: h.link)
        #expect(h.link.state == .failed(.refused(OpenHUDSession.wrongVersion)) && bike.writes.isEmpty)
    }

    @Test func aDisplayThatSaysNothingIsGivenUpAfterFiveSeconds() {
        let bike = FakeBike(name: "OpenHUD"), h = LinkHarness([bike])
        h.pick(bike)
        h.open(bike, .openHUD)
        h.pass(.milliseconds(4_800))
        #expect(!h.link.state.isReady && h.link.state != .failed(.refused(OpenHUDSession.silent)))
        h.pass(.milliseconds(400))
        #expect(h.link.state == .failed(.refused(OpenHUDSession.silent)) && bike.writes.isEmpty)
    }

    // MARK: The console

    @Test func explorationWaitsForBothServicesWithTheSameUUID() {
        let (h, bike) = LinkHarness.ready("Pulsar")
        h.link.exploreGatt()
        bike.services = [FakeBike.service("180A", []), FakeBike.service("180A", [])]
        h.link.servicesFound(bike.identifier, failed: false)
        bike.report("180A", to: h.link)
        bike.report("180A", to: h.link)
        #expect(h.console.isEmpty)
        bike.report("180A", to: h.link, instance: 1)
        #expect(h.console.count == 1)
    }

    @Test func theServicesAreReadOnceAndReportedOnce() {
        let (h, bike) = LinkHarness.ready("Pulsar")
        func explored() -> [Int] { h.console.compactMap { if case .explored(let services) = $0 { services.count } else { nil } } }
        let before = bike.serviceSearches
        h.link.exploreGatt()
        h.link.exploreGatt()
        #expect(bike.serviceSearches == before + 1)
        bike.services = [bike.services![0], FakeBike.service("180A", [])]
        h.link.servicesFound(bike.identifier, failed: false)
        bike.report("180A", to: h.link)
        bike.report("180A", to: h.link)
        #expect(explored().isEmpty)
        bike.report(ClusterGATT.service, to: h.link)
        #expect(explored() == [2])
        h.link.exploreGatt()
        h.link.servicesFound(bike.identifier, failed: true)
        #expect(explored() == [2, 0], "a failure ends it too")
        h.link.exploreGatt()
        #expect(bike.serviceSearches == before + 3)
    }

    @Test func aConsoleWriteWithoutAnAnswerNamesItsChannel() {
        let bike = FakeBike(name: "Pulsar"), h = LinkHarness([bike]), channel = PhonePackets.missedCallCharacteristic
        h.pick(bike)
        h.open(bike, .bajaj, with: [(channel, .write)])
        bike.answerAll(h.link)
        #expect(h.link.rawWrite([1], to: channel, withResponse: true) == nil && h.console.isEmpty)
        h.pass(.seconds(3))
        guard case .wrote(channel, _?)? = h.console.last else { Issue.record("\(h.console)"); return }
        #expect(h.link.state == .reconnecting(attempt: 1))
    }

    @Test func theConsolesChannelsAreThereFromTheStart() {
        let (_, bike) = LinkHarness.ready("Pulsar")
        let asked = bike.characteristicsAsked[ClusterGATT.service] ?? []
        #expect([PhonePackets.missedCallCharacteristic, PhonePackets.alertCharacteristic].allSatisfy(asked.contains))
    }

    // MARK: What the rest of the app is told

    @Test func aReadyLinkHasItsClearOnTheWay() {
        let bike = FakeBike(name: "Pulsar"), h = LinkHarness([bike])
        var seen: DashboardDelivery?
        h.link.onStateChange = { [coordinator = h.coordinator] in if $0.isReady { seen = coordinator.delivery } }
        h.pick(bike)
        h.open(bike, .bajaj)
        #expect(seen == .clearPending)
    }

    @Test func aColourScreenIsNeverSentBlinkingTurns() {
        let bike = FakeBike(name: "NS400Z"), first = LinkHarness([bike])
        first.pick(bike)
        #expect(!first.coordinator.blinksCloseTurns && !LinkHarness(defaults: first.defaults).coordinator.blinksCloseTurns)
        first.link.forgetBike()
        #expect(first.coordinator.blinksCloseTurns)
    }

    private func model(_ radio: FakeRadio, _ timers: ManualRideTimers, connectivity: FakeConnectivity = FakeConnectivity(), networkBars: Int = 4) -> AppModel {
        let configuration = AppConfiguration(navigationProvider: .apple, googleAPIKey: nil, liveNavigationAuthorized: false, provenStatusProfile: .legacy55)
        return AppModel(configuration: configuration, defaults: UserDefaults(suiteName: "BikeLink-\(UUID())")!, provider: SpyProvider(),
                        dependencies: .virtual(timers, connectivity: connectivity, networkBars: networkBars, radio: radio))
    }

    /// Without a phone status it draws no arrows.
    @Test func aPulsarN160GetsThePhoneStatusThoughItHasAPlaylist() {
        let bike = FakeBike(name: "PULSAR0000"), model = model(FakeRadio([bike]), ManualRideTimers(clock: ManualClock()))
        model.bike.select(DiscoveredBike(id: bike.identifier, name: "PULSAR0000", rssi: -50))
        bike.appear(to: model.bike, [FakeBike.service(ClusterGATT.service, [
            (ClusterGATT.navigation, .write), (ClusterGATT.generalStatus, .write), ("0510676E-6972-6565-6E69-676E4543544F", .write)])])
        bike.report(ClusterGATT.service, to: model.bike)
        bike.answerAll(model.bike)
        #expect(model.bike.state.isReady && !model.bike.hasColourScreen && model.statusProfile == .legacy55)
        #expect(bike.writes.contains { $0.characteristic == ClusterGATT.generalStatus })
    }

    @Test func theSignalBarsAreThoseOfTheNetwork() {
        let connectivity = FakeConnectivity(), model = model(FakeRadio(), ManualRideTimers(clock: ManualClock()), connectivity: connectivity, networkBars: 2)
        #expect(model.currentPhoneStatus().signal == 2)
        connectivity.set(false)
        #expect(model.currentPhoneStatus().signal == 0)
        let bars = [nil, CTRadioAccessTechnologyEdge, CTRadioAccessTechnologyHSDPA, CTRadioAccessTechnologyLTE, CTRadioAccessTechnologyNR].map(MobileNetwork.bars)
        #expect(bars == [0, 1, 2, 4, 4])
    }

    /// The dashboard is told every second, and iOS needn't be asked as often.
    @Test func theNetworkIsAskedOnlyEveryFewSeconds() {
        var time = ContinuousClock.now, asked = 0
        let network = MobileNetwork(now: { time }, technology: {
            asked += 1
            return CTRadioAccessTechnologyLTE
        })
        #expect(network.bars() == 4 && network.bars() == 4 && asked == 1)
        time += .milliseconds(2_900)
        #expect(network.bars() == 4 && asked == 1)
        time += .milliseconds(100)
        #expect(network.bars() == 4 && asked == 2)
    }

    @Test func aCancelledShortcutStopsWaitingForTheBike() async {
        let bike = FakeBike(name: "PULSAR0000"), radio = FakeRadio([bike]), timers = ManualRideTimers(clock: ManualClock())
        let model = model(radio, timers)
        model.bike.select(DiscoveredBike(id: bike.identifier, name: "PULSAR0000", rssi: -50))
        model.bike.disconnect()
        let task = Task { @MainActor in
            var waits = 0
            _ = await model.connectBikeByVoice {
                waits += 1
                withUnsafeCurrentTask { $0?.cancel() }
            }
            return waits
        }
        #expect(await task.value == 1)
    }

    @Test func aShortcutConnectsTheBikeThatWasChosenBefore() async {
        let bike = FakeBike(name: "PULSAR0000"), radio = FakeRadio([bike]), timers = ManualRideTimers(clock: ManualClock()), model = model(radio, timers)
        #expect(await model.connectBikeByVoice { Issue.record("nothing to wait for") } == "Choose your bike on the Bike tab first.")
        model.bike.select(DiscoveredBike(id: bike.identifier, name: "PULSAR0000", rssi: -50))
        model.bike.disconnect()
        let before = radio.connects.count
        #expect(await model.connectBikeByVoice { timers.advance(by: .seconds(1)) } == "I can't reach your bike yet. Is the ignition on?")
        #expect(radio.connects.count > before)
        var waits = 0
        let answer = await model.connectBikeByVoice {
            waits += 1
            guard waits == 2 else { return timers.advance(by: .seconds(1)) }
            bike.appear(to: model.bike, [FakeBike.service(ClusterGATT.service, [(ClusterGATT.navigation, .write), (ClusterGATT.generalStatus, .write)])])
            bike.report(ClusterGATT.service, to: model.bike)
        }
        #expect(answer == "Your bike is connected." && waits == 2)
        radio.state = .poweredOff
        model.bike.radioChanged()
        #expect(await model.connectBikeByVoice {} == "Turn Bluetooth on and allow it for ClusterNav first.")
    }

    /// Only its channels tell, so the phone's battery mustn't go out before those were looked at.
    @Test func aColourBajajWithAPlainNameGetsNoPhoneStatus() {
        let bike = FakeBike(name: "PULSAR0000"), radio = FakeRadio([bike])
        let timers = ManualRideTimers(clock: ManualClock())
        let configuration = AppConfiguration(navigationProvider: .apple, googleAPIKey: nil, liveNavigationAuthorized: false, provenStatusProfile: .legacy55)
        let model = AppModel(configuration: configuration, defaults: UserDefaults(suiteName: "BikeLink-\(UUID())")!, provider: SpyProvider(),
                             dependencies: .virtual(timers, radio: radio))
        model.bike.select(DiscoveredBike(id: bike.identifier, name: "PULSAR0000", rssi: -50))
        #expect(model.statusProfile == .legacy55)
        bike.appear(to: model.bike, [FakeBike.service(ClusterGATT.service, [
            (ClusterGATT.navigation, .write), (ClusterGATT.generalStatus, .write), ("0910676E-6972-6565-6E69-676E4543544F", .write)])])
        bike.report(ClusterGATT.service, to: model.bike)
        bike.answerAll(model.bike)
        #expect(model.bike.state.isReady && model.bike.hasColourScreen && model.statusProfile == nil)
        #expect(bike.writes.allSatisfy { $0.characteristic == ClusterGATT.navigation })
    }
}
