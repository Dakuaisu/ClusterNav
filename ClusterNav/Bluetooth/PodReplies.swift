import CoreBluetooth
import RideCore

/// A Tripper Pod answers by writing to a service on the phone, over the connection the phone
/// made. The phone doesn't advertise for it.
@MainActor
final class PodReplies: NSObject, CBPeripheralManagerDelegate {
    private(set) var isReady = false
    private var manager: CBPeripheralManager?
    private var radio = CBManagerState.unknown
    private var isAdding = false
    private var whenDone: ((Bool) -> Void)?
    let received: ([UInt8]) -> Void
    private let addService: (() -> Void)?

    /// Tests supply `addService` to run without the radio.
    init(addService: (() -> Void)? = nil, received: @escaping ([UInt8]) -> Void) {
        self.addService = addService
        self.received = received
    }

    /// Reports whether the service could be offered. Can be called again after a failure.
    func start(_ whenDone: @escaping (Bool) -> Void) {
        if isReady { return whenDone(true) }
        self.whenDone = whenDone
        if manager == nil, addService == nil { manager = CBPeripheralManager(delegate: self, queue: .main) }
        add()
    }

    /// For a bike that doesn't need it any more.
    func stop() {
        if radio == .poweredOn { manager?.removeAllServices() }
        (isReady, isAdding, whenDone) = (false, false, nil)
    }

    private func add() {
        switch radio {
        case .poweredOn: break
        case .poweredOff, .unauthorized, .unsupported: return report(false)
        // It hasn't said yet, or is about to.
        case .unknown, .resetting: return
        @unknown default: return
        }
        guard !isReady, !isAdding else { return }
        isAdding = true
        if let addService { return addService() }
        let service = CBMutableService(type: CBUUID(string: ClusterProfile.tripper.service), primary: true)
        service.characteristics = [CBMutableCharacteristic(type: CBUUID(string: ClusterProfile.tripper.write),
                                                           properties: [.write, .writeWithoutResponse], value: nil, permissions: .writeable)]
        manager?.removeAllServices()
        manager?.add(service)
    }

    func radioChanged(to state: CBManagerState) {
        radio = state
        isReady = false
        isAdding = false
        add()
    }

    func serviceAdded(_ added: Bool) {
        // Given up meanwhile.
        guard isAdding else { return }
        isAdding = false
        isReady = added
        report(added)
    }

    private func report(_ added: Bool) {
        let done = whenDone
        whenDone = nil
        done?(added)
    }

    nonisolated func peripheralManagerDidUpdateState(_ peripheral: CBPeripheralManager) {
        let state = peripheral.state
        MainActor.assumeIsolated { radioChanged(to: state) }
    }

    nonisolated func peripheralManager(_ peripheral: CBPeripheralManager, didAdd service: CBService, error: Error?) {
        let added = error == nil
        MainActor.assumeIsolated { serviceAdded(added) }
    }

    nonisolated func peripheralManager(_ peripheral: CBPeripheralManager, didReceiveWrite requests: [CBATTRequest]) {
        let values = requests.compactMap { $0.value.map { [UInt8]($0) } }
        // One answer covers all of them.
        if let first = requests.first { peripheral.respond(to: first, withResult: .success) }
        MainActor.assumeIsolated { values.forEach(received) }
    }
}
