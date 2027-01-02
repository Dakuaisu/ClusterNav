import Foundation
import Observation
import RideCore

@MainActor
@Observable
final class CrashTraceRecorder {
    private struct Entry {
        let sample: CrashMotionSample
        let altitude: Double?
    }
    private static let key = "crashMotionTraceEnabled"
    private static let limit = 128
    private(set) var enabled: Bool
    @ObservationIgnored var onEnabledChange: (() -> Void)?
    private(set) var sampleCount = 0
    private(set) var hasTrace = false
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private var recent: [Entry] = []
    @ObservationIgnored private var captured: [Entry] = []
    @ObservationIgnored private var lastMeasured: MonotonicInstant?
    @ObservationIgnored private var receivedCount = 0
    @ObservationIgnored private var maximumGap = 0.0
    @ObservationIgnored private var altitude: (value: Double, measuredAt: MonotonicInstant)?
    @ObservationIgnored private var peakTime: MonotonicInstant?
    @ObservationIgnored private var captureUntil: MonotonicInstant?

    init(defaults: UserDefaults) {
        self.defaults = defaults
        enabled = defaults.bool(forKey: Self.key)
    }

    func setEnabled(_ on: Bool) {
        guard enabled != on else { return }
        enabled = on
        onEnabledChange?()
        defaults.set(on, forKey: Self.key)
        if !on {
            recent = []
            captured = []
            lastMeasured = nil
            receivedCount = 0
            maximumGap = 0
            altitude = nil
            peakTime = nil
            captureUntil = nil
            sampleCount = 0
            hasTrace = false
        }
    }

    func endMonitoring() {
        lastMeasured = nil
        altitude = nil
        captureUntil = nil
    }

    func record(_ sample: CrashMotionSample, at now: MonotonicInstant) {
        guard enabled, sample.measuredAt <= now, now.duration(since: sample.measuredAt) < CrashTuning().maximumMotionAge,
              lastMeasured.map({ sample.measuredAt > $0 }) ?? true else { return }
        if let lastMeasured { maximumGap = max(maximumGap, sample.measuredAt.duration(since: lastMeasured).seconds) }
        lastMeasured = sample.measuredAt
        receivedCount += 1
        if !hasTrace { hasTrace = true }
        let height = altitude.flatMap {
            sample.measuredAt >= $0.measuredAt && sample.measuredAt.duration(since: $0.measuredAt) < .seconds(5) ? $0.value : nil
        }
        let entry = Entry(sample: sample, altitude: height)
        recent.append(entry)
        if recent.count > Self.limit { recent.removeFirst(recent.count - Self.limit) }
        if let until = captureUntil {
            if sample.measuredAt <= until {
                captured.append(entry)
                if captured.count > Self.limit { captured.removeFirst(captured.count - Self.limit) }
                sampleCount = captured.count
            } else {
                captureUntil = nil
            }
        }
    }

    func recordAltitude(_ value: Double, measuredAt: MonotonicInstant, at now: MonotonicInstant) {
        guard enabled, value.isFinite, measuredAt <= now, now.duration(since: measuredAt) < .seconds(5),
              altitude.map({ measuredAt > $0.measuredAt }) ?? true else { return }
        altitude = (value, measuredAt)
    }

    func peak(at instant: MonotonicInstant) {
        guard enabled else { return }
        let tuning = CrashTuning()
        let before: Duration = .zero - tuning.beforeImpact
        let start = instant + before
        let end = instant + tuning.afterImpact
        peakTime = instant
        captured = recent.filter { $0.sample.measuredAt >= start && $0.sample.measuredAt <= end }
        sampleCount = captured.count
        captureUntil = (recent.last?.sample.measuredAt ?? start) < end ? end : nil
    }

    func export() -> String? {
        guard enabled else { return nil }
        let entries = captured.isEmpty ? recent : captured
        guard let reference = peakTime ?? entries.first?.sample.measuredAt, !entries.isEmpty else { return nil }
        let gap = String(format: "%.3f", locale: Locale(identifier: "en_US_POSIX"), maximumGap)
        let summary = "# samples_received=\(receivedCount),maximum_gap_seconds=\(gap),reference=\(peakTime == nil ? "first_sample" : "candidate_peak")"
        let header = "seconds_from_reference,total_x_g,total_y_g,total_z_g,gravity_x_g,gravity_y_g,gravity_z_g,rotation_x,rotation_y,rotation_z,relative_altitude_m"
        let rows = entries.map { entry in
            let sample = entry.sample
            let values = [sample.measuredAt.duration(since: reference).seconds,
                          sample.totalAccelerationG.x, sample.totalAccelerationG.y, sample.totalAccelerationG.z,
                          sample.gravityG.x, sample.gravityG.y, sample.gravityG.z,
                          sample.rotationRadians.x, sample.rotationRadians.y, sample.rotationRadians.z]
            let fields = values.map { String(format: "%.3f", locale: Locale(identifier: "en_US_POSIX"), $0) }
            let height = entry.altitude.map { String(format: "%.3f", locale: Locale(identifier: "en_US_POSIX"), $0) } ?? ""
            return (fields + [height]).joined(separator: ",")
        }
        return ([summary, header] + rows).joined(separator: "\n") + "\n"
    }
}
