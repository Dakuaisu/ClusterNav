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
    @ObservationIgnored private var crashHaptics = WatchCrashHapticState()

    init() {
        connection.onMessage = { [weak self] in self?.receive($0) }
        connection.onReachability = { [weak self] in self?.reachable = $0 }
        connection.onFailure = { [weak self] id in
            guard let self, snapshot?.currentCrash(at: Date())?.id == id else { return }
            actionMessage = "Couldn't reach the phone. Check when safe."
        }
        connection.start()
    }

    func okay(_ id: UUID) {
        let now = Date()
        guard snapshot?.currentCrash(at: now)?.id == id else {
            actionMessage = "Phone status is out of date. Check when safe."
            return
        }
        if connection.sendOkay(WatchOkay(incident: id, sentAt: now)) {
            actionMessage = "Request sent. Check phone when safe."
        } else {
            actionMessage = "Phone not reachable. Check when safe."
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
        let incident = pattern == .crash ? snapshot?.currentCrash(at: Date())?.id : nil
        let session = pattern == .crash ? navigation.activeSessionID : nil
        let ride = pattern == .crash ? snapshot?.scope?.session : nil
        if pattern == .crash {
            guard let incident, session != nil, crashHaptics.begin(incident) else { return }
        }
        for pulse in pattern.pulses {
            if pulse.delay == .zero {
                playPulse(pulse.haptic)
            } else if let incident, let session {
                Task { @MainActor [weak self] in
                    do { try await Task.sleep(for: pulse.delay) } catch { return }
                    guard let self, snapshot?.crashHapticIsCurrent(incident, navigationActive: navigation.isActive,
                                                                   expectedSession: session, currentSession: navigation.activeSessionID,
                                                                   expectedRide: ride,
                                                                   at: Date()) == true else { return }
                    playPulse(pulse.haptic)
                }
            }
        }
    }

    private func playPulse(_ pattern: WatchHaptic) {
        let type: WKHapticType = switch pattern {
        case .leftTurn: .navigationLeftTurn
        case .rightTurn: .navigationRightTurn
        case .maneuver: .navigationGenericManeuver
        case .notification: .notification
        case .failure: .failure
        case .success: .success
        case .crash: .failure
        }
        WKInterfaceDevice.current().play(type)
    }
}
