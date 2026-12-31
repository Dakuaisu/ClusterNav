import RideCore
import SwiftUI
import UIKit

/// Which engine a route came from. It decides what the app may do with it: see `PlannedCandidate.isAppleDerived`.
enum RouteSource: String, Codable, Sendable {
    case apple, onDevice, ownLine
}

/// One candidate route returned by a single request; choosing between them sends
/// no further requests.
struct RouteOption: Identifiable, Equatable, Sendable, Codable {
    let id: Int
    var name: String
    var distanceMetres: Double
    var expectedSeconds: Double
    var hasTolls: Bool
    var hasHighways: Bool
    /// See `Twistiness`; nil when unknown.
    var twistiness: Double? = nil
    /// Nil in files from older versions; read as Apple's.
    var source: RouteSource? = nil
}

/// Why a route is being calculated. Every reason goes through the same gate and
/// the same prepare/commit path.
enum RouteReason: String, Sendable, Equatable {
    case initial, manual, offRoute, recovery, nextLeg, replacement

    var keepsSession: Bool { self == .manual || self == .offRoute }
}

/// A saved line to ride instead of the provider's own route to the target.
struct FollowedRoute: Sendable, Equatable {
    let ref: SavedRouteRef
    let name: String
    let line: RouteLine
    var waypoints: [RouteWaypoint] = []
    /// Start at the nearest point of the line instead of its beginning.
    var joinsNearest = false
}

/// How to get to a saved route when directions to it aren't available.
struct RouteApproach: Sendable, Equatable {
    let metres: Double
    /// Degrees clockwise from north.
    let bearing: Double

    var compass: String { compass(in: .english) }

    func compass(in language: SpeechLanguage) -> String {
        let names = language == .spanish ? ["norte", "noreste", "este", "sureste", "sur", "suroeste", "oeste", "noroeste"]
            : ["north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west"]
        guard bearing.isFinite else { return names[0] }
        let eighth = Int((bearing.truncatingRemainder(dividingBy: 360) / 45).rounded())
        return names[(eighth + 8) % 8]
    }
}

/// One explicitly authorised calculation. `session`/`generation` are provisional:
/// they gain authority only when the owner commits the prepared route.
struct NavigationRouteRequest: Sendable {
    let operationID: UUID
    let session: SessionID
    let generation: RouteGeneration
    let target: Coordinate
    let title: String
    let preferences: RoutePreferences
    let reason: RouteReason
    let alternatives: Bool
    let fix: FixRequirement
    var follow: FollowedRoute? = nil
    /// Calculated earlier on this ride; used when directions can't be had now.
    var fallback: PlannedCandidate? = nil
    var avoiding: [BlockedRoad] = []
}

/// Process-local token for a calculated but inactive route. Deliberately not Codable.
struct PreparedRouteHandle: Hashable, Sendable {
    let id: UUID
}

struct PreparedRoute: Sendable {
    let handle: PreparedRouteHandle
    let options: [RouteOption]
    let origin: Coordinate
    var approach: RouteApproach? = nil
    /// The route was calculated earlier on this ride, not just now.
    var savedEarlier = false
    /// How much of a followed line would be left out by joining it at the nearest point, when that differs much.
    var nearestSkips: Double? = nil
}

/// A prepared route that gets there sooner than the one being ridden.
struct FasterRouteOffer: Equatable, Sendable {
    let handle: PreparedRouteHandle
    let option: RouteOption
    let savedSeconds: Double
    /// Where it leaves the route being ridden, along that route.
    let forkAlong: Double

    var minutes: Int { Int(savedSeconds / 60) }
}

struct RouteCheck: Equatable, Sendable {
    var offer: FasterRouteOffer?
    /// Time and distance left on the road being ridden, when that is known.
    var left: Left?

    struct Left: Equatable, Sendable {
        let seconds: Double
        let metres: Double
    }
}

/// Whether the rider is still where a prepared route starts.
enum StartCheck: Equatable, Sendable {
    case ready
    case noCurrentFix
    case movedFromOrigin(metres: Int)

    static let maxDisplacementMetres = 100.0
}

struct NavigationCapabilities: Sendable, Equatable {
    var prefersPaved = false
    static let none = NavigationCapabilities()
}

/// A live guidance source chosen at build time (Apple MapKit now, Google later).
/// Providers dispatch only requests the app has already authorised through
/// `RouteRequestGate`, and never retry on their own.
///
/// Preparation never touches the active route: a prepared route becomes active only
/// through `commitPreparedRoute`, which emits no snapshot, so the owner can switch
/// its session/generation before the first callback of the new route arrives.
@MainActor
protocol LiveNavigationProvider: AnyObject {
    var onSnapshot: ((NavigationSnapshot) -> Void)? { get set }
    var onLongPress: ((Coordinate) -> Void)? { get set }
    /// The rider left the route; the owner decides whether to request a new one.
    var onRerouteNeeded: (() -> Void)? { get set }
    /// Every accepted, genuinely new position while guiding.
    var onFix: ((AdmittedFix) -> Void)? { get set }
    /// The same position once more, after guidance has used it.
    var onFixHandled: ((AdmittedFix) -> Void)? { get set }
    /// A route tapped on the map. The owner decides whether this preview is still eligible for selection.
    var onPreviewRouteSelection: ((PreparedRouteHandle, RouteOption.ID) -> Void)? { get set }
    /// Whether the map now keeps the whole group in view.
    var onGroupViewChange: ((Bool) -> Void)? { get set }
    /// What the offline map may show, whenever that changes.
    var onOfflineSceneChange: ((OfflineMapScene) -> Void)? { get set }
    /// No engine can answer now: the phone has no connection and nothing on the phone can route.
    var isOffline: () -> Bool { get set }

    var name: String { get }
    /// Shown on the route preview, e.g. which vehicle profile the route uses.
    var routingLabel: String { get }
    var termsNotice: String { get }
    var termsAccepted: Bool { get }
    var sdkVersion: String? { get }
    /// One long-lived map view, never recreated by SwiftUI.
    var mapHostView: UIView { get }
    /// False when preparing a route would disturb the active one (then the owner
    /// refuses replacements while guiding).
    var supportsTransactionalReplacement: Bool { get }
    var capabilities: NavigationCapabilities { get }
    /// The newest accepted position, for ride health.
    var lastFix: AdmittedFix? { get }

    func requestTerms(completion: @escaping @MainActor (Bool) -> Void)
    func prepareRoute(_ request: NavigationRouteRequest,
                      completion: @escaping @MainActor (Result<PreparedRoute, RouteRequestFailure>) -> Void)
    /// Shows a prepared candidate on the map before guidance. No network request.
    func previewPrepared(_ handle: PreparedRouteHandle, option: RouteOption.ID) -> Bool
    /// The maneuvers of a prepared candidate in order, for a parked rehearsal. Empty
    /// when the provider can't list them. No network request.
    func rehearsalSteps(_ handle: PreparedRouteHandle, option: RouteOption.ID) -> [GuidanceStep]
    /// The line of a prepared candidate, from where the route starts. Empty when unknown.
    func routeLine(_ handle: PreparedRouteHandle, option: RouteOption.ID) -> [Coordinate]
    /// Waits briefly for a current position and compares it with the route's start.
    func checkStart(_ handle: PreparedRouteHandle, completion: @escaping @MainActor (StartCheck) -> Void)
    /// Makes a prepared route the active one. Synchronous and silent.
    func commitPreparedRoute(_ handle: PreparedRouteHandle, option: RouteOption.ID) -> Bool
    /// Abandons an in-flight calculation; its answer, if it still comes, is ignored.
    func cancelPreparation(_ operationID: UUID)
    /// Abandons a pending Start position check without answering it.
    func cancelStartCheck(_ handle: PreparedRouteHandle)
    func discardPrepared(_ handle: PreparedRouteHandle)
    /// Follow the rider, or show the whole route before guidance starts.
    func recenter()
    func setMapVisible(_ visible: Bool)
    /// The offline map is on screen in place of this provider's own, and needs the rider's position too.
    func setOfflineMapVisible(_ visible: Bool)
    /// The rider moved the offline map: it stays there until they re-centre it.
    func mapMovedByRider()
    func recenterOfflineMap()
    /// Space covered by panels floating over the map; framing stays clear of it.
    func setMapInsets(_ insets: UIEdgeInsets)
    func setFollowAnimations(_ enabled: Bool)
    /// Off, the map follows the rider at whatever zoom they leave it.
    func setZoomsWithSpeed(_ on: Bool)
    /// A step closer (negative) or further away on the map that follows the rider. False when the map can't take it now.
    func zoomMap(by steps: Int) -> Bool
    /// Applies to the route being ridden too.
    func setDrivingSide(_ side: DrivingSide)
    func startGuidance()
    /// After a route was committed during a ride: works out the direction on it from the position
    /// already known, if that one is still current.
    func guideFromLastFix()
    /// Follows the rider without a route: every accepted position reaches `onFix`, with the
    /// phone locked too, until `stop()`.
    func startRoaming()
    /// The ride has arrived: positions stop, but for what the map on screen and the group still need.
    func rest()
    func stop()
    /// Every accepted position goes to `handler`, riding or not and with the phone locked,
    /// until this is called with nil.
    func sharePositions(with handler: ((LocationSample) -> Void)?)
    func showGroup(_ markers: [GroupMarker], meeting: Coordinate?)
    func showHazards(_ pins: [HazardPin])
    func focusOnRider(_ id: UUID)
    func showWholeGroup()
    /// The line being ridden and how far along it the rider is.
    var riddenLine: (line: RouteLine, along: Double)? { get }
    /// The calculated route being ridden, nil when it follows a saved line.
    var heldRoute: PlannedCandidate? { get }
    /// Calculates a later leg while there is a connection. Leaves everything else alone.
    func calculateLeg(from: Coordinate, to: Coordinate, preferences: RoutePreferences,
                      completion: @escaping @MainActor (PlannedCandidate?) -> Void)
    func cancelLegCalculation()
    /// Looks once more for a clearly twistier way than those of a prepared route, and adds it to them.
    func findTwistierRoute(_ handle: PreparedRouteHandle, completion: @escaping @MainActor (RouteOption?) -> Void)
    func cancelTwistierSearch()
    /// Asks how the road being ridden is doing, and corrects its arrival time. It stays the active route.
    func checkRoute(_ request: NavigationRouteRequest, secondsLeft: Double,
                    completion: @escaping @MainActor (RouteCheck) -> Void)
    /// Makes it the active route from where the rider is now. Synchronous and silent.
    func commitFasterRoute(_ offer: FasterRouteOffer) -> Bool
    /// A guess at the next turn from the last speed on the route, for a gap in GPS.
    func estimate(at instant: MonotonicInstant) -> GuidanceEstimate?
    /// A bend close ahead that the current speed doesn't suit.
    var sharpBend: SharpBend? { get }
    /// Set while guiding towards a route without directions to it.
    var approach: RouteApproach? { get }
}

struct ProviderMapHost: UIViewRepresentable {
    let view: UIView

    func makeUIView(context: Context) -> UIView { view }
    func updateUIView(_ uiView: UIView, context: Context) {}
}

extension LiveNavigationProvider {
    var capabilities: NavigationCapabilities { .none }
    func setMapInsets(_ insets: UIEdgeInsets) {
        mapHostView.insetsLayoutMarginsFromSafeArea = false
        mapHostView.layoutMargins = insets
    }
}

extension LiveNavigationProvider {
    func guideFromLastFix() {}
    func startRoaming() {}
    func rest() {}
    func setZoomsWithSpeed(_ on: Bool) {}
    func zoomMap(by steps: Int) -> Bool { false }
    func setOfflineMapVisible(_ visible: Bool) {}
    func mapMovedByRider() {}
    func recenterOfflineMap() {}
    func setDrivingSide(_ side: DrivingSide) {}
    func sharePositions(with handler: ((LocationSample) -> Void)?) {}
    func showGroup(_ markers: [GroupMarker], meeting: Coordinate?) {}
    func showHazards(_ pins: [HazardPin]) {}
    func focusOnRider(_ id: UUID) {}
    func showWholeGroup() {}
    var riddenLine: (line: RouteLine, along: Double)? { nil }
    var approach: RouteApproach? { nil }
    var sharpBend: SharpBend? { nil }
    var heldRoute: PlannedCandidate? { nil }
    func estimate(at instant: MonotonicInstant) -> GuidanceEstimate? { nil }
    func calculateLeg(from: Coordinate, to: Coordinate, preferences: RoutePreferences,
                      completion: @escaping @MainActor (PlannedCandidate?) -> Void) {}
    func cancelLegCalculation() {}
    func findTwistierRoute(_ handle: PreparedRouteHandle, completion: @escaping @MainActor (RouteOption?) -> Void) { completion(nil) }
    func cancelTwistierSearch() {}
    func checkRoute(_ request: NavigationRouteRequest, secondsLeft: Double,
                    completion: @escaping @MainActor (RouteCheck) -> Void) {}
    func commitFasterRoute(_ offer: FasterRouteOffer) -> Bool { false }
    func rehearsalSteps(_ handle: PreparedRouteHandle, option: RouteOption.ID) -> [GuidanceStep] { [] }
    func routeLine(_ handle: PreparedRouteHandle, option: RouteOption.ID) -> [Coordinate] { [] }
}
