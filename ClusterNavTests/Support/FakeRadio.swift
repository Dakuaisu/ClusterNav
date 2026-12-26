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
    private(set) var reads: [String] = []
    private(set) var listens: [String] = []
    private(set) var serviceSearches = 0
    /// Services whose characteristics were asked for and haven't been reported yet.
    private(set) var searched: [String] = []

    init(name: String?) { self.name = name }

    func maximumWriteValueLength(for type: CBCharacteristicWriteType) -> Int { longestWrite }
    func discoverServices(_ services: [CBUUID]?) { serviceSearches += 1 }
    func discoverCharacteristics(_ characteristics: [CBUUID]?, for service: CBService) { searched.append(service.uuid.uuidString) }
    func setNotifyValue(_ enabled: Bool, for characteristic: CBCharacteristic) { listens.append(characteristic.uuid.uuidString) }
    func readValue(for characteristic: CBCharacteristic) { reads.append(characteristic.uuid.uuidString) }
    func writeValue(_ data: Data, for characteristic: CBCharacteristic, type: CBCharacteristicWriteType) {
        writes.append(Write(bytes: [UInt8](data), characteristic: characteristic.uuid.uuidString, acknowledged: type == .withResponse))
    }

    func forgetSearch(_ service: String) {
        if let index = searched.firstIndex(of: service) { searched.remove(at: index) }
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

    func known(_ id: UUID) -> (any BikePeripheral)? { bikes.first { $0.identifier == id } }
    func connected(offering service: CBUUID) -> [any BikePeripheral] { elsewhere.filter { CBUUID(string: $0.service) == service }.map(\.bike) }
    func scanForAnything() { (isScanning, scans) = (true, scans + 1) }
    func stopScan() { isScanning = false }
    func connect(_ peripheral: any BikePeripheral) { connects.append(peripheral.identifier) }
    func cancelConnection(_ peripheral: any BikePeripheral) {
        cancels.append(peripheral.identifier)
        bikes.first { $0.identifier == peripheral.identifier }?.state = .disconnected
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

    init(_ bikes: [FakeBike] = [], defaults: UserDefaults? = nil) {
        self.defaults = defaults ?? UserDefaults(suiteName: "LinkHarness-\(UUID())")!
        coordinator = SessionCoordinator(clock: timers.clock)
        radio = FakeRadio(bikes)
        link = BikeConnection(coordinator: coordinator, clock: timers.clock, timers: timers, defaults: self.defaults, radio: radio)
        link.onStateChange = { [weak self] in self?.states.append($0) }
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

    /// The bike answers the connection and offers these services, without their characteristics yet.
    func connect(_ bike: FakeBike, _ services: [CBMutableService]) {
        bike.state = .connected
        link.connected(bike.identifier)
        bike.services = services
        link.servicesFound(bike.identifier, failed: false)
    }

    func report(_ service: String, of bike: FakeBike, failed: Bool = false) {
        bike.forgetSearch(CBUUID(string: service).uuidString)
        link.characteristicsFound(bike.identifier, in: CBUUID(string: service), failed: failed)
    }

    /// Answers the last acknowledged write.
    func answer(_ bike: FakeBike, error: String? = nil) {
        guard let last = bike.writes.last(where: \.acknowledged) else { return }
        link.wrote(bike.identifier, to: last.characteristic, error: error)
    }

    static let bajajService = (ClusterGATT.service, [(ClusterGATT.navigation, CBCharacteristicProperties.write), (ClusterGATT.generalStatus, .write)])

    /// A Bajaj that is connected, cleared and ready.
    static func bajaj(name: String = "Pulsar") -> (LinkHarness, FakeBike) {
        let bike = FakeBike(name: name), h = LinkHarness([bike])
        h.pick(bike)
        h.connect(bike, [FakeBike.service(bajajService.0, bajajService.1.map { (id: $0.0, properties: $0.1) })])
        h.report(ClusterGATT.service, of: bike)
        return (h, bike)
    }
}
