import CoreBluetooth
import RideCore

/// A Tripper Pod answers by writing to a service on the phone, over the connection the phone
/// made. The phone doesn't advertise for it.
@MainActor
final class PodReplies: NSObject, CBPeripheralManagerDelegate {
    private(set) var isReady = false
    private var manager: CBPeripheralManager?
    private var whenReady: (() -> Void)?
    private let received: ([UInt8]) -> Void

    init(received: @escaping ([UInt8]) -> Void) {
        self.received = received
    }

    func start(_ whenReady: @escaping () -> Void) {
        self.whenReady = whenReady
        if manager == nil { manager = CBPeripheralManager(delegate: self, queue: .main) }
    }

    nonisolated func peripheralManagerDidUpdateState(_ peripheral: CBPeripheralManager) {
        MainActor.assumeIsolated {
            guard let manager, manager.state == .poweredOn else {
                isReady = false
                return
            }
            let service = CBMutableService(type: CBUUID(string: ClusterProfile.tripper.service), primary: true)
            service.characteristics = [CBMutableCharacteristic(type: CBUUID(string: ClusterProfile.tripper.write),
                                                               properties: [.write, .writeWithoutResponse], value: nil, permissions: .writeable)]
            manager.removeAllServices()
            manager.add(service)
        }
    }

    nonisolated func peripheralManager(_ peripheral: CBPeripheralManager, didAdd service: CBService, error: Error?) {
        let added = error == nil
        MainActor.assumeIsolated {
            isReady = added
            guard added else { return }
            whenReady?()
            whenReady = nil
        }
    }

    nonisolated func peripheralManager(_ peripheral: CBPeripheralManager, didReceiveWrite requests: [CBATTRequest]) {
        let values = requests.compactMap { $0.value.map { [UInt8]($0) } }
        // One answer covers all of them.
        if let first = requests.first { peripheral.respond(to: first, withResult: .success) }
        MainActor.assumeIsolated { values.forEach(received) }
    }
}
