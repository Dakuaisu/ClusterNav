import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct ConsoleAuditTests {
    @Test(arguments: [false, true], [false, true])
    func refusedStatusPresetLeavesHoldUnchanged(alreadyHeld: Bool, endsStatusTest: Bool) throws {
        let model = try makeModel()
        model.holdStatusForConsole(alreadyHeld)
        model.console.clearLog()
        let preset = try #require(BluetoothConsole.presets(statusProfile: .legacy55).first {
            $0.target == ClusterGATT.generalStatus && $0.endsStatusTest == endsStatusTest
        })

        model.console.run(preset)

        #expect(model.statusPaused == alreadyHeld)
        #expect(model.console.entries.map(\.text) == ["Bike not connected."])
    }

    @Test func explorationLogBlocksCharacteristicsInFirmwareUpdateServices() throws {
        let model = try makeModel()
        let firmwareService = "F000FFC0-0451-4000-B000-000000000000"
        let characteristic = "FFF1"
        let services = [firmwareService, ClusterGATT.service].map { service in
            GattServiceInfo(id: service, characteristics: [
                GattCharacteristicInfo(id: characteristic, serviceID: service, properties: .write)
            ])
        }

        model.bike.onConsoleEvent?(.explored(services))

        #expect(model.console.entries.map(\.text) == [
            "Service \(ClusterGATT.service): FFF1 write",
            "Service \(firmwareService): FFF1 write BLOCKED"
        ])
    }

    private func makeModel() throws -> AppModel {
        let defaults = try #require(UserDefaults(suiteName: "ConsoleAuditTests-\(UUID())"))
        let configuration = AppConfiguration(navigationProvider: .apple, googleAPIKey: nil,
                                             liveNavigationAuthorized: false, provenStatusProfile: nil)
        let model = AppModel(configuration: configuration, defaults: defaults, provider: SpyProvider(),
                             dependencies: .test())
        model.setStatusProfile(.legacy55)
        return model
    }
}
