import Foundation
import Observation
import RideCore

enum CrashIncidentPhase: Equatable {
    case countdown, emergency, rehearsalFinished
}

struct CrashIncident: Identifiable, Equatable {
    let id: UUID
    let rehearsal: Bool
    let deadline: MonotonicInstant
    var remainingSeconds: Int
    var phase: CrashIncidentPhase
    var helpRequested = false
}

@MainActor
@Observable
final class CrashWatch {
    static let countdown: Duration = .seconds(30)
    static func crossedMilestone(from previous: Int, to seconds: Int) -> Bool {
        seconds > 0 && [20, 10, 5].contains { previous > $0 && seconds <= $0 }
    }
    private static let enabledKey = "crashDetectionEnabled"
    private(set) var enabled: Bool
    private(set) var monitoring = false
    private(set) var motionStatus: CrashMotionStatus
    private(set) var notificationsAllowed: Bool?
    private(set) var notificationProblem: String?
    private(set) var incident: CrashIncident?
    var confirmingAllClear: UUID?
    @ObservationIgnored var onAlarmChange: ((Bool) -> Void)?
    private(set) var rideActive = false
    let trace: CrashTraceRecorder
    @ObservationIgnored var onChange: (() -> Void)?
    @ObservationIgnored var onPeak: ((CrashPeak) -> Void)?
    @ObservationIgnored private let clock: RideClock
    @ObservationIgnored private let timers: RideTimers
    @ObservationIgnored private let motion: any CrashMotionClient
    @ObservationIgnored private let notifications: any CrashNotificationClient
    @ObservationIgnored private let alarm: any CrashAlarmClient
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let sendHelp: () -> UUID?
    @ObservationIgnored private let sendAllGood: (UUID) -> Void
    @ObservationIgnored private var detector = CrashDetector()
    @ObservationIgnored private var timer: TimerToken?
    @ObservationIgnored private var notificationIncident: UUID?
    @ObservationIgnored private var notificationRevision = 0
    @ObservationIgnored private var helpInFlight: UUID?
    @ObservationIgnored private var acknowledgedDuringHelp: UUID?
    @ObservationIgnored private var helpMembership: (incident: UUID, rider: UUID)?

    init(clock: RideClock, timers: RideTimers, motion: any CrashMotionClient,
         notifications: any CrashNotificationClient, alarm: any CrashAlarmClient, defaults: UserDefaults,
         sendHelp: @escaping () -> UUID?, sendAllGood: @escaping (UUID) -> Void) {
        self.clock = clock
        self.timers = timers
        self.motion = motion
        self.notifications = notifications
        self.alarm = alarm
        self.defaults = defaults
        self.sendHelp = sendHelp
        self.sendAllGood = sendAllGood
        trace = CrashTraceRecorder(defaults: defaults)
        enabled = defaults.bool(forKey: Self.enabledKey)
        motionStatus = motion.status
        motion.onSample = { [weak self] in self?.receive($0) }
        trace.onEnabledChange = { [weak self] in self?.updateAltitude() }
        updateAltitude()
        motion.onStatus = { [weak self] in self?.statusChanged($0) }
        notifications.onOkay = { [weak self] in self?.okay($0) }
        notifications.onFailure = { [weak self] id in
            guard let self, incident?.id == id else { return }
            notificationProblem = "Lock Screen notification unavailable."
            onChange?()
        }
    }

    var companionAlert: CompanionCrashAlert? {
        guard let incident, !incident.rehearsal else { return nil }
        let text = incident.phase == .countdown ? "Possible crash. Are you OK?"
            : "Possible crash. Check the phone for emergency options."
        return CompanionCrashAlert(id: incident.id, text: text)
    }

    var canRehearse: Bool { !rideActive && incident == nil }

    private func updateAltitude() {
        guard trace.enabled else { motion.onAltitude = nil; return }
        motion.onAltitude = { [weak self] value, measuredAt in
            guard let self, monitoring else { return }
            trace.recordAltitude(value, measuredAt: measuredAt, at: clock.now)
        }
    }

    func setEnabled(_ on: Bool) {
        guard enabled != on else { return }
        enabled = on
        defaults.set(on, forKey: Self.enabledKey)
        notificationRevision += 1
        let revision = notificationRevision
        if on {
            notifications.requestPermission { [weak self] allowed in
                guard let self, enabled, notificationRevision == revision else { return }
                notificationsAllowed = allowed
            }
        } else if let incident, !incident.rehearsal, incident.phase == .countdown {
            dismiss(incident)
        }
        updateMonitoring()
    }

    func setRideActive(_ active: Bool) {
        guard rideActive != active else { return }
        rideActive = active
        if active, let incident, incident.rehearsal { dismiss(incident) }
        updateMonitoring()
    }

    private func updateMonitoring() {
        let wanted = enabled && rideActive
        if wanted, !monitoring {
            detector.reset()
            monitoring = true
            motion.start()
        } else if !wanted, monitoring {
            monitoring = false
            motion.stop()
            trace.endMonitoring()
            detector.reset()
        }
    }

    func receive(_ fix: AdmittedFix) {
        guard monitoring else { return }
        handle(detector.accept(fix, at: clock.now))
    }

    private func receive(_ sample: CrashMotionSample) {
        guard monitoring else { return }
        trace.record(sample, at: clock.now)
        handle(detector.accept(sample, at: clock.now))
    }

    private func handle(_ events: [CrashDetector.Event]) {
        for event in events {
            switch event {
            case .peak(let peak):
                trace.peak(at: peak.measuredAt)
                onPeak?(peak)
            case .possibleCrash: possibleCrash()
            }
        }
    }

    func possibleCrash() {
        guard enabled, rideActive, incident == nil else { return }
        begin(rehearsal: false)
    }

    @discardableResult
    func rehearse() -> Bool {
        guard canRehearse else { return false }
        begin(rehearsal: true)
        return true
    }

    private func begin(rehearsal: Bool) {
        let id = UUID()
        notificationProblem = nil
        incident = CrashIncident(id: id, rehearsal: rehearsal, deadline: clock.now + Self.countdown,
                                 remainingSeconds: 30, phase: .countdown)
        if !rehearsal {
            notificationIncident = id
            notifications.post(incident: id)
        }
        guard incident?.id == id else { return }
        onAlarmChange?(true)
        alarm.start()
        announce(rehearsal: rehearsal)
        onChange?()
        schedule(id)
    }

    func okay(_ id: UUID, confirmed: Bool = false) {
        guard let incident, incident.id == id else { return }
        let needsAllGood = !incident.rehearsal && incident.phase == .emergency && incident.helpRequested
        if (needsAllGood || helpInFlight == id) && !confirmed {
            confirmingAllClear = id
            return
        }
        let rider = helpMembership.flatMap { $0.incident == id ? $0.rider : nil }
        if helpInFlight == id { acknowledgedDuringHelp = id }
        dismiss(incident)
        detector.reset()
        if needsAllGood, let rider { sendAllGood(rider) }
    }

    /// Only when the rider asks: a pothole and a red light after it can look like a crash.
    func requestHelp(_ id: UUID) {
        guard let current = incident, current.id == id, !current.rehearsal, current.phase == .emergency, !current.helpRequested else { return }
        helpInFlight = id
        let rider = sendHelp()
        helpInFlight = nil
        if acknowledgedDuringHelp == id {
            acknowledgedDuringHelp = nil
            if let rider { sendAllGood(rider) }
            return
        }
        guard var active = incident, active.id == id, active.phase == .emergency else { return }
        active.helpRequested = rider != nil
        helpMembership = rider.map { (incident: id, rider: $0) }
        incident = active
        onChange?()
    }

    func catchUp() {
        guard let incident, incident.phase == .countdown else { return }
        tick(incident.id)
    }

    func refreshMotionStatus() { statusChanged(motion.status) }

    func refreshNotificationStatus() {
        guard enabled else { return }
        notificationRevision += 1
        let revision = notificationRevision
        notifications.permissionStatus { [weak self] allowed in
            guard let self, enabled, notificationRevision == revision else { return }
            notificationsAllowed = allowed
        }
    }

    private func schedule(_ id: UUID) {
        timer?.cancel()
        guard let incident, incident.id == id, incident.phase == .countdown else { return }
        let left = incident.deadline.duration(since: clock.now)
        let delay = left - .seconds(incident.remainingSeconds - 1)
        timer = timers.schedule(after: max(.zero, delay)) { [weak self] in self?.tick(id) }
    }

    private func tick(_ id: UUID) {
        guard var current = incident, current.id == id, current.phase == .countdown else { return }
        let left = current.deadline.duration(since: clock.now).seconds
        if left <= 0 {
            current.remainingSeconds = 0
            current.phase = current.rehearsal ? .rehearsalFinished : .emergency
            incident = current
            timer?.cancel()
            timer = nil
            alarm.stop()
            onAlarmChange?(false)
            if !current.rehearsal {
                notifications.postEmergency(incident: id)
            }
            onChange?()
            return
        }
        let remaining = Int(ceil(left))
        if remaining != current.remainingSeconds {
            let milestone = Self.crossedMilestone(from: current.remainingSeconds, to: remaining)
            current.remainingSeconds = remaining
            incident = current
            alarm.pulse()
            if milestone {
                announce(rehearsal: current.rehearsal)
                onChange?()
            }
        }
        schedule(id)
    }

    private func dismiss(_ current: CrashIncident) {
        timer?.cancel()
        timer = nil
        if current.phase == .countdown { alarm.stop(); onAlarmChange?(false) }
        confirmingAllClear = nil
        if !current.rehearsal { clearNotification(current.id) }
        if helpMembership?.incident == current.id { helpMembership = nil }
        incident = nil
        onChange?()
    }

    private func clearNotification(_ id: UUID) {
        guard notificationIncident == id else { return }
        notificationIncident = nil
        notifications.clear(incident: id)
    }

    private func announce(rehearsal: Bool) {
        if rehearsal {
            alarm.announce(SpokenLine("This is a rehearsal. Tap I'm OK to stop it.", "Esto es un ensayo. Pulsa Estoy bien para detenerlo."))
        } else {
            alarm.announce(SpokenLine("Possible crash. Tap I'm OK to cancel the alert.", "Posible accidente. Pulsa Estoy bien para cancelar la alerta."))
        }
    }

    private func statusChanged(_ status: CrashMotionStatus) {
        motionStatus = status
        if status == .denied || status == .restricted || status == .unavailable {
            if monitoring {
                monitoring = false
                motion.stop()
                trace.endMonitoring()
                detector.reset()
            }
        } else if enabled, rideActive, !monitoring {
            updateMonitoring()
        }
    }
}
