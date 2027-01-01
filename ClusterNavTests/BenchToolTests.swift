import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct BenchToolTests {
    private let h = RideHarness()

    private func atClear() -> (RecordingTransport, ClusterWritePump) {
        let transport = RecordingTransport(), pump = h.attachBike(transport)
        pump.didCompleteWrite(on: .navigation, success: true)
        h.model.setup.appeared()
        for _ in 0..<3 { h.model.setup.next() }
        return (transport, pump)
    }

    @Test func theAnswerToTheWizardsClearShowsByItself() {
        let (_, pump) = atClear(), setup = h.model.setup
        #expect(setup.step == .clear)
        setup.sendClear()
        setup.next()
        #expect(setup.report.clearTransport == .notRun && setup.message == "Waiting for the bike to answer the clear.")
        pump.didCompleteWrite(on: .navigation, success: true)
        #expect(setup.report.clearTransport == .pass && setup.message == nil)
    }

    @Test func aClearCutOffByTheLinkIsAskedForAgain() {
        _ = atClear()
        let setup = h.model.setup
        setup.sendClear()
        h.model.bike.disconnect()
        h.timers.advance(by: .seconds(2))
        #expect(setup.report.clearTransport == .notRun && setup.clearRequest == nil && setup.message?.contains("disconnected") == true)
    }

    @Test func turningThePhoneStatusOffLeavesACheckValid() {
        var report = BikeCapabilityReport(appVersion: "1", calibration: BikeCapabilityReport.calibration, statusProfile: "legacy55", date: Date())
        #expect(report.isCurrent(statusProfile: .legacy55) && report.isCurrent(statusProfile: nil) && !report.isCurrent(statusProfile: .v2_89))
        report.statusProfile = nil
        #expect(!report.isCurrent(statusProfile: .legacy55), "nobody saw how the dashboard takes them")
        report.calibration = "older"
        #expect(!report.isCurrent(statusProfile: nil))
    }

    @MainActor
    private final class SlowLink: BluetoothConsoleLink {
        let state = BikeLinkState.ready(ClusterLinkInfo(navigationWriteMode: .withResponse, statusWriteMode: nil, maximumWriteLength: 185))
        let gattServices: [GattServiceInfo] = []
        var onConsoleEvent: ((ConsoleLinkEvent) -> Void)?
        var reads = 0
        func exploreGatt() {}
        func rawRead(_ uuid: String) -> String? { reads += 1; return nil }
        func rawWrite(_ bytes: [UInt8], to uuid: String, withResponse: Bool) -> String? { nil }
    }

    /// A ride may begin while the console is still watching the buttons.
    @Test func watchingTheButtonsStopsWhenARideBegins() {
        let h = RideHarness(), timers = ManualRideTimers(clock: ManualClock()), link = SlowLink()
        let console = BluetoothConsole(bike: link, timers: timers)
        console.host = h.model
        console.setPolling(true)
        h.startRide()
        link.onConsoleEvent?(.read(characteristic: BluetoothConsole.controlChannel, bytes: [0], error: nil))
        timers.advance(by: .seconds(2))
        #expect(link.reads == 1 && !console.polling)
    }

    @Test func buttonsAreReadOnceAtATime() {
        let timers = ManualRideTimers(clock: ManualClock()), link = SlowLink()
        let console = BluetoothConsole(bike: link, timers: timers)
        console.setPolling(true)
        timers.advance(by: .milliseconds(2_100))
        #expect(link.reads == 1 && console.polling, "the first one hasn't been answered yet")
        link.onConsoleEvent?(.read(characteristic: BluetoothConsole.controlChannel, bytes: [0], error: nil))
        timers.advance(by: .milliseconds(700))
        #expect(link.reads == 2)
        timers.advance(by: .seconds(10))
        #expect(link.reads == 2 && !console.polling && console.entries.first?.kind == .error, "it says so instead of waiting for ever")
        console.setPolling(true)
        console.setPolling(false)
        timers.advance(by: .seconds(10))
        #expect(link.reads == 3)
    }
}
