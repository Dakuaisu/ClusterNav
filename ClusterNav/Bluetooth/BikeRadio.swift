import CoreBluetooth

/// What the app uses of a `CBPeripheral`, which can't be made in a test.
protocol BikePeripheral: AnyObject {
    var identifier: UUID { get }
    var name: String? { get }
    var state: CBPeripheralState { get }
    var services: [CBService]? { get }
    var delegate: (any CBPeripheralDelegate)? { get set }
    var canSendWriteWithoutResponse: Bool { get }
    func maximumWriteValueLength(for type: CBCharacteristicWriteType) -> Int
    func discoverServices(_ services: [CBUUID]?)
    func discoverCharacteristics(_ characteristics: [CBUUID]?, for service: CBService)
    func setNotifyValue(_ enabled: Bool, for characteristic: CBCharacteristic)
    func readValue(for characteristic: CBCharacteristic)
    func writeValue(_ data: Data, for characteristic: CBCharacteristic, type: CBCharacteristicWriteType)
}

/// The same for `CBCentralManager`.
protocol BikeCentral: AnyObject {
    var state: CBManagerState { get }
    var isScanning: Bool { get }
    func known(_ id: UUID) -> (any BikePeripheral)?
    func connected(offering service: CBUUID) -> [any BikePeripheral]
    func scanForAnything()
    func stopScan()
    func connect(_ peripheral: any BikePeripheral)
    func cancelConnection(_ peripheral: any BikePeripheral)
}

extension CBPeripheral: BikePeripheral {}

extension CBCentralManager: BikeCentral {
    func known(_ id: UUID) -> (any BikePeripheral)? { retrievePeripherals(withIdentifiers: [id]).first }
    func connected(offering service: CBUUID) -> [any BikePeripheral] { retrieveConnectedPeripherals(withServices: [service]) }
    func scanForAnything() { scanForPeripherals(withServices: nil, options: [CBCentralManagerScanOptionAllowDuplicatesKey: false]) }
    func connect(_ peripheral: any BikePeripheral) {
        if let peripheral = peripheral as? CBPeripheral { connect(peripheral, options: nil) }
    }
    func cancelConnection(_ peripheral: any BikePeripheral) {
        if let peripheral = peripheral as? CBPeripheral { cancelPeripheralConnection(peripheral) }
    }
}
