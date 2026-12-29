import Foundation

enum RouteRequestFailure: Error, Equatable {
    /// No two-wheeler route here; car routing is never substituted.
    case noTwoWheelerRoute
    case noRoute
    /// Why there is no way there, in Apple's own words or for the offline map: a closed pass, an island, too far from any road.
    case unreachable(String)
    case network
    case throttled
    case quotaExceeded
    case keyNotAuthorized
    case locationUnavailable
    case cancelled
    /// Took longer than the 30-second limit for one route calculation.
    case timedOut
    /// Every way there uses a road the rider said is blocked.
    case blocked
    /// No connection, and no offline map on the phone covers the trip.
    case noOfflineMap
    case other(String)

    var message: String {
        switch self {
        case .noTwoWheelerRoute: "No two-wheeler route found. Two-wheeler routing may be unavailable here; car routing is not used instead."
        case .noRoute: "No route found to this destination."
        case .unreachable(let reason): "No route found. \(reason)"
        case .network: "Network error. Try again when you have signal."
        case .throttled: "Too many route requests in a short time. Wait a minute and try again."
        case .quotaExceeded: "Google quota exceeded. Navigation stays off to avoid charges."
        case .keyNotAuthorized: "The Google API key is not authorised for the Navigation SDK."
        case .locationUnavailable: "Current location unavailable. Check Location permission and GPS signal."
        case .cancelled: "Finding a route was interrupted. Try again."
        case .timedOut: "Finding a route took too long. Try again."
        case .blocked: "No way round the blocked road was found from here. If you turn back, another route is looked for."
        case .noOfflineMap: "No signal, and the offline maps on this phone don't cover this trip. Try again with signal, or download the area in Offline maps."
        case .other(let detail): "Route failed (\(detail))."
        }
    }
}
