import Foundation
import WatchConnectivity
import WatchKit

// WatchConnectivity invokes delegates off-main; the lock protects work handed to the main actor.
private final class WatchDeliveryCounter: @unchecked Sendable {
    private let lock = NSLock()
    private var count = 0

    func begin() { lock.lock(); count += 1; lock.unlock() }
    func end() { lock.lock(); count -= 1; lock.unlock() }
    var isIdle: Bool { lock.lock(); defer { lock.unlock() }; return count == 0 }
}

@MainActor
final class WatchConnection: NSObject, WCSessionDelegate {
    var onMessage: ((WatchMessage) -> Void)?
    var onReachability: ((Bool) -> Void)?
    var onFailure: ((UUID) -> Void)?
    private var session: WCSession?
    private var pendingTasks: [WKWatchConnectivityRefreshBackgroundTask] = []
    private var activating = false
    private var pendingObservation: NSKeyValueObservation?
    nonisolated private let deliveries = WatchDeliveryCounter()

    func start() {
        guard session == nil, WCSession.isSupported() else { finishTasksIfReady(); return }
        let session = WCSession.default
        self.session = session
        session.delegate = self
        pendingObservation = session.observe(\.hasContentPending, options: [.new]) { [weak self] _, _ in
            Task { @MainActor [weak self] in self?.finishTasksIfReady() }
        }
        activating = true
        session.activate()
    }

    func handle(_ task: WKWatchConnectivityRefreshBackgroundTask) {
        pendingTasks.append(task)
        finishTasksIfReady()
    }

    func sendOkay(_ okay: WatchOkay) -> Bool {
        guard let session, session.activationState == .activated, session.isReachable,
              let data = try? JSONEncoder().encode(WatchMessage.okay(okay)) else { return false }
        let incident = okay.incident
        session.sendMessageData(data, replyHandler: nil) { [weak self] _ in
            Task { @MainActor [weak self] in self?.onFailure?(incident) }
        }
        return true
    }

    private func finishTasksIfReady() {
        guard !activating, deliveries.isIdle else { return }
        if let session, session.activationState == .activated, session.hasContentPending { return }
        let tasks = pendingTasks
        pendingTasks.removeAll()
        for task in tasks { task.setTaskCompletedWithSnapshot(false) }
    }

    nonisolated func session(_ session: WCSession, activationDidCompleteWith state: WCSessionActivationState,
                             error: (any Error)?) {
        deliveries.begin()
        let reachable = state == .activated && session.isReachable
        let data = state == .activated ? session.receivedApplicationContext["message"] as? Data : nil
        let message = data.flatMap { try? JSONDecoder().decode(WatchMessage.self, from: $0) }
        Task { @MainActor [weak self, deliveries] in
            defer { deliveries.end(); self?.finishTasksIfReady() }
            self?.activating = false
            self?.onReachability?(reachable)
            if let message { self?.onMessage?(message) }
        }
    }

    nonisolated func sessionReachabilityDidChange(_ session: WCSession) {
        let reachable = session.activationState == .activated && session.isReachable
        Task { @MainActor [weak self] in self?.onReachability?(reachable) }
    }

    nonisolated func session(_ session: WCSession, didReceiveApplicationContext context: [String: Any]) {
        deliveries.begin()
        let data = context["message"] as? Data
        let message = data.flatMap { try? JSONDecoder().decode(WatchMessage.self, from: $0) }
        Task { @MainActor [weak self, deliveries] in
            defer { deliveries.end(); self?.finishTasksIfReady() }
            if let message { self?.onMessage?(message) }
        }
    }

    nonisolated func session(_ session: WCSession, didReceiveMessageData data: Data) {
        deliveries.begin()
        let message = try? JSONDecoder().decode(WatchMessage.self, from: data)
        Task { @MainActor [weak self, deliveries] in
            defer { deliveries.end(); self?.finishTasksIfReady() }
            if let message { self?.onMessage?(message) }
        }
    }
}
