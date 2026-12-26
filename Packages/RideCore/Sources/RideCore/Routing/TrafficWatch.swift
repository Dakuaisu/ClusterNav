import Foundation

/// Adds up how much slower the road ahead has become over many small checks, so a jam that
/// grows a little at a time is noticed too.
public struct TrafficWatch: Sendable, Equatable {
    static let worthSaying = 300.0

    private var last: (seconds: Double, metres: Double, at: MonotonicInstant)?
    private var added = 0.0

    public init() {}

    /// Seconds of new delay ahead, once there is enough of it to mention. It then counts afresh.
    public mutating func update(secondsLeft: Double, metresLeft: Double, at now: MonotonicInstant) -> Double? {
        guard secondsLeft.isFinite, metresLeft.isFinite else { return nil }
        defer { last = (secondsLeft, metresLeft, now) }
        guard let last, last.metres > 0 else { return nil }
        // Later overall, and longer than the same road needed before: a break for tea is only
        // the first, and an uneven road only the second.
        let later = now.duration(since: last.at).seconds + secondsLeft - last.seconds
        let slower = secondsLeft - last.seconds * metresLeft / last.metres
        if later > 0, slower > 0 { added += min(later, slower) }
        if later < 0, slower < 0 { added = max(0, added + max(later, slower)) }
        guard added >= Self.worthSaying else { return nil }
        defer { added = 0 }
        return added
    }

    public static func == (a: TrafficWatch, b: TrafficWatch) -> Bool {
        a.added == b.added && a.last?.seconds == b.last?.seconds && a.last?.metres == b.last?.metres && a.last?.at == b.last?.at
    }
}
