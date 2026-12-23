import CoreBluetooth
import RideCore

/// A Tripper Pod answers by writing to a service on the phone, over the connection the phone
/// made. The phone doesn't advertise for it.
@MainActor
final class PodReplies: NSObject, CBPeripheralManagerDelegate {
    private(set) var isReady = false
    private var manager: CBPeripheralManager?
    private var isOn = false
    private var isAdding = false
    private var whenDone: ((Bool) -> Void)?
    private let received: ([UInt8]) -> Void
    private let addService: (() -> Void)?

    /// Tests supply `addService` to run without the radio.
    init(addService: (() -> Void)? = nil, received: @escaping ([UInt8]) -> Void) {
        self.addService = addService
        self.received = received
    }

    /// Reports whether the service could be offered. Can be called again after a failure.
    func start(_ whenDone: @escaping (Bool) -> Void) {
        self.whenDone = whenDone
        if manager == nil, addService == nil { manager = CBPeripheralManager(delegate: self, queue: .main) }
        add()
    }

    private func add() {
        guard isOn, !isReady, !isAdding else { return }
        isAdding = true
        if let addService { return addService() }
        let service = CBMutableService(type: CBUUID(string: ClusterProfile.tripper.service), primary: true)
        service.characteristics = [CBMutableCharacteristic(type: CBUUID(string: ClusterProfile.tripper.write),
                                                           properties: [.write, .writeWithoutResponse], value: nil, permissions: .writeable)]
        manager?.removeAllServices()
        manager?.add(service)
    }

    func radioChanged(isOn: Bool) {
        self.isOn = isOn
        isReady = false
        isAdding = false
        add()
    }

    func serviceAdded(_ added: Bool) {
        isAdding = false
        isReady = added
        let done = whenDone
        whenDone = nil
        done?(added)
    }

    nonisolated func peripheralManagerDidUpdateState(_ peripheral: CBPeripheralManager) {
        MainActor.assumeIsolated { radioChanged(isOn: manager?.state == .poweredOn) }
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
