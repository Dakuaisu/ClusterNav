import Foundation
import Observation
import RideCore

/// What one observation established. Transport results and what the rider saw are
/// recorded separately: a write acknowledgement never counts as "the rider saw it".
enum SetupObservation: String, Codable, CaseIterable {
    case notRun, pass, fail, inconclusive

    var label: String {
        switch self {
        case .notRun: "Not checked"
        case .pass: "Pass"
        case .fail: "Fail"
        case .inconclusive: "Inconclusive"
        }
    }
}

/// Such as "iPhone17,3". Never the name its owner gave it.
enum PhoneModel {
    static let identifier: String = {
        if let simulated = ProcessInfo.processInfo.environment["SIMULATOR_MODEL_IDENTIFIER"] { return simulated }
        var system = utsname()
        uname(&system)
        return withUnsafeBytes(of: &system.machine) { String(decoding: $0.prefix { $0 != 0 }, as: UTF8.self) }
    }()
}

/// The evidence for one bike, tied to the app and calibration it was gathered with.
struct BikeCapabilityReport: Codable, Equatable {
    static let calibration = "n250-roundabout-2026-11-12"

    var appVersion: String
    var calibration: String
    var statusProfile: String?
    var date: Date
    /// Which dashboard, model and phone it was made with. Older reports don't say.
    var dashboard: String?
    var model: String?
    var osVersion: String?
    var phone: String?
    var gatt = SetupObservation.notRun
    var writeMode = ""
    var maximumWrite = 0
    /// Bytes accepted by the bike's Bluetooth (not proof of display).
    var clearTransport = SetupObservation.notRun
    var samples: [String: SetupObservation] = [:]
    /// The test arrow was seen before navigation was turned off.
    var arrowAppeared = SetupObservation.notRun
    var stopFrameVisual = SetupObservation.notRun
    var statusVisual = SetupObservation.notRun
    var reconnect = SetupObservation.notRun
    /// Answered after a ride, because a parked bike can't show them. The verdict, which is about a parked one, ignores them.
    var lockedPhone = SetupObservation.notRun
    var moving = SetupObservation.notRun

    /// Out of date when the app's calibration changed since, or it sends status packets that weren't there.
    /// What worked beside them works without them too.
    func isCurrent(statusProfile: GeneralStatusProfile?) -> Bool {
        calibration == Self.calibration && (statusProfile == nil || self.statusProfile == statusProfile?.rawValue)
    }

    private enum CodingKeys: String, CodingKey {
        case appVersion, calibration, statusProfile, date, gatt, writeMode, maximumWrite, clearTransport, samples,
             arrowAppeared, stopFrameVisual, statusVisual, reconnect, lockedPhone, moving, dashboard, model, osVersion, phone
    }

    init(appVersion: String, calibration: String, statusProfile: String? = nil, date: Date) {
        self.appVersion = appVersion
        self.calibration = calibration
        self.statusProfile = statusProfile
        self.date = date
    }

    /// Reports saved before the arrow-appeared step read it as not checked.
    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        appVersion = try c.decode(String.self, forKey: .appVersion)
        calibration = try c.decode(String.self, forKey: .calibration)
        statusProfile = try c.decodeIfPresent(String.self, forKey: .statusProfile)
        date = try c.decode(Date.self, forKey: .date)
        gatt = try c.decode(SetupObservation.self, forKey: .gatt)
        writeMode = try c.decode(String.self, forKey: .writeMode)
        maximumWrite = try c.decode(Int.self, forKey: .maximumWrite)
        clearTransport = try c.decode(SetupObservation.self, forKey: .clearTransport)
        samples = try c.decode([String: SetupObservation].self, forKey: .samples)
        arrowAppeared = try c.decodeIfPresent(SetupObservation.self, forKey: .arrowAppeared) ?? .notRun
        stopFrameVisual = try c.decode(SetupObservation.self, forKey: .stopFrameVisual)
        statusVisual = try c.decode(SetupObservation.self, forKey: .statusVisual)
        reconnect = try c.decode(SetupObservation.self, forKey: .reconnect)
        lockedPhone = try c.decodeIfPresent(SetupObservation.self, forKey: .lockedPhone) ?? .notRun
        moving = try c.decodeIfPresent(SetupObservation.self, forKey: .moving) ?? .notRun
        dashboard = try c.decodeIfPresent(String.self, forKey: .dashboard)
        model = try c.decodeIfPresent(String.self, forKey: .model)
        osVersion = try c.decodeIfPresent(String.self, forKey: .osVersion)
        phone = try c.decodeIfPresent(String.self, forKey: .phone)
    }

    /// What a rider can put into a public report: nothing that names them, their bike or a place. The keys are those of
    /// the form in .github/ISSUE_TEMPLATE/dashboard-report.yml.
    var shareText: String {
        struct Shared: Encodable {
            var format = 1
            var app: String
            var ios, phone, dashboard, model: String?
            var checked, calibration, statusPacket, writes: String
            var largestWrite: Int
            var link, clearBluetooth: SetupObservation
            var samples: [String: SetupObservation]
            var arrowSeen, clearSeen, statusSeen, reconnect, lockedPhone, moving: SetupObservation
            var result: String
        }
        let shared = Shared(app: appVersion, ios: osVersion, phone: phone, dashboard: dashboard, model: model,
                            checked: date.formatted(.iso8601.year().month().day()), calibration: calibration, statusPacket: statusProfile ?? "off",
                            writes: writeMode, largestWrite: maximumWrite, link: gatt, clearBluetooth: clearTransport,
                            samples: Dictionary(uniqueKeysWithValues: BikeSetupModel.samples.map { ($0.id, samples[$0.id] ?? .notRun) }),
                            arrowSeen: arrowAppeared, clearSeen: stopFrameVisual, statusSeen: statusVisual, reconnect: reconnect,
                            lockedPhone: lockedPhone, moving: moving, result: verdict)
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        return (try? encoder.encode(shared)).map { String(decoding: $0, as: UTF8.self) } ?? ""
    }

    var verdict: String {
        let visual = Array(samples.values) + [arrowAppeared, stopFrameVisual]
        if gatt == .fail || clearTransport == .fail || visual.contains(.fail) { return "Not compatible as tested" }
        if gatt == .pass, !visual.isEmpty, visual.allSatisfy({ $0 == .pass }), samples.count == BikeSetupModel.samples.count {
            return "Works as tested (parked)"
        }
        return "Inconclusive - some checks not done"
    }
}

/// Parked, ordered compatibility check for the bike the app is connected to. Uses
/// the existing connection and the fixed diagnostic frames only: no exploration,
/// no unknown channels, no firmware services.
@MainActor
@Observable
final class BikeSetupModel {
    enum Step: Int, CaseIterable {
        case parked, connect, link, clear, samples, stopFrame, status, reconnect, report

        var title: String {
            switch self {
            case .parked: "Park safely"
            case .connect: "Connect"
            case .link: "Bluetooth check"
            case .clear: "Clear the dashboard"
            case .samples: "Test directions"
            case .stopFrame: "Navigation off"
            case .status: "Phone status (optional)"
            case .reconnect: "Reconnect"
            case .report: "Report"
            }
        }
    }

    struct Sample: Identifiable, Sendable {
        let id: String
        let label: String
        let maneuver: Maneuver
        let metres: Int
    }

    nonisolated static let samples = [
        Sample(id: "left", label: "Left turn, 250 m", maneuver: .turnLeft, metres: 250),
        Sample(id: "right", label: "Right turn, 250 m", maneuver: .turnRight, metres: 250),
        Sample(id: "straight", label: "Straight, 1.2 km", maneuver: .straight, metres: 1_200),
        Sample(id: "arrival", label: "Destination reached", maneuver: .arrival, metres: 0),
    ]

    static let reportForm = URL(string: "https://github.com/Dakuaisu/ClusterNav/issues/new?template=dashboard-report.yml")!

    private(set) var step: Step = .parked
    private(set) var report: BikeCapabilityReport
    private(set) var message: String?
    /// The wizard's own clear, judged only by its own answer.
    private(set) var clearRequest: Int?
    private(set) var arrowShown = false
    private(set) var stopFrameRequested = false
    private(set) var saved: [String: BikeCapabilityReport] = [:]
    @ObservationIgnored private var checkedBike: UUID?

    @ObservationIgnored weak var host: AppModel?
    @ObservationIgnored private let file: RecordFile<[String: BikeCapabilityReport]>
    @ObservationIgnored private let appVersion: String
    @ObservationIgnored private let osVersion: String
    @ObservationIgnored private let phone: String

    init(directory: URL, appVersion: String, osVersion: String = ProcessInfo.processInfo.operatingSystemVersionString,
         phone: String = PhoneModel.identifier) {
        file = RecordFile(directory: directory, name: "bike-reports.json", schemaVersion: 1, maxBytes: 64 * 1_024)
        self.appVersion = appVersion
        self.osVersion = osVersion
        self.phone = phone
        report = BikeCapabilityReport(appVersion: appVersion, calibration: BikeCapabilityReport.calibration, date: Date())
        saved = (try? file.load()) ?? [:]
    }

    func savedReport(for bike: UUID?) -> BikeCapabilityReport? {
        bike.flatMap { saved[$0.uuidString] }
    }

    func begin() {
        checkedBike = host?.bike.rememberedBikeID
        report = BikeCapabilityReport(appVersion: appVersion, calibration: BikeCapabilityReport.calibration,
                                      statusProfile: host?.statusProfile?.rawValue, date: Date())
        message = nil
        clearRequest = nil
        arrowShown = false
        stopFrameRequested = false
        step = .parked
    }

    func appeared() {
        if step == .parked || (checkedBike != nil && checkedBike != host?.bike.rememberedBikeID) { begin() }
    }

    func disappeared() {
        host?.stopTestFrame()
    }

    func restart() {
        disappeared()
        begin()
    }

    /// Moves on; refused while a required observation is missing.
    func next() {
        guard let host else { return }
        message = nil
        switch step {
        case .parked:
            if let reason = host.diagnosticsLockReason { return message = reason }
        case .connect:
            guard host.bike.state.isReady else { return message = "Connect to the bike on the Bike tab first." }
            if case .ready(let info) = host.bike.state {
                checkedBike = host.bike.rememberedBikeID
                report.gatt = .pass
                report.writeMode = info.navigationWriteMode == .withResponse ? "acknowledged" : "unacknowledged"
                report.maximumWrite = info.maximumWriteLength
                report.statusProfile = host.statusProfile?.rawValue
                report.dashboard = host.bike.profile.id.rawValue
                report.model = host.bike.checkedModel
                (report.osVersion, report.phone) = (osVersion, phone)
            }
        case .link:
            break
        case .clear:
            refreshClear()
            guard report.clearTransport != .notRun else {
                return message = clearRequest == nil ? "Send the clear first." : "Waiting for the bike to answer the clear."
            }
        case .samples:
            guard Self.samples.allSatisfy({ (report.samples[$0.id] ?? .notRun) != .notRun }) else {
                return message = "Record what the dashboard showed for every sample."
            }
        case .stopFrame:
            guard report.arrowAppeared != .notRun else { return message = "Show the arrow and say whether you saw it." }
            guard report.arrowAppeared != .pass || report.stopFrameVisual != .notRun else {
                return message = "Turn navigation off and record whether the arrow disappeared."
            }
            host.stopTestFrame()
        case .status, .reconnect:
            break
        case .report:
            return
        }
        if let following = Step(rawValue: step.rawValue + 1) { step = following }
        if step == .report { save() }
    }

    /// Requests a brand-new clear and records only what Bluetooth says about that one.
    func sendClear() {
        guard let host, allowed(host) else { return }
        report.clearTransport = .notRun
        clearRequest = host.requestFreshClear()
        if clearRequest == nil { message = "The clear couldn't be sent." }
        refreshClear()
    }

    /// Something was answered, or the link ended: it may be what the rider is waiting for.
    func linkSpoke() {
        if step == .clear, clearRequest != nil, report.clearTransport == .notRun { refreshClear() }
    }

    /// Reads the outcome of the wizard's own clear, once the bike has answered it.
    func refreshClear() {
        guard let host, let clearRequest, let outcome = host.clearRequestOutcome(clearRequest) else { return }
        switch outcome {
        case .linkDown:
            self.clearRequest = nil
            message = "The bike disconnected before it answered. Connect it and clear again."
        case .clearTransportAcknowledged:
            report.clearTransport = .pass
            message = nil
        case .clearHandedOffWithoutResponse:
            report.clearTransport = .inconclusive
            message = "Sent, not confirmed. This bike doesn't confirm writes, so delivery is unconfirmed."
        default:
            report.clearTransport = .fail
        }
    }

    func send(_ sample: Sample) {
        guard let host, allowed(host) else { return }
        host.sendTestFrame(sample.maneuver, stepMetres: sample.metres)
    }

    func observe(_ sample: Sample, _ observation: SetupObservation) {
        report.samples[sample.id] = observation
    }

    /// Step one of the navigation-off check: show an arrow and leave it up while the rider answers.
    func showArrow() {
        guard let host, allowed(host) else { return }
        host.sendTestFrame(.turnRight, stepMetres: 300, for: .seconds(60))
        arrowShown = true
        stopFrameRequested = false
        report.arrowAppeared = .notRun
        report.stopFrameVisual = .notRun
    }

    func observeArrow(_ observation: SetupObservation) {
        report.arrowAppeared = observation
        if observation != .pass, report.stopFrameVisual == .notRun { report.stopFrameVisual = .inconclusive }
    }

    /// Step two, only after the rider saw the arrow: turn navigation off.
    func turnNavigationOff() {
        guard let host, allowed(host), report.arrowAppeared == .pass else {
            message = "First confirm the arrow appeared."
            return
        }
        message = host.clearTestFrame()
        stopFrameRequested = message == nil
        if stopFrameRequested { report.stopFrameVisual = .notRun }
    }

    func observeStopFrame(_ observation: SetupObservation) {
        guard report.arrowAppeared == .pass, stopFrameRequested else { return }
        report.stopFrameVisual = observation
    }

    func observeStatus(_ observation: SetupObservation) {
        report.statusVisual = observation
        report.statusProfile = host?.statusProfile?.rawValue
    }

    func observeReconnect(_ observation: SetupObservation) {
        report.reconnect = observation
    }

    /// What the rider saw on the road, kept with the parked check of the same app version, dashboard and model.
    func observeRoad(for bike: UUID?, lockedPhone: SetupObservation? = nil, moving: SetupObservation? = nil) {
        message = nil
        readAgain()
        guard let bike, var answered = saved[bike.uuidString] else { return }
        guard answered.appVersion == appVersion else {
            return message = "This check was made with another version of the app. Check the bike again first."
        }
        if let link = host?.bike, answered.dashboard ?? link.profile.id.rawValue != link.profile.id.rawValue
            || answered.model ?? link.checkedModel != link.checkedModel {
            return message = "This check was made for another dashboard or model. Check the bike again first."
        }
        answered.lockedPhone = lockedPhone ?? answered.lockedPhone
        answered.moving = moving ?? answered.moving
        if step == .report, checkedBike == bike { (report.lockedPhone, report.moving) = (answered.lockedPhone, answered.moving) }
        keep(answered, for: bike)
    }

    func forget(_ bike: UUID) {
        readAgain()
        saved[bike.uuidString] = nil
        try? file.replace(with: saved)
    }

    /// If the reports couldn't be opened at the start, or those of other bikes would be lost.
    private func readAgain() {
        if file.isUnavailable { saved = (try? file.load()) ?? saved }
    }

    private func allowed(_ host: AppModel) -> Bool {
        if let reason = host.diagnosticsLockReason {
            message = reason
            return false
        }
        guard host.bike.state.isReady else {
            message = "Bike not connected."
            return false
        }
        return true
    }

    private func save() {
        guard let bike = host?.bike.rememberedBikeID else { return }
        report.date = Date()
        readAgain()
        keep(report, for: bike)
    }

    private func keep(_ report: BikeCapabilityReport, for bike: UUID) {
        var updated = saved
        updated[bike.uuidString] = report
        do {
            try file.replace(with: updated)
            saved = updated
        } catch {
            message = "The report couldn't be saved on this phone."
        }
    }
}
