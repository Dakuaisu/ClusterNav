import Foundation
import Observation
import WatchKit

@MainActor
@Observable
final class WatchCompanionModel {
    let navigation = WatchNavigationSession()
    private(set) var snapshot: WatchSnapshot?
    private(set) var reachable = false
    private(set) var actionMessage: String?
    @ObservationIgnored private let connection = WatchConnection()
    @ObservationIgnored private var inbox = WatchInbox()

    init() {
        connection.onMessage = { [weak self] in self?.receive($0) }
        connection.onReachability = { [weak self] in self?.reachable = $0 }
        connection.onFailure = { [weak self] id in
            guard let self, snapshot?.currentCrash(at: Date())?.id == id else { return }
            actionMessage = "Could not reach the phone. Check the phone."
        }
        connection.start()
    }

    func okay(_ id: UUID) {
        let now = Date()
        guard snapshot?.currentCrash(at: now)?.id == id else {
            actionMessage = "Phone status is out of date. Check the phone."
            return
        }
        if connection.sendOkay(WatchOkay(incident: id, sentAt: now)) {
            actionMessage = "Request sent. Check the phone."
        } else {
            actionMessage = "Phone not reachable. Check the phone."
        }
    }

    func handle(_ task: WKWatchConnectivityRefreshBackgroundTask) {
        connection.handle(task)
    }

    private func receive(_ message: WatchMessage) {
        let previous = inbox.snapshot
        let cue = inbox.receive(message, at: Date())
        snapshot = inbox.snapshot
        if previous?.crash?.id != snapshot?.crash?.id { actionMessage = nil }
        if previous?.scope != nil, snapshot?.scope == nil { navigation.stop() }
        guard let cue else { return }
        if cue == .stopped { navigation.stop() }
        if let pattern = cue.haptic(navigationActive: navigation.isActive) { play(pattern) }
    }

    private func play(_ pattern: WatchHaptic) {
        let type: WKHapticType = switch pattern {
        case .leftTurn: .navigationLeftTurn
        case .rightTurn: .navigationRightTurn
        case .maneuver: .navigationGenericManeuver
        case .notification: .notification
        case .failure: .failure
        case .success: .success
        }
        WKInterfaceDevice.current().play(type)
    }
}
