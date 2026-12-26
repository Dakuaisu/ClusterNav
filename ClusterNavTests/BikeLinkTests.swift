import CoreBluetooth
import Foundation
import RideCore
import Testing
@testable import ClusterNav

/// The link to the bike from the first tap to the first arrow, with a made-up radio.
@MainActor
struct BikeLinkTests {
    @Test func aBajajIsConnectedClearedAndReady() {
        let (h, bike) = LinkHarness.bajaj()
        #expect(h.link.state.isReady && h.radio.connects == [bike.identifier])
        #expect(h.states.first == .connecting && h.states.contains(.discovering))
        #expect(bike.writes == [.init(bytes: TbtFrame.stop(), characteristic: ClusterGATT.navigation, acknowledged: true)])
        #expect(!h.coordinator.clearAcknowledged)
        h.answer(bike)
        #expect(h.coordinator.clearAcknowledged)
    }

    @Test func aLostLinkIsTriedAgainAndThenLeftStanding() {
        let (h, bike) = LinkHarness.bajaj()
        bike.state = .disconnected
        h.link.disconnected(bike.identifier)
        #expect(h.link.state == .reconnecting(attempt: 1) && h.radio.connects.count == 1)
        h.pass(.seconds(1))
        #expect(h.radio.connects.count == 2)
        h.pass(.seconds(60))
        #expect(h.link.state == .reconnecting(attempt: 1) && h.radio.connects.count == 2, "iOS keeps waiting for it")
    }

    @Test func aFirstConnectionIsGivenUpAfterAWhile() {
        let bike = FakeBike(name: "Pulsar"), h = LinkHarness([bike])
        h.pick(bike)
        h.pass(.seconds(15))
        #expect(h.link.state == .reconnecting(attempt: 1) && h.radio.cancels == [bike.identifier])
    }
}
