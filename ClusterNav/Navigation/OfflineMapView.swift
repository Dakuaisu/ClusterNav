#if canImport(MapLibre)
@preconcurrency import MapLibre
import OSLog
import RideCore
import UIKit

/// The map drawn from a downloaded pack, and the only file that imports MapLibre. It is given a scene and draws that:
/// it asks for no position of its own, uses no network, and rests when the scene does.
@MainActor
final class OfflineMapView: NSObject, OfflineMapSurface {
    var view: UIView { map }
    var onLongPress: ((Coordinate) -> Void)?
    var onRiderMovedMap: (() -> Void)?
    var onFailure: (() -> Void)?
    var onAppearanceChange: ((Bool) -> Void)?

    private enum Name {
        static let route = "ride-route", casing = "ride-route-casing", line = "ride-route-line", pins = "ride-pins", rider = "ride-rider"
    }

    private let map: MLNMapView
    private let observer = RoutePreviewLayoutObserver()
    private var scene = OfflineMapScene()
    private var routeSource: MLNShapeSource?
    private var pinSource: MLNShapeSource?
    private var riderSource: MLNShapeSource?
    /// Tiles have been drawn once. Until then a glide would start from the wrong place.
    private var hasLoaded = false
    /// It has a window and a size, without which a camera means nothing.
    private var isPlaced = false
    private var hasFramedRider = false
    /// The arrow moves with the map, or it would jump ahead each second and the map would catch up.
    private struct Glide { let from: Coordinate, to: Coordinate, began: TimeInterval }
    private var glide: Glide?
    private static let log = Logger(subsystem: "com.n250ride", category: "offline-map")

    /// Nil for a style that can't be read. MapLibre has reported that by now to a delegate that wasn't there yet, so the
    /// missing style is the only sign.
    init?(styleJSON: String) {
        map = MLNMapView(frame: CGRect(x: 0, y: 0, width: 320, height: 480), styleJSON: styleJSON)
        super.init()
        guard let style = map.style else { return nil }
        map.delegate = self
        // The style was loaded before anybody listened.
        install(in: style)
        map.logoView.isHidden = true
        // Opens Safari, of no use without a connection. The credit beside the map takes its place.
        map.attributionButton.isHidden = true
        map.compassView.compassVisibility = .hidden
        map.automaticallyAdjustsContentInset = false
        map.preferredFramesPerSecond = .lowPower
        map.isAccessibilityElement = true
        map.accessibilityLabel = "Offline map"
        map.accessibilityIdentifier = "offlineMapView"
        observer.frame = map.bounds
        observer.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        observer.isUserInteractionEnabled = false
        observer.onSizeChange = { [weak self] in self?.placed() }
        map.addSubview(observer)
        let press = UILongPressGestureRecognizer(target: self, action: #selector(longPressed(_:)))
        press.delegate = self
        map.addGestureRecognizer(press)
        map.registerForTraitChanges([UITraitUserInterfaceStyle.self]) { [weak self] (view: MLNMapView, _: UITraitCollection) in
            self?.onAppearanceChange?(view.traitCollection.userInterfaceStyle == .dark)
        }
    }

    func setStyle(_ json: String) -> Bool {
        hasLoaded = false
        glide = nil
        (routeSource, pinSource, riderSource) = (nil, nil, nil)
        // The layers below come back in `didFinishLoading`, which runs in here.
        map.styleJSON = json
        return map.style != nil
    }

    // MARK: Layers

    private func install(in style: MLNStyle) {
        guard routeSource == nil else { return }
        let route = MLNShapeSource(identifier: Name.route, shape: nil), pins = MLNShapeSource(identifier: Name.pins, shape: nil), rider = MLNShapeSource(identifier: Name.rider, shape: nil)
        [route, pins, rider].forEach(style.addSource)
        (routeSource, pinSource, riderSource) = (route, pins, rider)

        // Under the first names, so that they stay readable over the route.
        let names = style.layers.first { $0 is MLNSymbolStyleLayer }
        for (name, colour, width, opacity) in [(Name.casing, UIColor.white, 10, 0.9), (Name.line, .systemBlue, 7, 1)] as [(String, UIColor, Double, Double)] {
            let line = MLNLineStyleLayer(identifier: name, source: route)
            line.lineColor = NSExpression(forConstantValue: colour)
            line.lineWidth = NSExpression(forConstantValue: width)
            line.lineOpacity = NSExpression(forConstantValue: opacity)
            line.lineCap = NSExpression(forConstantValue: "round")
            line.lineJoin = NSExpression(forConstantValue: "round")
            if let names { style.insertLayer(line, below: names) } else { style.addLayer(line) }
        }

        let pin = MLNSymbolStyleLayer(identifier: Name.pins, source: pins)
        pin.iconImageName = NSExpression(forKeyPath: "icon")
        pin.iconAllowsOverlap = NSExpression(forConstantValue: true)
        pin.text = NSExpression(forKeyPath: "title")
        pin.textFontNames = NSExpression(forConstantValue: ["Noto Sans Medium"])
        pin.textFontSize = NSExpression(forConstantValue: 13)
        pin.textColor = NSExpression(forConstantValue: UIColor.systemIndigo)
        pin.textHaloColor = NSExpression(forConstantValue: UIColor.white)
        pin.textHaloWidth = NSExpression(forConstantValue: 1.5)
        pin.textAnchor = NSExpression(forConstantValue: "top")
        pin.textOffset = NSExpression(forConstantValue: NSValue(cgVector: CGVector(dx: 0, dy: 1.1)))
        pin.textOptional = NSExpression(forConstantValue: true)
        style.addLayer(pin)

        let arrow = MLNSymbolStyleLayer(identifier: Name.rider, source: rider)
        arrow.iconImageName = NSExpression(forKeyPath: "icon")
        arrow.iconRotation = NSExpression(forKeyPath: "course")
        arrow.iconRotationAlignment = NSExpression(forConstantValue: "map")
        arrow.iconAllowsOverlap = NSExpression(forConstantValue: true)
        arrow.iconIgnoresPlacement = NSExpression(forConstantValue: true)
        style.addLayer(arrow)
        style.setImage(OfflineMapImages.riderArrow, forName: "rider-arrow")
        style.setImage(OfflineMapImages.riderDot, forName: "rider-dot")

        drawLine()
        drawPins()
        drawRider(at: scene.rider?.at)
    }

    private static func location(_ place: Coordinate) -> CLLocationCoordinate2D { CLLocationCoordinate2D(latitude: place.latitude, longitude: place.longitude) }

    private func drawLine() {
        let points = scene.line.map(Self.location)
        routeSource?.shape = points.count < 2 ? nil : MLNPolylineFeature(coordinates: points, count: UInt(points.count))
    }

    private func drawPins() {
        for symbol in Set(scene.pins.map(\.symbol)) where map.style?.image(forName: "pin-\(symbol)") == nil {
            map.style?.setImage(OfflineMapImages.pin(symbol: symbol), forName: "pin-\(symbol)")
        }
        pinSource?.shape = scene.pins.isEmpty ? nil : MLNShapeCollectionFeature(shapes: scene.pins.map { pin in
            let point = MLNPointFeature()
            point.coordinate = Self.location(pin.at)
            point.attributes = ["icon": "pin-\(pin.symbol)", "title": pin.title]
            return point
        })
    }

    private func drawRider(at place: Coordinate?) {
        guard let place else {
            riderSource?.shape = nil
            return
        }
        let point = MLNPointFeature()
        point.coordinate = Self.location(place)
        point.attributes = ["icon": scene.rider?.course == nil ? "rider-dot" : "rider-arrow", "course": scene.rider?.course ?? 0]
        riderSource?.shape = point
    }

    // MARK: The scene

    func show(_ scene: OfflineMapScene) {
        let old = self.scene
        // Nothing is drawn again for a scene that is the same: that is what lets the map come to rest.
        guard scene != old else { return }
        self.scene = scene
        if scene.line != old.line { drawLine() }
        if scene.pins != old.pins { drawPins() }
        guard isPlaced else {
            drawRider(at: scene.rider?.at)
            return placed()
        }
        if scene.insets != old.insets { setInsets() }
        frame(after: old)
    }

    private func placed() {
        guard map.window != nil, map.bounds.width > 0, map.bounds.height > 0 else { return }
        isPlaced = true
        setInsets()
        var before = scene
        // As if everything about the camera were new.
        (before.line, before.framing, before.rider, before.place, before.pose) = ([], .free, nil, nil, nil)
        frame(after: before, animated: false)
    }

    private func setInsets() {
        let insets = UIEdgeInsets(top: scene.insets.top, left: scene.insets.left, bottom: scene.insets.bottom, right: scene.insets.right)
        map.setContentInset(insets, animated: false, completionHandler: nil)
    }

    private func frame(after old: OfflineMapScene, animated: Bool = true) {
        let glides = animated && scene.animates && hasLoaded
        switch scene.framing {
        case .free:
            glide = nil
            drawRider(at: scene.rider?.at)
        case .route where scene.line.count >= 2:
            drawRider(at: scene.rider?.at)
            guard scene.line != old.line || scene.framing != old.framing || scene.insets != old.insets else { return }
            showLine(animated: glides)
        case .rider, .route: follow(old, glides: glides)
        }
    }

    private func follow(_ old: OfflineMapScene, glides: Bool) {
        guard let rider = scene.rider else {
            glide = nil
            if !hasFramedRider, let place = scene.place, place != old.place || scene.framing != old.framing {
                map.setCamera(MLNMapCamera(lookingAtCenter: Self.location(place), acrossDistance: 1_500, pitch: 0, heading: 0), animated: false)
            }
            return drawRider(at: nil)
        }
        // The same place again, for a pin or a panel, needs no new camera.
        guard scene.rider != old.rider || scene.pose != old.pose || scene.framing != old.framing || scene.insets != old.insets || !hasFramedRider else { return }
        let camera: MLNMapCamera
        if let pose = scene.pose {
            camera = MLNMapCamera(lookingAtCenter: Self.location(pose.centre), acrossDistance: pose.distance, pitch: pose.pitch, heading: pose.heading)
        } else {
            let now = map.camera
            camera = MLNMapCamera(lookingAtCenter: Self.location(rider.at), acrossDistance: hasFramedRider ? now.viewingDistance : 1_500, pitch: hasFramedRider ? now.pitch : 0,
                                  heading: rider.course ?? (hasFramedRider ? now.heading : 0))
        }
        hasFramedRider = true
        guard glides, let from = old.rider?.at, scene.pose != nil, from.distance(to: rider.at) <= 100 else {
            glide = nil
            map.setCamera(camera, animated: false)
            return drawRider(at: rider.at)
        }
        glide = Glide(from: from, to: rider.at, began: CACurrentMediaTime())
        drawRider(at: from)
        // As long as the time between two positions.
        map.setCamera(camera, withDuration: 1, animationTimingFunction: CAMediaTimingFunction(name: .linear)) { [weak self] in
            MainActor.assumeIsolated { self?.endGlide(at: rider.at) }
        }
    }

    private func endGlide(at place: Coordinate) {
        guard let glide, glide.to == place else { return }
        self.glide = nil
        drawRider(at: place)
    }

    private func moveWithTheMap() {
        guard let glide else { return }
        let share = min(max(CACurrentMediaTime() - glide.began, 0), 1)
        drawRider(at: glide.from.moved(glide.from.distance(to: glide.to) * share, towards: glide.from.bearing(to: glide.to)) ?? glide.to)
    }

    /// The room round it is what Apple's map leaves too; MapLibre adds it to the panels'.
    private func showLine(animated: Bool) {
        guard let first = scene.line.first else { return }
        var bounds = MLNCoordinateBounds(sw: Self.location(first), ne: Self.location(first))
        for place in scene.line {
            bounds.sw = CLLocationCoordinate2D(latitude: min(bounds.sw.latitude, place.latitude), longitude: min(bounds.sw.longitude, place.longitude))
            bounds.ne = CLLocationCoordinate2D(latitude: max(bounds.ne.latitude, place.latitude), longitude: max(bounds.ne.longitude, place.longitude))
        }
        glide = nil
        let height = map.bounds.height - map.contentInset.top - map.contentInset.bottom
        let width = map.bounds.width - map.contentInset.left - map.contentInset.right
        guard height > 0, width > 0 else { return }
        let scale = min(1, height / 152, width / 112)
        let padding = UIEdgeInsets(top: 56 * scale, left: 28 * scale, bottom: 20 * scale, right: 28 * scale)
        map.setVisibleCoordinateBounds(bounds, edgePadding: padding, animated: animated, completionHandler: nil)
    }

    // MARK: Touches

    private static let gestures: MLNCameraChangeReason = [.gesturePan, .gesturePinch, .gestureRotate, .gestureZoomIn, .gestureZoomOut, .gestureOneFingerZoom, .gestureTilt]

    func cameraWillChange(_ reason: MLNCameraChangeReason) {
        guard !reason.isDisjoint(with: Self.gestures) else { return }
        glide = nil
        onRiderMovedMap?()
    }

    @objc private func longPressed(_ press: UILongPressGestureRecognizer) {
        guard press.state == .began else { return }
        let place = map.convert(press.location(in: map), toCoordinateFrom: map)
        if let place = Coordinate(latitude: place.latitude, longitude: place.longitude) { onLongPress?(place) }
    }

    // MARK: For tests, which don't import MapLibre

    var layerIDs: [String] { map.style?.layers.map(\.identifier) ?? [] }
    var usesMapLibreLocation: Bool { map.showsUserLocation }
    var showsMapLibresOwnMarks: Bool { !map.logoView.isHidden || !map.attributionButton.isHidden }
    var hasRouteShape: Bool { routeSource?.shape != nil }
    var pinCount: Int { (pinSource?.shape as? MLNShapeCollectionFeature)?.shapes.count ?? 0 }
    var riderIcon: String? { (riderSource?.shape as? MLNPointFeature)?.attributes["icon"] as? String }
    var centre: Coordinate? { Coordinate(latitude: map.centerCoordinate.latitude, longitude: map.centerCoordinate.longitude) }
    func moved(byGesture: Bool) { cameraWillChange(byGesture ? .gesturePan : .programmatic) }
}

extension OfflineMapView: MLNMapViewDelegate {
    nonisolated func mapView(_ mapView: MLNMapView, didFinishLoading style: MLNStyle) {
        MainActor.assumeIsolated { if let style = map.style { install(in: style) } }
    }

    nonisolated func mapViewDidFinishLoadingMap(_ mapView: MLNMapView) { MainActor.assumeIsolated { hasLoaded = true } }

    nonisolated func mapViewDidFailLoadingMap(_ mapView: MLNMapView, withError error: Error) {
        let code = (error as NSError).code
        MainActor.assumeIsolated {
            Self.log.error("the offline map failed: \(code)")
            onFailure?()
        }
    }

    nonisolated func mapView(_ mapView: MLNMapView, regionWillChangeWith reason: MLNCameraChangeReason, animated: Bool) {
        MainActor.assumeIsolated { cameraWillChange(reason) }
    }

    nonisolated func mapView(_ mapView: MLNMapView, regionIsChangingWith reason: MLNCameraChangeReason) { MainActor.assumeIsolated { moveWithTheMap() } }
}

extension OfflineMapView: UIGestureRecognizerDelegate {
    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool { true }
}
#endif
