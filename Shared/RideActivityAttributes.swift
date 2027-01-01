import ActivityKit
import Foundation

/// Lock Screen / Dynamic Island content for an active ride. Shared by the app and
/// the widget extension; carries display text only, never coordinates.
struct RideActivityAttributes: ActivityAttributes {
    /// Which buttons to show.
    struct Actions: Codable, Hashable {
        var blocksRoad: Bool
        /// A random number standing for the stop, not a place.
        var skipsStop: UUID?
    }

    struct ContentState: Codable, Hashable {
        /// SF Symbol name for the next maneuver.
        var symbol: String
        /// Large text: distance to the turn, or a status such as "Rerouting…".
        var headline: String
        /// Road name or a short instruction.
        var detail: String
        var arrival: Date?
        var remaining: String
        var warning: Bool
        /// Set for a ride without a destination: when it began, so the time ticks by itself.
        var since: Date? = nil
        var actions: Actions? = nil
        /// Set once the ride leads somewhere else than where the activity began.
        var destination: String? = nil
        /// Nil when that isn't known, as in what an older version left on the screen.
        var bikeConnected: Bool? = nil
        var medicalLine: String? = nil

        /// Shown once the position behind the content has expired: never a direction.
        static let stale = ContentState(symbol: "exclamationmark.triangle", headline: "Guidance unavailable",
                                        detail: "Stop safely · Open ClusterNav when parked", arrival: nil, remaining: "", warning: true)

        /// What to show when the app has stopped updating: a turn must never outlive its
        /// position, and a ride without one must not look as if it were still counted.
        var expired: ContentState {
            var state: ContentState
            if let since {
                state = ContentState(symbol: "exclamationmark.triangle", headline: "No updates", detail: "Open ClusterNav when parked",
                                     arrival: nil, remaining: "", warning: true, since: since)
            } else {
                state = .stale
            }
            state.medicalLine = medicalLine
            return state
        }
    }

    var destination: String
}

/// iOS 17 has no motorcycle.
enum BikeSymbol {
    static var filled: String {
        if #available(iOS 18.0, *) { "motorcycle.fill" } else { "bicycle" }
    }

    static var outline: String {
        if #available(iOS 18.0, *) { "motorcycle" } else { "bicycle" }
    }
}
