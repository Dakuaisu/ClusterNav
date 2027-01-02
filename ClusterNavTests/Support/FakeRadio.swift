import CoreBluetooth
import Foundation
import RideCore
@testable import ClusterNav

/// A bike as Bluetooth shows it. Tests say what it answers, and when.
@MainActor
final class FakeBike: @MainActor BikePeripheral {
    struct Write: Equatable {
        let bytes: [UInt8]
        let characteristic: String
        let acknowledged: Bool
    }

    let identifier = UUID()
    var name: String?
    var state = CBPeripheralState.disconnected
    var services: [CBService]?
    weak var delegate: (any CBPeripheralDelegate)?
    var canSendWriteWithoutResponse = true
    var longestWrite = 244
    private(set) var writes: [Write] = []
    /// Of a kind the characteristic doesn't take. iOS says nothing about these.
    private(set) var dropped: [Write] = []
    var unanswered: [Write] = []
    private(set) var reads: [String] = []
    private(set) var listens: [String] = []
    private(set) var serviceSearches = 0
    private(set) var characteristicsAsked: [String: [String]] = [:]

    init(name: String?) { self.name = name }

    func maximumWriteValueLength(for type: CBCharacteristicWriteType) -> Int { longestWrite }
    func discoverServices(_ services: [CBUUID]?) { serviceSearches += 1 }
    func discoverCharacteristics(_ characteristics: [CBUUID]?, for service: CBService) {
        characteristicsAsked[service.uuid.uuidString] = (characteristics ?? []).map(\.uuidString)
    }
    func setNotifyValue(_ enabled: Bool, for characteristic: CBCharacteristic) { listens.append(characteristic.uuid.uuidString) }
    func readValue(for characteristic: CBCharacteristic) { reads.append(characteristic.uuid.uuidString) }
    func writeValue(_ data: Data, for characteristic: CBCharacteristic, type: CBCharacteristicWriteType) {
        let write = Write(bytes: [UInt8](data), characteristic: characteristic.uuid.uuidString, acknowledged: type == .withResponse)
        guard characteristic.properties.contains(write.acknowledged ? .write : .writeWithoutResponse) else { return dropped.append(write) }
        writes.append(write)
        if write.acknowledged { unanswered.append(write) }
    }

    /// Answers the connection and offers these services.
    func appear(to link: BikeConnection, _ services: [CBMutableService]) {
        state = .connected
        link.connected(identifier)
        self.services = services
        link.servicesFound(identifier, failed: false)
    }

    func report(_ service: String, to link: BikeConnection, failed: Bool = false, instance: Int = 0) {
        guard let found = services?.filter({ $0.uuid == CBUUID(string: service) }).dropFirst(instance).first else { return }
        link.characteristicsFound(identifier, in: ObjectIdentifier(found), failed: failed)
    }

    /// Answers the oldest write that is waiting for it.
    func answer(_ link: BikeConnection, error: String? = nil) {
        guard !unanswered.isEmpty else { return }
        link.wrote(identifier, to: unanswered.removeFirst().characteristic, error: error)
    }

    func answerAll(_ link: BikeConnection) { while !unanswered.isEmpty { answer(link) } }

    func say(_ bytes: [UInt8], on characteristic: String, to link: BikeConnection) {
        link.received(identifier, bytes, from: characteristic, error: nil)
    }

    static func service(_ id: String, _ characteristics: [(id: String, properties: CBCharacteristicProperties)]?) -> CBMutableService {
        let service = CBMutableService(type: CBUUID(string: id), primary: true)
        service.characteristics = characteristics?.map {
            CBMutableCharacteristic(type: CBUUID(string: $0.id), properties: $0.properties, value: nil, permissions: [.readable, .writeable])
        }
        return service
    }
}

@MainActor
final class FakeRadio: @MainActor BikeCentral {
    var state = CBManagerState.poweredOn
    private(set) var isScanning = false
    private(set) var scans = 0
    private(set) var connects: [UUID] = []
    private(set) var cancels: [UUID] = []
    /// What iOS still remembers.
    var bikes: [FakeBike]
    /// Held by another app.
    var elsewhere: [(service: String, bike: FakeBike)] = []

    init(_ bikes: [FakeBike] = []) { self.bikes = bikes }

    func known(_ id: UUID) -> (any BikePeripheral)? { state == .poweredOn ? bikes.first { $0.identifier == id } : nil }
    func connected(offering service: CBUUID) -> [any BikePeripheral] { elsewhere.filter { CBUUID(string: $0.service) == service }.map(\.bike) }
    func scanForAnything() { (isScanning, scans) = (true, scans + 1) }
    func stopScan() { isScanning = false }
    func connect(_ peripheral: any BikePeripheral) { connects.append(peripheral.identifier) }
    func cancelConnection(_ peripheral: any BikePeripheral) {
        cancels.append(peripheral.identifier)
        let bike = bikes.first { $0.identifier == peripheral.identifier }
        bike?.state = .disconnected
        bike?.unanswered = []
    }
}

/// The production link with a made-up radio, on virtual time.
@MainActor
final class LinkHarness {
    let timers = ManualRideTimers(clock: ManualClock(wallNow: Date(timeIntervalSince1970: 1_800_000_000)))
    let defaults: UserDefaults
    let coordinator: SessionCoordinator
    let radio: FakeRadio
    let link: BikeConnection
    private(set) var states: [BikeLinkState] = []
    private(set) var console: [ConsoleLinkEvent] = []
    @MainActor final class Offers { var count = 0 }
    /// How often the phone was asked to offer the Pod's reply service.
    let offers = Offers()

    init(_ bikes: [FakeBike] = [], defaults: UserDefaults? = nil, state: CBManagerState = .poweredOn) {
        self.defaults = defaults ?? UserDefaults(suiteName: "LinkHarness-\(UUID())")!
        coordinator = SessionCoordinator(clock: timers.clock)
        radio = FakeRadio(bikes)
        radio.state = state
        link = BikeConnection(coordinator: coordinator, clock: timers.clock, timers: timers, defaults: self.defaults, radio: radio,
                              offerReplies: { [offers] in offers.count += 1 })
        link.onStateChange = { [weak self] in self?.states.append($0) }
        link.onConsoleEvent = { [weak self] in self?.console.append($0) }
    }

    func pass(_ duration: Duration) {
        var left = duration
        while left > .zero {
            let step = min(left, .milliseconds(100))
            timers.advance(by: step)
            coordinator.tick()
            left = left - step
        }
    }

    func pick(_ bike: FakeBike) { link.select(DiscoveredBike(id: bike.identifier, name: bike.name ?? "", rssi: -50)) }

    /// Up to the first packet the app has for it.
    func open(_ bike: FakeBike, _ profile: ClusterProfile, takes: CBCharacteristicProperties = .write,
              with more: [(id: String, properties: CBCharacteristicProperties)] = []) {
        let channels = [(id: profile.write, properties: takes)] + [profile.notify].compactMap { $0 }.map { (id: $0, properties: .notify) } + more
        bike.appear(to: link, [FakeBike.service(profile.service, channels)])
        bike.report(profile.service, to: link)
        if let notify = profile.notify { link.listening(bike.identifier, to: notify, true) }
    }

    func lose(_ bike: FakeBike) {
        (bike.state, bike.unanswered) = (.disconnected, [])
        link.disconnected(bike.identifier)
    }

    /// Connected, cleared and ready.
    static func ready(_ name: String, _ profile: ClusterProfile = .bajaj, tvs: TVSModel? = nil) -> (LinkHarness, FakeBike) {
        let bike = FakeBike(name: name), h = LinkHarness([bike])
        h.pick(bike)
        if let tvs { h.link.chooseTVSModel(tvs) }
        h.open(bike, profile)
        bike.answerAll(h.link)
        return (h, bike)
    }
}
