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
    @ObservationIgnored private let timers: RideTimers
    /// Tests bring their own.
    @ObservationIgnored private let radio: (any BikeCentral)?
    @ObservationIgnored private var central: (any BikeCentral)?
    @ObservationIgnored private var target: (any BikePeripheral)?
    /// What each device advertised, in one packet or several.
    @ObservationIgnored private var advertised: [UUID: [String]] = [:]
    /// Services whose characteristics are still to be read.
    @ObservationIgnored private var unread: Set<CBUUID> = []
    @ObservationIgnored private var timeout: TimerToken?

    static let scanLimit: Duration = .seconds(30)
    static let readLimit: Duration = .seconds(20)

    init(timers: RideTimers = SystemRideTimers(), radio: (any BikeCentral)? = nil) {
        self.timers = timers
        self.radio = radio
    }

    func scan() {
        stop()
        (devices, advertised) = ([], [:])
        step = .scanning
        if central == nil { central = radio ?? CBCentralManager(delegate: self, queue: .main) }
        radioChanged()
    }

    func read(_ device: Device) {
        guard step == .scanning || step == .idle, let central else { return }
        stop()
        guard central.state == .poweredOn else { return step = .failed(Self.radioProblem(central.state, authorization: CBManager.authorization)) }
        guard let peripheral = central.known(device.id) else { return step = .failed("It's out of reach now. Look for it again.") }
        target = peripheral
        peripheral.delegate = self
        step = .reading
        central.connect(peripheral)
        timeout = timers.schedule(after: Self.readLimit) { [weak self] in
            self?.finish(.failed("It didn't answer. Keep the ignition on and close the bike maker's app, then try again."))
        }
    }

    func stop() {
        timeout?.cancel()
        if let central, central.state == .poweredOn {
            if central.isScanning { central.stopScan() }
            if let target { central.cancelConnection(target) }
        }
        target?.delegate = nil
        (target, unread) = (nil, [])
        if step == .scanning || step == .reading { step = .idle }
    }

    private func finish(_ result: Step) {
        guard step == .reading else { return }
        step = result
        stop()
    }

    // MARK: What Bluetooth reports

    func radioChanged() {
        guard let central, step == .scanning || step == .reading else { return }
        switch central.state {
        case .poweredOn:
            guard step == .scanning, !central.isScanning else { return }
            central.scanForAnything()
            timeout?.cancel()
            timeout = timers.schedule(after: Self.scanLimit) { [weak self] in
                guard let self else { return }
                stop()
                if devices.isEmpty { step = .failed("Nothing was found. Turn the ignition on and stay close to the bike.") }
            }
        case .unknown: break
        case .resetting where step == .scanning: break
        default:
            stop()
            step = .failed(Self.radioProblem(central.state, authorization: CBManager.authorization))
        }
    }

    static func radioProblem(_ state: CBManagerState, authorization: CBManagerAuthorization) -> String {
        switch state {
        case .poweredOff: "Bluetooth is off. Turn it on, then look for the dashboard again."
        case .unauthorized where authorization == .restricted: "Bluetooth access is restricted. Check the phone's restrictions."
        case .unauthorized: "Bluetooth access is denied. Allow it in Settings, then try again."
        case .unsupported: "Bluetooth is unavailable on this phone."
        case .resetting: "Bluetooth is restarting. Wait, then try again."
        default: "Bluetooth is unavailable. Check Settings, then try again."
        }
    }

    func found(_ id: UUID, name: String?, services: [String], rssi: Int) {
        guard step == .scanning else { return }
        let known = devices.first { $0.id == id }, before = advertised[id] ?? []
        let all = before + services.filter { !before.contains($0) }
        advertised[id] = all
        guard let name = name.flatMap({ $0.isEmpty ? nil : $0 }) ?? known?.name else { return }
        devices.removeAll { $0.id == id }
        devices.append(Device(id: id, name: name, services: all, rssi: rssi))
        devices.sort { ($0.name, $0.id.uuidString) < ($1.name, $1.id.uuidString) }
    }

    func connected(_ id: UUID) {
        guard let target, target.identifier == id else { return }
        target.discoverServices(nil)
    }

    func ended(_ id: UUID, because reason: String) {
        if target?.identifier == id { finish(.failed(reason)) }
    }

    func servicesFound(_ id: UUID, failed: Bool) {
        guard let target, target.identifier == id else { return }
        guard !failed else { return finish(.failed("Couldn't read its Bluetooth services.")) }
        let services = target.services ?? []
        unread = Set(services.map(\.uuid))
        for service in services { target.discoverCharacteristics(nil, for: service) }
        finishIfComplete()
    }

    func characteristicsFound(_ id: UUID, in service: CBUUID, failed: Bool) {
        guard target?.identifier == id, unread.remove(service) != nil else { return }
        guard !failed else { return finish(.failed("Couldn't read all of its Bluetooth services.")) }
        finishIfComplete()
    }

    private func finishIfComplete() {
        guard let target, unread.isEmpty, let device = devices.first(where: { $0.id == target.identifier }) else { return }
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

    /// Names often end in a serial number. The start is what tells the model, and so do words like "N250" or "390".
    static func withoutSerial(_ name: String) -> String {
        name.replacing(/[\p{L}\p{N}]+/) { match in
            let word = match.output
            guard word.contains(where: \.isNumber) else { return String(word) }
            let kept = word.allSatisfy(\.isNumber) ? (word.count <= 3 ? 3 : 0) : max(5, word.prefix { $0.isLetter }.count)
            // One character more is part of a name such as "NS400Z".
            return word.count <= kept + 1 ? String(word) : word.prefix(kept) + String(repeating: "x", count: word.count - kept)
        }
    }

    var text: String {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        return (try? encoder.encode(self)).map { String(decoding: $0, as: UTF8.self) } ?? ""
    }
}

extension DashboardInspector: CBCentralManagerDelegate, CBPeripheralDelegate {
    nonisolated func centralManagerDidUpdateState(_ central: CBCentralManager) {
        MainActor.assumeIsolated { radioChanged() }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral,
                                    advertisementData: [String: Any], rssi RSSI: NSNumber) {
        let id = peripheral.identifier, rssi = RSSI.intValue
        let advertised = (advertisementData[CBAdvertisementDataLocalNameKey] as? String).flatMap { $0.isEmpty ? nil : $0 }
        let name = advertised ?? peripheral.name
        let services = (advertisementData[CBAdvertisementDataServiceUUIDsKey] as? [CBUUID] ?? []).map(\.uuidString)
        MainActor.assumeIsolated { found(id, name: name, services: services, rssi: rssi) }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        let id = peripheral.identifier
        MainActor.assumeIsolated { connected(id) }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        let id = peripheral.identifier
        MainActor.assumeIsolated { ended(id, because: "Couldn't connect to it.") }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        let id = peripheral.identifier
        MainActor.assumeIsolated { ended(id, because: "It ended the connection before everything was read.") }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        let id = peripheral.identifier, failed = error != nil
        MainActor.assumeIsolated { servicesFound(id, failed: failed) }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        let id = peripheral.identifier, uuid = service.uuid.uuidString, failed = error != nil
        MainActor.assumeIsolated { characteristicsFound(id, in: CBUUID(string: uuid), failed: failed) }
    }
}
