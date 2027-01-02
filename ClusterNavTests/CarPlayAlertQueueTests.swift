import Foundation
import RideCore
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

    @Test func endingGuidanceKeepsOnlyTheCurrentQueuedSOS() {
        var call: String? = "Ravi needs help"
        var queue = CarPlayAlertQueue()
        queue.enqueue(urgent: true) { "Sharp bend" }
        queue.enqueueGroupSOS { call }
        queue.enqueue(urgent: false) { "Traffic ahead" }
        queue.endGuidance()
        call = "Ravi S needs help"
        #expect(queue.next()?.text == "Ravi S needs help")
        #expect(queue.next() == nil)
    }

    @Test func endingGuidanceDoesNotDismissADisplayedSOS() {
        var call: String? = "Ravi needs help"
        var queue = CarPlayAlertQueue()
        queue.enqueueGroupSOS { call }
        #expect(queue.next()?.text == "Ravi needs help")
        let dismiss = queue.endGuidance()
        #expect(!dismiss)
        queue.interruptCurrent()
        call = "Ravi S needs help"
        #expect(queue.next()?.text == "Ravi S needs help")
        #expect(queue.next() == nil)
    }

    @Test func aWithdrawnSOSIsNotPresentedAfterGuidanceEnds() {
        var call: String? = "Ravi needs help"
        var queue = CarPlayAlertQueue()
        queue.enqueueGroupSOS { call }
        #expect(queue.next()?.text == "Ravi needs help")
        queue.endGuidance()
        call = nil
        queue.revalidate()
        call = "A later call"
        #expect(queue.next() == nil)
    }

    @Test func anInterruptedSOSRemainsCurrentWhileAHigherPriorityAlertShows() {
        var call: String? = "Ravi needs help"
        var queue = CarPlayAlertQueue()
        queue.enqueueGroupSOS { call }
        #expect(queue.next()?.text == "Ravi needs help")
        queue.interruptCurrent()
        call = "Ravi S needs help"
        #expect(queue.next()?.text == "Ravi S needs help")
        queue.finishCurrent()
        #expect(queue.next() == nil)
    }

    @Test func revalidationIdentifiesAWithdrawnDisplayedSOS() {
        var call: String? = "Ravi needs help"
        var queue = CarPlayAlertQueue()
        queue.enqueueGroupSOS { call }
        #expect(queue.next()?.text == "Ravi needs help")
        call = nil
        let invalidated = queue.revalidate()
        #expect(invalidated)
        call = "A later call"
        queue.interruptCurrent()
        #expect(queue.next() == nil)
    }

    @Test func delayedDismissalSelectsCurrentCrashBeforeTheRetainedSOS() {
        let crash = CompanionCrashAlert(id: UUID(), text: "Crash alert")
        var queue = CarPlayAlertQueue()
        queue.enqueueGroupSOS { "Ravi needs help" }
        #expect(queue.next()?.text == "Ravi needs help")
        queue.endGuidance()
        queue.interruptCurrent()
        let first = CarPlayTemplateSurface.nextAlert(crash: crash, suppressed: nil, alerts: &queue)
        #expect(first?.id == crash.id)
        let second = CarPlayTemplateSurface.nextAlert(crash: nil, suppressed: nil, alerts: &queue)
        #expect(second?.text == "Ravi needs help")
    }

    @Test func delayedDismissalDoesNotSelectAWithdrawnCrashOrSOS() {
        var call: String? = "Ravi needs help"
        var queue = CarPlayAlertQueue()
        queue.enqueueGroupSOS { call }
        #expect(queue.next()?.text == "Ravi needs help")
        queue.endGuidance()
        call = nil
        queue.revalidate()
        let selected = CarPlayTemplateSurface.nextAlert(crash: nil, suppressed: nil, alerts: &queue)
        #expect(selected?.text == nil)
    }
}
