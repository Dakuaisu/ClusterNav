import CoreTelephony
import Foundation

/// The phone's mobile network as signal bars. iOS tells apps its kind but not its strength, so they say how well
/// maps and searches will load.
@MainActor
final class MobileNetwork {
    private static let interval: Duration = .seconds(3)
    private let now: () -> ContinuousClock.Instant
    private let technology: () -> String?
    private var last: (bars: Int, at: ContinuousClock.Instant)?

    init(now: @escaping () -> ContinuousClock.Instant = { .now }, technology: (() -> String?)? = nil) {
        self.now = now
        self.technology = technology ?? Self.phone()
    }

    private static func phone() -> () -> String? {
        let telephony = CTTelephonyNetworkInfo()
        return {
            let lines = telephony.serviceCurrentRadioAccessTechnology ?? [:]
            // With two SIMs, the one that is used for data.
            return technology(for: telephony.dataServiceIdentifier, lines: lines)
        }
    }

    static func technology(for identifier: String?, lines: [String: String]) -> String? {
        identifier.flatMap { lines[$0] } ?? lines.values.first
    }

    /// Asks iOS only every few seconds, though the dashboard is told more often.
    func bars() -> Int {
        let now = self.now()
        if let last, last.at.duration(to: now) < Self.interval { return last.bars }
        let bars = Self.bars(technology())
        last = (bars, now)
        return bars
    }

    static func bars(_ technology: String?) -> Int {
        switch technology {
        case nil: 0
        case CTRadioAccessTechnologyGPRS, CTRadioAccessTechnologyEdge, CTRadioAccessTechnologyCDMA1x: 1
        case CTRadioAccessTechnologyLTE, CTRadioAccessTechnologyNR, CTRadioAccessTechnologyNRNSA: 4
        default: 2
        }
    }
}
