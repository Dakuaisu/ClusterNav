import CoreBluetooth
import Observation
import RideCore

/// Reads which Bluetooth services an unknown dashboard has, for a report its owner can share.
/// It has no code that writes or subscribes, and is apart from the link to the rider's bike.
@MainActor
@Observable
final class DashboardInspector: NSObject {
    struct Device: Identifiable, Equatable {
        let id: UUID
        var name: String
        var services: [String]
        var rssi: Int
    }

    enum Step: Equatable {
        case idle, scanning, reading, done(String), failed(String)
    }

    private(set) var devices: [Device] = []
    private(set) var step = Step.idle
    @ObservationIgnored private var central: CBCentralManager?
    @ObservationIgnored private var target: CBPeripheral?
    @ObservationIgnored private var waiting = 0
    @ObservationIgnored private var timeout: Task<Void, Never>?

    func scan() {
        stop()
        devices = []
        step = .scanning
        if let central { begin(central) } else { central = CBCentralManager(delegate: self, queue: .main) }
    }

    private func begin(_ central: CBCentralManager) {
        switch central.state {
        case .poweredOn: central.scanForPeripherals(withServices: nil)
        case .unknown, .resetting: break
        default: step = .failed("Turn Bluetooth on and allow it for ClusterNav first.")
        }
    }

    func read(_ device: Device) {
        guard step == .scanning, let central, let peripheral = central.retrievePeripherals(withIdentifiers: [device.id]).first else { return }
        central.stopScan()
        target = peripheral
        peripheral.delegate = self
        step = .reading
        central.connect(peripheral)
        timeout = Task { [weak self] in
            try? await Task.sleep(for: .seconds(20))
            guard !Task.isCancelled else { return }
            self?.finish(.failed("It didn't answer. Keep the ignition on and close the bike maker's app, then try again."))
        }
    }

    func stop() {
        timeout?.cancel()
        central?.stopScan()
        if let target { central?.cancelPeripheralConnection(target) }
        target = nil
        if step == .scanning || step == .reading { step = .idle }
    }

    private func finish(_ result: Step) {
        guard step == .reading else { return }
        step = result
        stop()
    }

    private func finishIfComplete() {
        guard let target, waiting == 0, let device = devices.first(where: { $0.id == target.identifier }) else { return }
        let services = (target.services ?? []).map { service in
            DashboardReport.Service(id: service.uuid.uuidString, characteristics: (service.characteristics ?? []).map {
                DashboardReport.Characteristic(id: $0.uuid.uuidString, properties: Self.names($0.properties))
            })
        }
        finish(.done(DashboardReport(name: device.name, advertised: device.services, services: services,
                                     longestWrite: target.maximumWriteValueLength(for: .withResponse),
                                     longestUnansweredWrite: target.maximumWriteValueLength(for: .withoutResponse)).text))
    }

    private static func names(_ p: CBCharacteristicProperties) -> [String] {
        [(CBCharacteristicProperties.read, "read"), (.write, "write"), (.writeWithoutResponse, "writeWithoutResponse"),
         (.notify, "notify"), (.indicate, "indicate")].filter { p.contains($0.0) }.map(\.1)
    }
}

struct DashboardReport: Encodable {
    struct Characteristic: Encodable {
        let id: String
        let properties: [String]
    }

    struct Service: Encodable {
        let id: String
        let characteristics: [Characteristic]
    }

    let name: String
    let advertised: [String]
    let services: [Service]
    let longestWrite: Int
    let longestUnansweredWrite: Int

    init(name: String, advertised: [String], services: [Service], longestWrite: Int, longestUnansweredWrite: Int) {
        self.name = Self.withoutSerial(name)
        self.advertised = advertised
        self.services = services
        self.longestWrite = longestWrite
        self.longestUnansweredWrite = longestUnansweredWrite
    }

    /// Names often end in a serial number. The start is what tells the model.
    static func withoutSerial(_ name: String) -> String {
        guard name.contains(where: \.isNumber), name.count > 5 else { return name }
        return String(name.prefix(5)) + name.dropFirst(5).map { $0.isLetter || $0.isNumber ? "x" : String($0) }.joined()
    }

    var text: String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        return (try? encoder.encode(self)).map { String(decoding: $0, as: UTF8.self) } ?? ""
    }
}

extension DashboardInspector: CBCentralManagerDelegate, CBPeripheralDelegate {
    nonisolated func centralManagerDidUpdateState(_ central: CBCentralManager) {
        MainActor.assumeIsolated { if step == .scanning, let central = self.central { begin(central) } }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral,
                                    advertisementData: [String: Any], rssi RSSI: NSNumber) {
        let id = peripheral.identifier, rssi = RSSI.intValue
        let name = (advertisementData[CBAdvertisementDataLocalNameKey] as? String) ?? peripheral.name
        let services = (advertisementData[CBAdvertisementDataServiceUUIDsKey] as? [CBUUID] ?? []).map(\.uuidString)
        MainActor.assumeIsolated {
            guard let name, !name.isEmpty else { return }
            devices.removeAll { $0.id == id }
            devices.append(Device(id: id, name: name, services: services, rssi: rssi))
            devices.sort { $0.name < $1.name }
        }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        MainActor.assumeIsolated { target?.discoverServices(nil) }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        let id = peripheral.identifier
        MainActor.assumeIsolated { if target?.identifier == id { finish(.failed("Couldn't connect to it.")) } }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        let id = peripheral.identifier
        MainActor.assumeIsolated { if target?.identifier == id { finish(.failed("It ended the connection before everything was read.")) } }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        let failed = error != nil
        MainActor.assumeIsolated {
            guard let target else { return }
            guard !failed else { return finish(.failed("Couldn't read its Bluetooth services.")) }
            waiting = target.services?.count ?? 0
            target.services?.forEach { target.discoverCharacteristics(nil, for: $0) }
            finishIfComplete()
        }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        let failed = error != nil
        MainActor.assumeIsolated {
            guard !failed else { return finish(.failed("Couldn't read all of its Bluetooth services.")) }
            waiting -= 1
            finishIfComplete()
        }
    }
}
