import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct NextFeaturesTests {
    let h = RideHarness()

    // MARK: Heat

    @Test func aHotPhoneSavesEnergyWithoutChangingTheSetting() {
        h.startRide()
        h.emit()
        #expect(h.model.liveActivity.minimumInterval == 2)
        h.model.thermalStateChanged(.serious)
        #expect(h.model.liveActivity.minimumInterval == 10 && !h.model.energySaving)
        #expect(h.model.health.items.contains { $0.kind == .phone && $0.severity == .warning })
        #expect(h.model.health.directionEligible, "directions go on")
        h.model.thermalStateChanged(.critical)
        h.model.energySaving = true
        h.model.thermalStateChanged(.fair)
        #expect(!h.model.health.items.contains { $0.kind == .phone } && h.model.liveActivity.minimumInterval == 10)
        h.model.energySaving = false
        #expect(h.model.liveActivity.minimumInterval == 2)
    }
}
