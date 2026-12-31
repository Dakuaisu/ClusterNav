/// Only in the build that project-watch.yml describes.
#if N250_WATCH
import Foundation
import OSLog
import WatchConnectivity

@MainActor
final class SystemWatchLink: NSObject, WatchLink, WCSessionDelegate {
    nonisolated private static let log = Logger(subsystem: "com.n250ride", category: "watch")
    var onOkay: ((WatchOkay) -> Void)?
    private var session: WCSession?
    private var latest: WatchSnapshot?

    override init() {
        super.init()
        guard WCSession.isSupported() else { return }
        let session = WCSession.default
        self.session = session
        session.delegate = self
        session.activate()
    }

    var isReachable: Bool {
        guard let session, session.activationState == .activated else { return false }
        return session.isPaired && session.isWatchAppInstalled && session.isReachable
    }

    func update(_ snapshot: WatchSnapshot) {
        latest = snapshot
        publishLatest()
    }

    func send(_ event: WatchEvent) {
        sendMessage(.event(event))
    }

    func sendSnapshot(_ snapshot: WatchSnapshot) {
        sendMessage(.snapshot(snapshot))
    }

    private func sendMessage(_ message: WatchMessage) {
        guard isReachable, let session else { return }
        do {
            let data = try JSONEncoder().encode(message)
            session.sendMessageData(data, replyHandler: nil) { _ in
                Self.log.error("Watch immediate message delivery failed")
            }
        } catch {
            Self.log.error("Watch immediate message encoding failed")
        }
    }

    private func publishLatest() {
        guard let session, session.activationState == .activated, session.isPaired,
              session.isWatchAppInstalled, let latest else { return }
        do {
            let data = try JSONEncoder().encode(WatchMessage.snapshot(latest))
            try session.updateApplicationContext(["message": data])
        } catch {
            Self.log.error("Watch state update failed")
        }
    }

    nonisolated func session(_ session: WCSession, activationDidCompleteWith state: WCSessionActivationState,
                             error: (any Error)?) {
        guard state == .activated else { return }
        Task { @MainActor [weak self] in self?.publishLatest() }
    }

    nonisolated func sessionDidBecomeInactive(_ session: WCSession) {}

    nonisolated func sessionDidDeactivate(_ session: WCSession) {
        Task { @MainActor [weak self] in self?.session?.activate() }
    }

    nonisolated func sessionWatchStateDidChange(_ session: WCSession) {
        Task { @MainActor [weak self] in self?.publishLatest() }
    }

    nonisolated func session(_ session: WCSession, didReceiveMessageData data: Data) {
        guard let message = try? JSONDecoder().decode(WatchMessage.self, from: data),
              case .okay(let okay) = message else { return }
        Task { @MainActor [weak self] in self?.onOkay?(okay) }
    }
}
#endif
