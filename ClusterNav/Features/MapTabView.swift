import MapKit
import SwiftUI
import UIKit

/// The one map behind the whole Ride tab. Panels float over it and report the
/// space they cover, so it is never rebuilt or resized between planning and riding.
struct RideMap: View {
    @Environment(AppModel.self) private var model
    let insets: UIEdgeInsets

    var body: some View {
        if let provider = model.provider {
            Group {
                if model.offlineMap.isShown, let offline = model.offlineMap.hostView {
                    ProviderMapHost(view: offline)
                        .accessibilityIdentifier("offlineMapView")
                        .onAppear { provider.setOfflineMapVisible(true) }
                        .onDisappear { provider.setOfflineMapVisible(false) }
                } else {
                    ProviderMapHost(view: provider.mapHostView)
                        .onAppear { provider.setMapVisible(true) }
                        .onDisappear { provider.setMapVisible(false) }
                }
            }
            .accessibilityLabel([model.offlineMap.isShown ? "Offline map" : "Map", Self.hint(for: model)].compactMap { $0 }.joined(separator: ". "))
            .onChange(of: insets, initial: true) { _, insets in
                Self.setInsets(insets, provider: provider,
                               preserveCamera: model.offlineMap.mapNotFollowing && !model.offlineMap.isShown)
            }
            .onAppear { model.offlineMap.rideMapAppeared() }
            .onDisappear { model.offlineMap.rideMapDisappeared() }
        } else {
            ContentUnavailableView("Map unavailable", systemImage: "map",
                                   description: Text("This build has no live map provider."))
        }
    }

    static func setInsets(_ insets: UIEdgeInsets, provider: LiveNavigationProvider, preserveCamera: Bool) {
        let map = preserveCamera ? provider.mapHostView as? MKMapView : nil
        let camera = map?.camera.copy() as? MKMapCamera
        provider.setMapInsets(insets)
        if let map, let camera { map.setCamera(camera, animated: false) }
    }

    /// Nil when the panels already say everything.
    static func hint(for model: AppModel) -> String? {
        // Routes can't be tapped there, and Apple's isn't on it.
        if model.offlineMap.isShown, model.mode == .live {
            switch model.stage {
            case .preview where model.offlineMap.lineWithheld, .navigating where model.offlineMap.lineWithheld: return "Apple route - not drawn on the offline map"
            case .preview: return model.canSuggestStops ? "Hold to add a stop" : nil
            default: break
            }
        }
        return switch model.stage {
        case .choosing, .confirming: "Long-press to set a destination"
        case .preview where model.mode == .simulation: "Simulation: route not drawn on the map"
        case .preview where model.canSuggestStops: "Tap a route, or hold to add a stop"
        case .preview: model.routeOptions.count > 1 ? "Tap a route to choose it" : nil
        case .navigating: model.mode == .simulation ? "Simulation: no route on map" : nil
        case .failed, .requesting, .atStop, .freeRide: nil
        }
    }

    static func hint(for model: AppModel, groupActive: Bool) -> String? {
        let withheld = model.offlineMap.isShown && model.offlineMap.lineWithheld
        return !groupActive || withheld ? hint(for: model) : nil
    }
}

/// What became of a shared place, while the list of destinations that says so isn't on screen.
struct LinkNotice: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        if !model.showsDestinations, let message = model.linkMessage {
            Label(message, systemImage: "tray.and.arrow.down.fill")
                .font(.headline)
                .foregroundStyle(RideTheme.onCobalt)
                .padding(.horizontal, 14)
                .padding(.vertical, 8)
                .frame(maxWidth: .infinity, minHeight: 48, alignment: .leading)
                .background(RideTheme.cobalt, in: RoundedRectangle(cornerRadius: 18, style: .continuous))
                .accessibilityIdentifier("linkMessage")
                // It doesn't stay long enough to be found by touch.
                .onAppear { AccessibilityNotification.Announcement(message).post() }
        }
    }
}

/// Friends, hint and map buttons, resting on whichever panel is below them.
struct MapControls: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    /// Without the news above, which comes and goes.
    @Binding var steadyHeight: CGFloat

    var body: some View {
        if let provider = model.provider {
            VStack(spacing: 10) {
                if !model.isRiding || model.group.banner?.urgent == true || RideAlertPriority.forRide(model).routine {
                    GroupNews()
                }
                LinkNotice()
                VStack(spacing: 10) {
                    GroupFriends()
                    if model.offlineMap.isShown { MapCredit().frame(maxWidth: .infinity, alignment: .leading) }
                    if model.mode == .live, let unavailable = model.offlineMap.unavailable {
                        notice(unavailable.message)
                    }
                    if (model.isRiding || model.freeRide != nil), model.offlineMap.mapNotFollowing {
                        Button { model.recenterMap() } label: {
                            Label("Map not following. Tap to re-centre", systemImage: "location.fill")
                                .font(.subheadline.weight(.semibold))
                                .fixedSize(horizontal: false, vertical: true)
                                .padding(.horizontal, 16)
                                .frame(maxWidth: .infinity, minHeight: RideTheme.ridingTarget, alignment: .leading)
                                .contentShape(Rectangle())
                        }
                        .buttonStyle(PressStyle())
                        .mapGlassSurface(RoundedRectangle(cornerRadius: 20, style: .continuous), interactive: true)
                        .accessibilityIdentifier("recenterNotice")
                    }
                    if separateHint, let hint = RideMap.hint(for: model, groupActive: model.group.isActive) { notice(hint) }
                    GlassGroup { buttons(provider) }
                }
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { steadyHeight = $0 }
            }
            .animation(reduceMotion ? nil : .snappy, value: model.group.banner)
        }
    }

    private func buttons(_ provider: LiveNavigationProvider) -> some View {
        HStack(spacing: 12) {
            if !separateHint, let hint = RideMap.hint(for: model, groupActive: model.group.isActive) {
                Text(hint)
                    .font(.footnote.weight(.medium))
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 9)
                    .mapGlassSurface(Capsule())
            }
            Spacer(minLength: 0)
            // Friends aren't drawn on the offline map.
            if !model.group.riders.isEmpty, !model.offlineMap.isShown {
                GlassCircleButton(systemImage: model.mapShowsGroup ? "arrow.down.right.and.arrow.up.left"
                                  : "arrow.up.left.and.arrow.down.right") {
                    if model.mapShowsGroup { model.recenterMap() } else { provider.showWholeGroup() }
                }
                    .accessibilityLabel(model.mapShowsGroup ? "Back to me" : "Show everyone")
                    .accessibilityIdentifier("showGroupButton")
            }
            GlassCircleButton(systemImage: model.group.isActive ? "person.2.fill" : "person.2") { model.showingGroup = true }
                .accessibilityLabel("Group ride")
                .accessibilityIdentifier("groupButton")
            GlassCircleButton(systemImage: "location.fill") { model.recenterMap() }
                .accessibilityLabel("Re-centre map")
                .accessibilityIdentifier("recenterMapButton")
        }
    }

    private var separateHint: Bool {
        dynamicTypeSize >= .accessibility1 || (model.offlineMap.isShown && model.offlineMap.lineWithheld)
    }

    private func notice(_ text: String) -> some View {
        Text(text)
            .font(.footnote.weight(.medium))
            .fixedSize(horizontal: false, vertical: true)
            .padding(.horizontal, 14)
            .padding(.vertical, 9)
            .mapGlassSurface(RoundedRectangle(cornerRadius: 16, style: .continuous))
            .frame(maxWidth: .infinity, alignment: .leading)
    }
}

private extension OfflineMapController.Unavailable {
    var message: String {
        switch self {
        case .position: "Offline map unavailable — waiting for a position."
        case .coverage: "No offline map covers the last known place. Download one when stopped and connected."
        case .unreadable: "Offline map could not be opened. The map may be blank."
        }
    }
}

@MainActor
final class RoutePreviewLayoutObserver: UIView {
    var onSizeChange: (() -> Void)?
    private var previousSize = CGSize.zero

    override func layoutSubviews() {
        super.layoutSubviews()
        guard bounds.size != previousSize else { return }
        previousSize = bounds.size
        onSizeChange?()
    }
}

@MainActor
final class RoutePreviewAnnotation: NSObject, @preconcurrency MKAnnotation {
    @objc dynamic var coordinate: CLLocationCoordinate2D
    let overlay: MKPolyline
    let handle: PreparedRouteHandle
    let option: RouteOption
    let selected: Bool

    init(coordinate: CLLocationCoordinate2D, overlay: MKPolyline, handle: PreparedRouteHandle,
         option: RouteOption, selected: Bool) {
        self.coordinate = coordinate
        self.overlay = overlay
        self.handle = handle
        self.option = option
        self.selected = selected
    }
}

@MainActor
final class RoutePreviewAnnotationView: MKAnnotationView {
    var onSelect: (() -> Void)?
    private let button = UIButton(type: .system)
    private let pointer = CAShapeLayer()

    static let pointerHeight: CGFloat = 8
    private static let horizontalInset: CGFloat = 12
    private static let verticalInset: CGFloat = 8
    private static let minimumWidth: CGFloat = 88
    private static let minimumHeight: CGFloat = 44
    private static let cornerRadius: CGFloat = 10

    static func text(for option: RouteOption) -> String {
        "\(Format.duration(option.expectedSeconds)) · \(Format.distance(option.distanceMetres))"
    }

    static func size(for option: RouteOption) -> CGSize {
        let font = UIFont.preferredFont(forTextStyle: .subheadline)
        let textSize = (text(for: option) as NSString).size(withAttributes: [.font: font])
        return CGSize(width: max(minimumWidth, ceil(textSize.width) + horizontalInset * 2),
                      height: max(minimumHeight, ceil(font.lineHeight) + verticalInset * 2) + pointerHeight)
    }

    init(annotation: RoutePreviewAnnotation) {
        super.init(annotation: annotation, reuseIdentifier: nil)
        displayPriority = .required
        collisionMode = .none
        canShowCallout = false
        isAccessibilityElement = false
        layer.addSublayer(pointer)
        addSubview(button)
        button.addTarget(self, action: #selector(selectRoute), for: .touchUpInside)
        registerForTraitChanges([UITraitPreferredContentSizeCategory.self, UITraitUserInterfaceStyle.self]) {
            (view: RoutePreviewAnnotationView, _) in
            if let route = view.annotation as? RoutePreviewAnnotation { view.configure(route) }
        }
        configure(annotation)
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) is not supported") }

    private func configure(_ route: RoutePreviewAnnotation) {
        let size = Self.size(for: route.option)
        // Not the frame, which would also move it to the corner of the map.
        bounds = CGRect(origin: .zero, size: size)
        centerOffset = CGPoint(x: 0, y: -size.height / 2)
        let background: UIColor = route.selected ? .systemBlue : .secondarySystemBackground
        button.backgroundColor = background
        button.layer.cornerRadius = Self.cornerRadius
        button.layer.borderWidth = route.selected ? 0 : 1
        button.layer.borderColor = UIColor.separator.resolvedColor(with: traitCollection).cgColor
        button.setTitle(Self.text(for: route.option), for: .normal)
        button.setTitleColor(route.selected ? .white : .label, for: .normal)
        button.titleLabel?.font = .preferredFont(forTextStyle: .subheadline)
        button.titleLabel?.adjustsFontForContentSizeCategory = true
        button.accessibilityLabel = [route.option.name.isEmpty ? "Route" : route.option.name, Format.duration(route.option.expectedSeconds),
                                     Format.distance(route.option.distanceMetres)].joined(separator: ", ")
        button.accessibilityValue = route.selected ? "Selected" : "Not selected"
        button.accessibilityHint = "Select this route"
        button.accessibilityTraits = route.selected ? [.button, .selected] : .button
        button.accessibilityIdentifier = "mapRouteOption.\(route.option.id)"
        pointer.fillColor = background.resolvedColor(with: traitCollection).cgColor
        setNeedsLayout()
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        let bodyHeight = bounds.height - Self.pointerHeight
        button.frame = CGRect(x: 0, y: 0, width: bounds.width, height: bodyHeight)
        let path = UIBezierPath()
        path.move(to: CGPoint(x: bounds.midX - Self.pointerHeight, y: bodyHeight - 1))
        path.addLine(to: CGPoint(x: bounds.midX, y: bounds.height))
        path.addLine(to: CGPoint(x: bounds.midX + Self.pointerHeight, y: bodyHeight - 1))
        path.close()
        pointer.path = path.cgPath
    }

    @objc private func selectRoute() { onSelect?() }
}

@MainActor
enum RoutePreviewGeometry {
    static let tapTolerance: CGFloat = 22
    private static let fractions: [CGFloat] = [0.5, 0.35, 0.65, 0.2, 0.8, 0.1, 0.9,
                                               0.25, 0.75, 0.4, 0.6, 0.15, 0.85, 0.3, 0.7]

    static func distance(from point: CGPoint, to overlay: MKPolyline, on map: MKMapView) -> CGFloat? {
        distance(from: point, to: screenPoints(for: overlay, on: map))
    }

    static func place(_ annotations: [RoutePreviewAnnotation], on map: MKMapView) {
        guard map.bounds.width > 0, map.bounds.height > 0 else { return }
        let lines = annotations.map { screenPoints(for: $0.overlay, on: map) }
        let order = annotations.indices.sorted { annotations[$0].selected && !annotations[$1].selected }
        let visible = map.bounds.inset(by: map.layoutMargins).insetBy(dx: 8, dy: 8)
        var occupied: [CGRect] = []

        for index in order {
            let size = RoutePreviewAnnotationView.size(for: annotations[index].option)
            let choices = samples(along: lines[index])
            guard let point = choices.max(by: { first, second in
                score(first, size: size, visible: visible, occupied: occupied, lines: lines, excluding: index)
                    < score(second, size: size, visible: visible, occupied: occupied, lines: lines, excluding: index)
            }) else { continue }
            let coordinate = map.convert(point, toCoordinateFrom: map)
            guard CLLocationCoordinate2DIsValid(coordinate) else { continue }
            annotations[index].coordinate = coordinate
            occupied.append(labelRect(at: point, size: size))
        }
    }

    static func screenPoints(for overlay: MKPolyline, on map: MKMapView) -> [CGPoint] {
        let count = min(overlay.pointCount, 200)
        guard count > 0 else { return [] }
        let points = overlay.points()
        let last = overlay.pointCount - 1
        return (0..<count).map { index in
            let position = count == 1 ? 0 : index * last / (count - 1)
            return map.convert(points[position].coordinate, toPointTo: map)
        }
    }

    private static func distance(from point: CGPoint, to line: [CGPoint]) -> CGFloat? {
        guard let first = line.first else { return nil }
        var nearest = hypot(point.x - first.x, point.y - first.y)
        for (start, end) in zip(line, line.dropFirst()) {
            let dx = end.x - start.x, dy = end.y - start.y
            let lengthSquared = dx * dx + dy * dy
            let t = lengthSquared > 0 ? max(0, min(1, ((point.x - start.x) * dx + (point.y - start.y) * dy) / lengthSquared)) : 0
            nearest = min(nearest, hypot(point.x - start.x - t * dx, point.y - start.y - t * dy))
        }
        return nearest
    }

    private static func samples(along line: [CGPoint]) -> [CGPoint] {
        guard let first = line.first else { return [] }
        let segments = zip(line, line.dropFirst()).map { (start: $0, end: $1, length: hypot($1.x - $0.x, $1.y - $0.y)) }
        let total = segments.reduce(CGFloat.zero) { $0 + $1.length }
        guard total > 0 else { return [first] }
        return fractions.map { fraction in
            var remaining = total * fraction
            for segment in segments {
                if remaining <= segment.length, segment.length > 0 {
                    let t = remaining / segment.length
                    return CGPoint(x: segment.start.x + (segment.end.x - segment.start.x) * t,
                                   y: segment.start.y + (segment.end.y - segment.start.y) * t)
                }
                remaining -= segment.length
            }
            return line.last ?? first
        }
    }

    private static func labelRect(at point: CGPoint, size: CGSize) -> CGRect {
        CGRect(x: point.x - size.width / 2, y: point.y - size.height, width: size.width, height: size.height)
    }

    private static func score(_ point: CGPoint, size: CGSize, visible: CGRect, occupied: [CGRect],
                              lines: [[CGPoint]], excluding index: Int) -> CGFloat {
        let rect = labelRect(at: point, size: size)
        let visiblePart = rect.intersection(visible)
        let visibleArea = visiblePart.isNull ? 0 : visiblePart.width * visiblePart.height
        let outside = rect.width * rect.height - visibleArea
        let overlap = occupied.reduce(CGFloat.zero) { total, other in
            let intersection = rect.insetBy(dx: -4, dy: -4).intersection(other)
            return total + (intersection.isNull ? 0 : intersection.width * intersection.height)
        }
        let separation = lines.enumerated().filter { $0.offset != index }
            .compactMap { distance(from: point, to: $0.element) }.min() ?? 120
        return min(separation, 120) * 2 - outside * 10 - overlap * 20
    }
}
