import Foundation

@MainActor
protocol CrashNotificationBackend: AnyObject {
    func register(_ completion: @escaping @MainActor @Sendable (Bool) -> Void)
    func schedule(_ incident: UUID, completion: @escaping @MainActor @Sendable (Bool) -> Void)
    func remove(_ incident: UUID)
}

@MainActor
final class CrashNotificationGate {
    private enum Registration { case waiting, ready, failed }
    private weak var backend: (any CrashNotificationBackend)?
    private let timers: RideTimers
    private var registration = Registration.waiting
    private var active: Set<UUID> = []
    private var waiting: [UUID] = []
    private var timeout: TimerToken?
    private var attempt = 0
    var onFailure: ((UUID) -> Void)?

    init(backend: any CrashNotificationBackend, timers: RideTimers) {
        self.backend = backend
        self.timers = timers
        register()
    }

    private func register() {
        registration = .waiting
        attempt += 1
        backend?.register { [weak self, attempt] ready in
            guard let self, self.attempt == attempt else { return }
            registered(ready)
        }
    }

    func post(_ incident: UUID) {
        guard active.insert(incident).inserted else { return }
        if registration == .failed { register() }
        switch registration {
        case .waiting:
            waiting.append(incident)
            if timeout == nil { timeout = timers.schedule(after: .seconds(10)) { [weak self] in self?.registered(false) } }
        case .ready: schedule(incident)
        case .failed: onFailure?(incident)
        }
    }

    func clear(_ incident: UUID) {
        active.remove(incident)
        waiting.removeAll { $0 == incident }
        if waiting.isEmpty { timeout?.cancel(); timeout = nil }
        backend?.remove(incident)
    }

    private func registered(_ success: Bool) {
        guard registration == .waiting else { return }
        timeout?.cancel()
        timeout = nil
        registration = success ? .ready : .failed
        let pending = waiting
        waiting = []
        for incident in pending where active.contains(incident) {
            if success { schedule(incident) } else { onFailure?(incident) }
        }
    }

    private func schedule(_ incident: UUID) {
        guard let backend else { onFailure?(incident); return }
        backend.schedule(incident) { [weak self] success in
            guard let self else { return }
            guard active.contains(incident) else { self.backend?.remove(incident); return }
            if !success { onFailure?(incident) }
        }
    }
}
