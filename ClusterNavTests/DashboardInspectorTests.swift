import CoreBluetooth
import Foundation
import RideCore
import Testing
@testable import ClusterNav

/// Reading an unknown dashboard, with a made-up radio.
@MainActor
struct DashboardInspectorTests {
    private let timers = ManualRideTimers(clock: ManualClock())

    private func inspector(_ bikes: [FakeBike], state: CBManagerState = .poweredOn) -> (DashboardInspector, FakeRadio) {
        let radio = FakeRadio(bikes)
        radio.state = state
        return (DashboardInspector(timers: timers, radio: radio), radio)
    }

    private func isFailed(_ inspector: DashboardInspector) -> Bool { if case .failed = inspector.step { true } else { false } }

    @Test func aDashboardIsReadIntoAReport() throws {
        let bike = FakeBike(name: "SCS0A1234567"), (inspector, radio) = inspector([bike])
        inspector.scan()
        inspector.found(bike.identifier, name: "SCS0A1234567", services: ["FEFB"], rssi: -50)
        inspector.read(try #require(inspector.devices.first))
        #expect(inspector.step == .reading && radio.connects == [bike.identifier] && !radio.isScanning)
        bike.services = [FakeBike.service("FFF0", [("FFF1", .write), ("FFF2", .notify)]), FakeBike.service("180A", [])]
        inspector.connected(bike.identifier)
        #expect(bike.serviceSearches == 1)
        inspector.servicesFound(bike.identifier, failed: false)
        inspector.characteristicsFound(bike.identifier, in: CBUUID(string: "FFF0"), failed: false)
        inspector.characteristicsFound(bike.identifier, in: CBUUID(string: "FFF0"), failed: false)
        #expect(inspector.step == .reading, "the other service hasn't been read yet")
        inspector.characteristicsFound(bike.identifier, in: CBUUID(string: "180A"), failed: false)
        guard case .done(let report) = inspector.step else { Issue.record("\(inspector.step)"); return }
        #expect(report.contains("FFF1") && report.contains("FEFB") && !report.contains("1234567"))
        #expect(radio.cancels == [bike.identifier] && bike.delegate == nil && bike.writes.isEmpty && bike.listens.isEmpty)
    }

    @Test func bluetoothThatIsOffIsNotTakenForADistantBike() throws {
        let bike = FakeBike(name: "Bike"), (inspector, radio) = inspector([bike])
        inspector.scan()
        inspector.found(bike.identifier, name: "Bike", services: [], rssi: -50)
        radio.state = .poweredOff
        inspector.read(try #require(inspector.devices.first))
        #expect(inspector.step == .failed("Bluetooth is off. Turn it on, then look for the dashboard again."))
    }

    @Test func bluetoothPermissionProblemsHaveDifferentRecovery() {
        let restricted = DashboardInspector.radioProblem(.unauthorized, authorization: .restricted)
        let denied = DashboardInspector.radioProblem(.unauthorized, authorization: .denied)
        let resetting = DashboardInspector.radioProblem(.resetting, authorization: .allowedAlways)
        #expect(restricted.contains("restricted") && denied.contains("denied"))
        #expect(resetting.contains("restarting"))
    }

    @Test func anotherDevicesAnswersDoNotCount() throws {
        let first = FakeBike(name: "First"), second = FakeBike(name: "Second"), (inspector, _) = inspector([first, second])
        inspector.scan()
        for bike in [first, second] { inspector.found(bike.identifier, name: bike.name, services: [], rssi: -50) }
        inspector.read(inspector.devices[0])
        inspector.stop()
        inspector.read(inspector.devices[1])
        inspector.connected(first.identifier)
        inspector.ended(first.identifier, because: "gone")
        first.services = []
        inspector.servicesFound(first.identifier, failed: false)
        #expect(inspector.step == .reading && first.serviceSearches == 0 && second.serviceSearches == 0)
        inspector.connected(second.identifier)
        #expect(second.serviceSearches == 1)
        inspector.ended(second.identifier, because: "It ended the connection before everything was read.")
        #expect(isFailed(inspector))
    }

    @Test(arguments: [CBManagerState.poweredOff, .unauthorized]) func bluetoothGoingOffIsSaidAtOnce(_ state: CBManagerState) throws {
        let bike = FakeBike(name: "Bike"), (inspector, radio) = inspector([bike])
        inspector.scan()
        inspector.found(bike.identifier, name: "Bike", services: [], rssi: -50)
        inspector.read(try #require(inspector.devices.first))
        radio.state = state
        inspector.radioChanged()
        #expect(isFailed(inspector) && radio.cancels.isEmpty, "nothing can be asked of a radio that is off")
    }

    @Test func aScanWaitsForTheRadioAndEndsByItself() {
        let bike = FakeBike(name: "Bike"), (inspector, radio) = inspector([bike], state: .unknown)
        inspector.scan()
        #expect(inspector.step == .scanning && radio.scans == 0)
        radio.state = .poweredOn
        inspector.radioChanged()
        #expect(radio.isScanning)
        inspector.found(bike.identifier, name: "Bike", services: [], rssi: -50)
        timers.advance(by: DashboardInspector.scanLimit)
        #expect(inspector.step == .idle && !radio.isScanning && inspector.devices.count == 1, "what was found can still be read")
        inspector.read(inspector.devices[0])
        #expect(inspector.step == .reading)
        timers.advance(by: DashboardInspector.readLimit)
        #expect(isFailed(inspector) && radio.cancels == [bike.identifier])
        inspector.scan()
        timers.advance(by: DashboardInspector.scanLimit)
        #expect(isFailed(inspector) && inspector.devices.isEmpty, "nothing was found")
    }

    @Test func whatADeviceAdvertisesIsPutTogether() {
        let id = UUID(), (inspector, _) = inspector([])
        inspector.scan()
        inspector.found(id, name: nil, services: ["FFF0"], rssi: -60)
        #expect(inspector.devices.isEmpty, "a device without a name can't be picked")
        inspector.found(id, name: "Bike", services: [], rssi: -50)
        #expect(inspector.devices.map(\.services) == [["FFF0"]])
        inspector.found(id, name: "", services: ["FFF0", "180A"], rssi: -40)
        #expect(inspector.devices == [.init(id: id, name: "Bike", services: ["FFF0", "180A"], rssi: -40)])
    }

    @Test(arguments: [("PULSAR N250", "PULSAR N250"), ("KTM 390 Duke", "KTM 390 Duke"), ("NS400Z", "NS400Z"), ("SBM210000000", "SBM21xxxxxxx"),
                      ("HONDA BTU 04219", "HONDA BTU xxxxx"), ("TVS_NTORQ125_0042AB", "TVS_NTORQxxx_0042AB"), ("MDL0100001", "MDL01xxxxx"),
                      ("Café 12345", "Café xxxxx"), ("RE_DISP", "RE_DISP"), ("", "")])
    func aModelIsKeptAndASerialNumberIsNot(_ name: String, _ shown: String) {
        #expect(DashboardReport.withoutSerial(name) == shown)
    }
}
