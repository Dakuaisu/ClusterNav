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

    // MARK: Group voice

    @Test func groupNewsCanBeSilentWhileDirectionsSpeak() throws {
        let relay = FakeRelay()
        let me = RideHarness(relay: relay), friend = RideHarness(relay: relay)
        me.model.group.name = "Asha"
        friend.model.group.name = "Ravi"
        me.model.speaksGroupNews = false
        me.model.startGroup()
        friend.model.joinGroup(try #require(me.model.group.membership?.invite))
        friend.model.group.say(.fuel)
        #expect(me.model.group.banner?.text == "Ravi: stopping for fuel" && me.speech.texts.isEmpty)
        me.startRide()
        me.emit(metres: 250)
        #expect(me.speech.texts.count == 1)
        #expect(!RideHarness(storage: me.storage, defaults: me.defaults).model.speaksGroupNews)
    }
}
