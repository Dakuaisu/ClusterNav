import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
private final class FakeCrashNotificationBackend: CrashNotificationBackend {
    var registered: (@MainActor @Sendable (Bool) -> Void)?
    var completions: [UUID: @MainActor @Sendable (Bool) -> Void] = [:]
    var scheduled: [UUID] = []
    var removed: [UUID] = []
    func register(_ completion: @escaping @MainActor @Sendable (Bool) -> Void) { registered = completion }
    func schedule(_ incident: UUID, completion: @escaping @MainActor @Sendable (Bool) -> Void) {
        scheduled.append(incident)
        completions[incident] = completion
    }
    func remove(_ incident: UUID) { removed.append(incident) }
}

@MainActor
struct CrashNotificationGateTests {
    @Test func nextIncidentRetriesRegistrationAfterTimeout() {
        let backend = FakeCrashNotificationBackend(), timers = ManualRideTimers(clock: ManualClock())
        let gate = CrashNotificationGate(backend: backend, timers: timers)
        let first = UUID(), second = UUID()
        gate.post(first)
        let late = backend.registered
        timers.advance(by: .seconds(10))
        gate.clear(first)
        gate.post(second)
        late?(false)
        backend.registered?(true)
        #expect(backend.scheduled == [second])
    }

    @Test func anIncidentWaitsForCategoryRegistrationAndLateSchedulingIsRemoved() {
        let backend = FakeCrashNotificationBackend()
        let gate = CrashNotificationGate(backend: backend, timers: ManualRideTimers(clock: ManualClock()))
        let id = UUID()
        gate.post(id)
        #expect(backend.scheduled.isEmpty)
        backend.registered?(true)
        #expect(backend.scheduled == [id])
        gate.clear(id)
        backend.completions[id]?(true)
        #expect(backend.removed == [id, id])
    }

    @Test func registrationAndSchedulingFailuresAreReportedOnlyForCurrentIncidents() {
        let firstBackend = FakeCrashNotificationBackend()
        let first = CrashNotificationGate(backend: firstBackend, timers: ManualRideTimers(clock: ManualClock()))
        var failures: [UUID] = []
        first.onFailure = { failures.append($0) }
        let id = UUID()
        first.post(id)
        firstBackend.registered?(false)
        #expect(failures == [id] && firstBackend.scheduled.isEmpty)

        let secondBackend = FakeCrashNotificationBackend()
        let second = CrashNotificationGate(backend: secondBackend, timers: ManualRideTimers(clock: ManualClock()))
        second.onFailure = { failures.append($0) }
        secondBackend.registered?(true)
        let old = UUID(), current = UUID()
        second.post(old)
        second.clear(old)
        second.post(current)
        secondBackend.completions[old]?(false)
        secondBackend.completions[current]?(false)
        #expect(failures == [id, current])
    }

    @Test func stalledCategoryRegistrationReportsFailureWithoutPostingLate() {
        let backend = FakeCrashNotificationBackend()
        let timers = ManualRideTimers(clock: ManualClock())
        let gate = CrashNotificationGate(backend: backend, timers: timers)
        var failures: [UUID] = []
        gate.onFailure = { failures.append($0) }
        let id = UUID()
        gate.post(id)
        timers.advance(by: .seconds(10))
        #expect(failures == [id] && backend.scheduled.isEmpty)
        backend.registered?(true)
        #expect(backend.scheduled.isEmpty)
    }
}
