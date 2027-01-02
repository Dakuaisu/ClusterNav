import Foundation
import Observation
import OSLog
import RideCore
import UIKit

/// Decides which map is up: Apple's, or the one on the phone while there is no connection and a pack has the rider's place.
/// That one is made when it is first needed, on screen, and never at launch.
@MainActor
@Observable
final class OfflineMapController {
    enum Unavailable: Equatable {
        case position, coverage, unreadable
    }

    private(set) var isShown = false
    /// There is a route, and it can't be drawn on this map.
    private(set) var lineWithheld = false
    private(set) var hostView: UIView?
    private(set) var unavailable: Unavailable?
    private(set) var mapNotFollowing = false

    @ObservationIgnored var onShownChange: ((Bool) -> Void)?
    @ObservationIgnored var onLongPress: ((Coordinate) -> Void)?
    @ObservationIgnored var onRiderMovedMap: (() -> Void)?
    @ObservationIgnored var isInBackground: () -> Bool = { false }

    typealias MakeSurface = @MainActor (_ style: String) -> (any OfflineMapSurface)?

    @ObservationIgnored private let packs: MapPackSource
    @ObservationIgnored private let timers: RideTimers
    @ObservationIgnored private let isOnline: @MainActor () -> Bool
    @ObservationIgnored private let forced: OfflineMapPack?
    @ObservationIgnored private let makeSurface: MakeSurface
    @ObservationIgnored private var surface: (any OfflineMapSurface)?
    @ObservationIgnored private var scene = OfflineMapScene()
    /// Whose file the surface draws.
    @ObservationIgnored private var current: OfflineMapPack?
    /// Not tried again until the packs change.
    @ObservationIgnored private var failed: Set<String> = []
    /// MapLibre keeps the beginning of these for as long as the app runs.
    @ObservationIgnored private var opened: Set<String> = []
    @ObservationIgnored private var isOnScreen = false
    @ObservationIgnored private var isDark = false
    @ObservationIgnored private var goingBack: TimerToken?
    /// Runs for a while after Apple's map has come back.
    @ObservationIgnored private var settling: TimerToken?
    @ObservationIgnored private var signalIsWeak = false
    private static let log = Logger(subsystem: "com.n250ride", category: "offline-map")

    static let mapLibre: MakeSurface = { style in
        #if canImport(MapLibre)
        return OfflineMapView(styleJSON: style)
        #else
        return nil
        #endif
    }

    init(packs: MapPackSource, timers: RideTimers, isOnline: @escaping @MainActor () -> Bool, forced: OfflineMapPack? = nil,
         makeSurface: @escaping MakeSurface = OfflineMapController.mapLibre) {
        self.packs = packs
        self.timers = timers
        self.isOnline = isOnline
        self.forced = forced
        self.makeSurface = makeSurface
        packs.onMapPacksChange = { [weak self] in
            self?.failed = []
            self?.evaluate()
        }
    }

    // MARK: What happens

    func show(_ scene: OfflineMapScene) {
        self.scene = scene
        mapNotFollowing = scene.framing == .free
        if lineWithheld != scene.lineWithheld { lineWithheld = scene.lineWithheld }
        evaluate()
        if isShown { surface?.show(scene) }
    }

    func connectivityChanged() { evaluate() }

    func rideMapAppeared() {
        isOnScreen = true
        evaluate()
    }

    func rideMapDisappeared() {
        isOnScreen = false
        goingBack?.cancel()
        goingBack = nil
    }

    /// The library may still read it, so it is not deleted while the app runs.
    func hasOpened(_ file: URL) -> Bool { opened.contains(file.lastPathComponent) }

    /// Whether this map is up, or would be if the rider looked.
    var wouldShow: Bool { isShown || wanted != nil }

    private var wanted: OfflineMapPack? {
        OfflineMapSwitch.pack(online: isOnline(), place: scene.rider?.at ?? scene.place, forced: forced, packs: packs).flatMap { failed.contains($0.id) ? nil : $0 }
    }

    // MARK: Which map

    func evaluate() {
        guard isOnScreen, !isInBackground() else { return }
        updateUnavailable()
        guard let pack = wanted else {
            guard isShown, goingBack == nil else { return }
            goingBack = timers.schedule(after: signalIsWeak ? OfflineMapSwitch.weakSignalDelay : OfflineMapSwitch.returnDelay) { [weak self] in self?.goBack() }
            return
        }
        goingBack?.cancel()
        goingBack = nil
        guard bringUp(pack) else {
            failed.insert(pack.id)
            updateUnavailable()
            // Another pack may have the place too. If none has, Apple's map stays, or comes back at once.
            return wanted == nil ? setShown(false) : evaluate()
        }
        setShown(true)
    }

    private func goBack() {
        goingBack = nil
        guard wanted == nil else { return evaluate() }
        settling?.cancel()
        settling = timers.schedule(after: OfflineMapSwitch.settled) { [weak self] in self?.settling = nil }
        setShown(false)
    }

    private func setShown(_ shown: Bool) {
        guard shown != isShown else { return }
        isShown = shown
        if shown {
            signalIsWeak = settling != nil
            surface?.show(scene)
        }
        onShownChange?(shown)
    }

    /// False when the pack can't be drawn. The library doesn't say so itself, so the file is looked at first.
    private func bringUp(_ pack: OfflineMapPack) -> Bool {
        if surface != nil, current == pack, isShown { return true }
        let appearance = hostView?.window?.traitCollection.userInterfaceStyle
            ?? UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.traitCollection.userInterfaceStyle }.first
        let dark = appearance == .dark
        if surface != nil, current == pack, dark == isDark { return true }
        isDark = dark
        guard Self.isMap(pack.fileURL), let style = style(for: pack) else {
            Self.log.error("a pack can't be read as a map")
            return false
        }
        if let surface {
            guard surface.setStyle(style) else { return dropSurface() }
        } else {
            guard let made = makeSurface(style) else { return false }
            made.onLongPress = { [weak self] in self?.onLongPress?($0) }
            made.onRiderMovedMap = { [weak self] in self?.onRiderMovedMap?() }
            made.onFailure = { [weak self] in self?.surfaceFailed() }
            made.onAppearanceChange = { [weak self] in self?.appearanceChanged(dark: $0) }
            surface = made
            hostView = made.view
        }
        current = pack
        opened.insert(pack.fileURL.lastPathComponent)
        return true
    }

    private func style(for pack: OfflineMapPack) -> String? { OfflineMapStyle.template(dark: isDark).flatMap { OfflineMapStyle.json(template: $0, pack: pack.fileURL) } }

    private func dropSurface() -> Bool {
        (surface, hostView, current) = (nil, nil, nil)
        return false
    }

    private func surfaceFailed() {
        guard let current else { return }
        failed.insert(current.id)
        _ = dropSurface()
        updateUnavailable()
        if wanted == nil { setShown(false) } else { evaluate() }
    }

    private func updateUnavailable() {
        guard !isOnline() else { return unavailable = nil }
        let place = scene.rider?.at ?? scene.place
        if let pack = OfflineMapSwitch.pack(online: false, place: place, forced: forced, packs: packs) {
            unavailable = failed.contains(pack.id) ? .unreadable : nil
        } else {
            unavailable = place == nil ? .position : .coverage
        }
    }

    private func appearanceChanged(dark: Bool) {
        guard dark != isDark, let current, let surface else { return }
        isDark = dark
        guard let style = style(for: current), surface.setStyle(style) else { return surfaceFailed() }
    }

    static func isMap(_ file: URL) -> Bool {
        guard let handle = try? FileHandle(forReadingFrom: file) else { return false }
        defer { try? handle.close() }
        return (try? handle.read(upToCount: MapPackHeader.length)).flatMap { $0 }.flatMap(MapPackHeader.init) != nil
    }
}
