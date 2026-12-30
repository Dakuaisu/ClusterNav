import Testing
@testable import ClusterNav

@MainActor
struct CarPlayAlertQueueTests {
    @Test func queuedAlertsResolveCurrentTextAndSkipWithdrawnItems() {
        var bend: String? = "Bend in 50 m"
        var call: String? = "Ravi needs help"
        var queue = CarPlayAlertQueue()
        queue.enqueue(urgent: false) { "Routine" }
        queue.enqueue(urgent: true) { bend }
        queue.enqueue(urgent: true) { call }
        bend = nil
        call = "Ravi S needs help"
        #expect(queue.next()?.text == "Ravi S needs help")
        #expect(queue.next()?.text == "Routine")
        #expect(queue.next() == nil)
    }

    @Test func clearingTheQueuePreventsLaterPresentation() {
        var queue = CarPlayAlertQueue()
        queue.enqueue(urgent: true) { "Help" }
        queue.removeAll()
        #expect(queue.next() == nil)
    }

    @Test func withdrawnAlertsDoNotReturnWhenAnItemReappears() {
        var current: String? = "Help"
        var queue = CarPlayAlertQueue()
        queue.enqueue(urgent: true) { current }
        current = nil
        queue.revalidate()
        current = "Help again"
        #expect(queue.next() == nil)
    }
}
