import CoreTelephony
import Foundation

/// The phone's mobile network as signal bars. iOS tells apps its kind but not its strength, so they say how well
/// maps and searches will load.
@MainActor
final class MobileNetwork {
    private static let interval: TimeInterval = 3
    private let telephony = CTTelephonyNetworkInfo()
    private var last: (bars: Int, at: TimeInterval)?

    /// Asks iOS only every few seconds, though the dashboard is told more often.
    func bars() -> Int {
        let now = ProcessInfo.processInfo.systemUptime
        if let last, now - last.at < Self.interval { return last.bars }
        let lines = telephony.serviceCurrentRadioAccessTechnology ?? [:]
        // With two SIMs, the one that is used for data.
        let bars = Self.bars(telephony.dataServiceIdentifier.map { lines[$0] } ?? lines.values.first)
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
