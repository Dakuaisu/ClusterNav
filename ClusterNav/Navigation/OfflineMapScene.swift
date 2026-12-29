import Foundation
import RideCore
import UIKit

/// Everything that the offline map draws, as plain values. It knows nothing of where a route came from, because
/// `line(of:following:)` has already decided what may be drawn.
struct OfflineMapScene: Sendable, Equatable {
    struct Pin: Sendable, Equatable {
        let at: Coordinate
        let title: String
        /// An SF Symbol.
        let symbol: String
    }

    struct Rider: Sendable, Equatable {
        let at: Coordinate
        /// The last one that meant something. Nil until the rider has moved off.
        let course: Double?
    }

    enum Framing: Sendable, Equatable {
        /// The rider moved the map, and it stays where they left it.
        case free
        case rider, route
    }

    /// Where the follow camera is, the same as over Apple's map.
    struct Pose: Sendable, Equatable {
        let centre: Coordinate
        let distance: Double
        let pitch: Double
        let heading: Double
    }

    /// The space that panels cover.
    struct Insets: Sendable, Equatable {
        var top = 0.0, left = 0.0, bottom = 0.0, right = 0.0
    }

    /// What may be drawn of the route.
    var line: [Coordinate] = []
    /// There is a route, and it may not be drawn here.
    var lineWithheld = false
    var pins: [Pin] = []
    var rider: Rider?
    /// The last known position, however old: standing still, new ones may not come. It chooses the map and is never drawn.
    var place: Coordinate?
    var framing = Framing.rider
    var pose: Pose?
    var animates = true
    var insets = Insets()

    /// Apple's terms keep its routes off any other map. A route the phone found, and the rider's own line, may be drawn; of
    /// a saved line that Apple leads to, only the line itself.
    static func line(of candidate: PlannedCandidate?, following follow: FollowedRoute?) -> (points: [Coordinate], withheld: Bool) {
        guard let candidate else { return ([], false) }
        if candidate.isDrawableOffApple { return (candidate.line, false) }
        if let follow { return (follow.line.points, false) }
        return ([], true)
    }
}

extension PlannedCandidate {
    /// True only when the phone's own router made it. One of unknown origin counts as Apple's.
    var isDrawableOffApple: Bool { option.source == .onDevice }
}

/// A map that draws scenes. The app has one, with MapLibre; tests have another.
@MainActor
protocol OfflineMapSurface: AnyObject {
    var view: UIView { get }
    var onLongPress: ((Coordinate) -> Void)? { get set }
    var onRiderMovedMap: (() -> Void)? { get set }
    var onFailure: (() -> Void)? { get set }
    var onAppearanceChange: ((_ dark: Bool) -> Void)? { get set }
    func show(_ scene: OfflineMapScene)
    /// False when it can't be read. The map is of no use then.
    func setStyle(_ json: String) -> Bool
}

struct OfflineMapPack: Sendable, Equatable {
    /// Another one for every new file.
    let id: String
    let fileURL: URL
}

@MainActor
protocol MapPackSource: AnyObject {
    func mapPack(covering place: Coordinate) -> OfflineMapPack?
    var onMapPacksChange: (() -> Void)? { get set }
}

extension OfflinePackStore: MapPackSource {
    func mapPack(covering place: Coordinate) -> OfflineMapPack? {
        installedMap(covering: place).map { OfflineMapPack(id: $0.file.lastPathComponent, fileURL: $0.file) }
    }
}

enum OfflineMapSwitch {
    static let returnDelay: Duration = .seconds(3)
    /// With a weak signal the two would take turns, so Apple's map waits longer if it last stayed for less than `settled`.
    static let weakSignalDelay: Duration = .seconds(30)
    static let settled: Duration = .seconds(60)

    /// The pack to draw, or nil for Apple's map.
    @MainActor
    static func pack(online: Bool, place: Coordinate?, forced: OfflineMapPack?, packs: MapPackSource) -> OfflineMapPack? {
        if let forced { return forced }
        guard !online, let place else { return nil }
        return packs.mapPack(covering: place)
    }
}
