import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct GroupCompanionCallsTests {
    @Test func urgentCallChangesNotifyAndLeavingClearsThem() throws {
        let relay = FakeRelay()
        let me = RideHarness(relay: relay)
        let friend = RideHarness(relay: relay)
        me.model.group.name = "Asha"
        friend.model.group.name = "Ravi"
        me.model.startGroup()
        friend.model.joinGroup(try #require(me.model.group.membership?.invite))
        var changes: [[CompanionCall]] = []
        me.model.group.onUrgentCallsChanged = { changes.append(me.model.group.companionCalls) }

        friend.model.group.say(.help)
        #expect(changes.last?.first?.text == "Ravi: needs help")
        friend.model.group.say(.allGood)
        #expect(changes.count == 2 && changes.last?.isEmpty == true)
        friend.model.group.say(.help)
        me.model.group.leave()
        #expect(changes.count == 4 && changes.last?.isEmpty == true)
    }
}
