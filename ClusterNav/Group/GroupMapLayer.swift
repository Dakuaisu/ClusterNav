import MapKit
import RideCore
import SwiftUI

enum GroupPalette {
    private static let colours: [UIColor] = [.systemOrange, .systemPink, .systemGreen, .systemPurple, .systemYellow,
                                             .systemTeal, .systemRed, .systemIndigo]
    static func uiColor(_ slot: Int) -> UIColor { colours[slot % colours.count] }
    static func color(_ slot: Int) -> Color { Color(uiColor: uiColor(slot)) }
}

@MainActor
final class FriendAnnotation: NSObject, @preconcurrency MKAnnotation {
    @objc dynamic var coordinate: CLLocationCoordinate2D
    var marker: GroupMarker

    init(_ marker: GroupMarker) {
        self.marker = marker
        coordinate = CLLocationCoordinate2D(latitude: marker.coordinate.latitude, longitude: marker.coordinate.longitude)
    }
}

@MainActor
final class MeetingPointAnnotation: NSObject, @preconcurrency MKAnnotation {
    let coordinate: CLLocationCoordinate2D
    let title: String? = "Meet here"

    init(_ place: Coordinate) {
        coordinate = CLLocationCoordinate2D(latitude: place.latitude, longitude: place.longitude)
    }
}

@MainActor
final class HazardAnnotation: NSObject, @preconcurrency MKAnnotation {
    let pin: HazardPin
    @objc dynamic var coordinate: CLLocationCoordinate2D
    @objc dynamic var title: String?

    init(_ pin: HazardPin) {
        self.pin = pin
        coordinate = CLLocationCoordinate2D(latitude: pin.at.latitude, longitude: pin.at.longitude)
        title = "\(pin.kind.rawValue.capitalized) - \(pin.by)"
    }
}

/// A coloured disc whose arrow points the way the friend is heading, with their name under it.
@MainActor
final class FriendAnnotationView: MKAnnotationView {
    static let reuseID = "GroupFriend"
    private let disc = UIImageView()
    private let label = PaddedLabel()

    init(annotation: FriendAnnotation) {
        super.init(annotation: annotation, reuseIdentifier: Self.reuseID)
        frame = CGRect(x: 0, y: 0, width: 38, height: 38)
        displayPriority = .required
        collisionMode = .none
        zPriority = .max
        disc.frame = bounds
        disc.contentMode = .center
        disc.tintColor = .white
        disc.layer.cornerRadius = 19
        disc.layer.borderWidth = 2.5
        disc.layer.borderColor = UIColor.white.cgColor
        layer.shadowOpacity = 0.35
        layer.shadowRadius = 4
        layer.shadowOffset = CGSize(width: 0, height: 2)
        label.font = .systemFont(ofSize: 12, weight: .bold)
        label.textColor = .white
        label.backgroundColor = UIColor.black.withAlphaComponent(0.7)
        label.layer.cornerRadius = 9
        label.clipsToBounds = true
        addSubview(disc)
        addSubview(label)
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) is not supported") }

    override func prepareForReuse() {
        super.prepareForReuse()
        disc.backgroundColor = nil
        disc.image = nil
        disc.transform = .identity
        label.text = nil
        label.bounds = .zero
        label.center = .zero
        alpha = 1
        isHidden = false
        isAccessibilityElement = false
        accessibilityLabel = nil
    }

    func show(_ marker: GroupMarker, mapHeading: Double, grouped: [GroupMarker] = []) {
        disc.backgroundColor = marker.stale ? .systemGray : GroupPalette.uiColor(marker.slot)
        alpha = marker.stale ? 0.75 : 1
        let symbol = marker.course != nil ? "location.north.fill" : marker.stale ? "clock.fill" : "pause.fill"
        disc.image = UIImage(systemName: symbol, withConfiguration: UIImage.SymbolConfiguration(pointSize: 17, weight: .bold))
        label.text = grouped.count > 1 ? "\(grouped.count) riders"
            : marker.stale ? "\(marker.name) · \(marker.detail.lowercased())" : marker.name
        label.sizeToFit()
        label.center = CGPoint(x: bounds.midX, y: bounds.maxY + 4 + label.bounds.height / 2)
        isAccessibilityElement = true
        accessibilityLabel = grouped.count > 1
            ? "\(grouped.count) riders: " + grouped.map { "\($0.name), \($0.detail)" }.joined(separator: "; ")
            : "\(marker.name), \(marker.detail)"
        turn(marker, mapHeading: mapHeading)
    }

    func turn(_ marker: GroupMarker, mapHeading: Double) {
        disc.transform = CGAffineTransform(rotationAngle: ((marker.course ?? mapHeading) - mapHeading) * .pi / 180)
    }

    private final class PaddedLabel: UILabel {
        override func sizeToFit() {
            super.sizeToFit()
            bounds.size = CGSize(width: bounds.width + 14, height: bounds.height + 4)
            textAlignment = .center
        }
    }
}

/// Friends, the meeting point, and arrows at the edge of the map towards friends outside it.
@MainActor
final class GroupMapLayer: UIView {
    private static let meetingReuseID = "GroupMeeting"
    private static let hazardReuseID = "GroupHazard"
    var onSelect: ((UUID) -> Void)?
    private weak var map: MKMapView?
    private var friends: [UUID: FriendAnnotation] = [:]
    private var meeting: MeetingPointAnnotation?
    private var hazards: [UUID: HazardAnnotation] = [:]
    private var edges: [UUID: UIButton] = [:]

    static let edgeSize: CGFloat = 60
    /// With less map than this the arrows would cover it; the row of friends has the distances.
    static let minimumHeight: CGFloat = 160
    static let jumpMetres = 1_000.0

    init(map: MKMapView) {
        self.map = map
        super.init(frame: map.bounds)
        autoresizingMask = [.flexibleWidth, .flexibleHeight]
        backgroundColor = .clear
        map.addSubview(self)
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) is not supported") }

    override func hitTest(_ point: CGPoint, with event: UIEvent?) -> UIView? {
        let hit = super.hitTest(point, with: event)
        return hit === self ? nil : hit
    }

    var coordinates: [CLLocationCoordinate2D] { friends.values.map(\.coordinate) }

    func coordinate(of id: UUID) -> CLLocationCoordinate2D? { friends[id]?.coordinate }

    func show(_ markers: [GroupMarker], meeting place: Coordinate?, animated: Bool) {
        guard let map else { return }
        let ids = Set(markers.map(\.id))
        for (id, gone) in friends where !ids.contains(id) {
            map.removeAnnotation(gone)
            friends[id] = nil
        }
        for marker in markers {
            guard let friend = friends[marker.id] else {
                let friend = FriendAnnotation(marker)
                friends[marker.id] = friend
                map.addAnnotation(friend)
                continue
            }
            let before = friend.marker
            guard before != marker else { continue }
            friend.marker = marker
            guard before.coordinate != marker.coordinate else { continue }
            let target = CLLocationCoordinate2D(latitude: marker.coordinate.latitude, longitude: marker.coordinate.longitude)
            if animated, before.coordinate.distance(to: marker.coordinate) < Self.jumpMetres {
                // As long as the gap between two positions, so friends glide instead of hopping.
                UIView.animate(withDuration: 2, delay: 0, options: [.curveLinear, .beginFromCurrentState, .allowUserInteraction]) {
                    friend.coordinate = target
                }
            } else {
                friend.coordinate = target
            }
        }
        for friend in friends.values {
            if let view = map.view(for: friend) as? FriendAnnotationView { configure(view, for: friend) }
        }
        let current = meeting.map { [$0.coordinate.latitude, $0.coordinate.longitude] }
        if current != place.map({ [$0.latitude, $0.longitude] }) {
            if let meeting { map.removeAnnotation(meeting) }
            meeting = place.map(MeetingPointAnnotation.init)
            if let meeting { map.addAnnotation(meeting) }
        }
        layoutEdges()
    }

    func view(for friend: FriendAnnotation) -> MKAnnotationView {
        let view = (map?.dequeueReusableAnnotationView(withIdentifier: FriendAnnotationView.reuseID) as? FriendAnnotationView)
            ?? FriendAnnotationView(annotation: friend)
        view.annotation = friend
        configure(view, for: friend)
        return view
    }

    private func configure(_ view: FriendAnnotationView, for friend: FriendAnnotation) {
        let grouped = friends.values.map(\.marker).filter { $0.coordinate == friend.marker.coordinate }
            .sorted { ($0.slot, $0.id.uuidString) < ($1.slot, $1.id.uuidString) }
        view.isHidden = !grouped.isEmpty && grouped.first?.id != friend.marker.id
        view.show(friend.marker, mapHeading: map?.camera.heading ?? 0, grouped: grouped)
    }

    func view(for meeting: MeetingPointAnnotation) -> MKAnnotationView {
        let view = (map?.dequeueReusableAnnotationView(withIdentifier: Self.meetingReuseID) as? MKMarkerAnnotationView)
            ?? MKMarkerAnnotationView(annotation: meeting, reuseIdentifier: Self.meetingReuseID)
        view.annotation = meeting
        view.markerTintColor = .systemBlue
        view.glyphImage = UIImage(systemName: "flag.fill")
        view.displayPriority = .required
        return view
    }

    func showHazards(_ pins: [HazardPin]) {
        guard let map else { return }
        let ids = Set(pins.map(\.id))
        for (id, annotation) in hazards where !ids.contains(id) {
            map.removeAnnotation(annotation)
            hazards[id] = nil
        }
        for pin in pins where hazards[pin.id] == nil {
            let annotation = HazardAnnotation(pin)
            hazards[pin.id] = annotation
            map.addAnnotation(annotation)
        }
    }

    func view(for hazard: HazardAnnotation) -> MKAnnotationView {
        let view = map?.dequeueReusableAnnotationView(withIdentifier: Self.hazardReuseID)
            ?? MKAnnotationView(annotation: hazard, reuseIdentifier: Self.hazardReuseID)
        view.annotation = hazard
        let symbol = switch hazard.pin.kind {
        case .pothole: "circle.dotted"
        case .gravel: "mountain.2.fill"
        case .water: "drop.fill"
        case .police: "shield.fill"
        case .roadblock: "nosign"
        }
        view.image = UIImage(systemName: symbol, withConfiguration: UIImage.SymbolConfiguration(pointSize: 18, weight: .bold))
        view.tintColor = .white
        view.contentMode = .center
        view.bounds.size = CGSize(width: 44, height: 44)
        view.backgroundColor = .systemOrange
        view.layer.cornerRadius = 22
        view.centerOffset = CGPoint(x: 0, y: -22)
        view.displayPriority = .required
        view.canShowCallout = true
        view.isAccessibilityElement = true
        view.accessibilityLabel = hazard.title
        return view
    }

    func cameraMoved() {
        guard let map, !friends.isEmpty else { return }
        for friend in friends.values {
            (map.view(for: friend) as? FriendAnnotationView)?.turn(friend.marker, mapHeading: map.camera.heading)
        }
        layoutEdges()
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        layoutEdges()
    }

    func layoutEdges() {
        guard let map, bounds.width > 0 else { return }
        let free = map.bounds.inset(by: map.layoutMargins).insetBy(dx: 4, dy: 4)
        var wanted: [(markers: [GroupMarker], angle: Double, centre: CGPoint)] = []
        if free.width > Self.edgeSize * 2, free.height >= Self.minimumHeight {
            let middle = map.convert(CGPoint(x: free.midX, y: free.midY), toCoordinateFrom: map)
            if let from = Coordinate(latitude: middle.latitude, longitude: middle.longitude) {
                for friend in friends.values.sorted(by: { $0.marker.slot < $1.marker.slot }) {
                    let point = map.convert(friend.coordinate, toPointTo: map)
                    if free.contains(point), map.camera.pitch == 0 || map.visibleMapRect.contains(MKMapPoint(friend.coordinate)) { continue }
                    // By bearing, because a tilted map places points behind the camera wrongly.
                    let angle = (from.bearing(to: friend.marker.coordinate) - map.camera.heading) * .pi / 180
                    if let index = wanted.firstIndex(where: { $0.markers.contains { $0.coordinate == friend.marker.coordinate } }) {
                        wanted[index].markers.append(friend.marker)
                        continue
                    }
                    let centre = Self.edgePoint(angle, in: free, avoiding: wanted.map(\.centre))
                    if let index = wanted.firstIndex(where: { Self.overlaps($0.centre, centre) }) {
                        wanted[index].markers.append(friend.marker)
                    } else {
                        wanted.append(([friend.marker], angle, centre))
                    }
                }
            }
        }
        let ids = Set(wanted.compactMap { $0.markers.first?.id })
        for (id, button) in edges where !ids.contains(id) {
            button.removeFromSuperview()
            edges[id] = nil
        }
        for item in wanted {
            guard let marker = item.markers.first else { continue }
            let button = edges[marker.id] ?? makeEdge(marker.id)
            button.backgroundColor = marker.stale ? .systemGray : GroupPalette.uiColor(marker.slot)
            button.viewWithTag(2)?.tintColor = button.backgroundColor == .systemYellow ? .black : .white
            button.center = item.centre
            button.viewWithTag(2)?.transform = CGAffineTransform(rotationAngle: item.angle)
            if item.markers.count == 1 {
                button.accessibilityLabel = "Show \(marker.name), \(marker.detail)"
                button.accessibilityHint = nil
            } else {
                let names = item.markers.map { "\($0.name), \($0.detail)" }.joined(separator: "; ")
                button.accessibilityLabel = "\(item.markers.count) riders: \(names)"
                button.accessibilityHint = "Shows the first rider on the map. Open the group for the full rider list."
            }
            (button.viewWithTag(1) as? UILabel)?.text = item.markers.count == 1 ? marker.name : "\(item.markers.count) riders"
        }
    }

    private static func overlaps(_ first: CGPoint, _ second: CGPoint) -> Bool {
        abs(first.x - second.x) < edgeSize && abs(first.y - second.y) < edgeSize
    }

    /// Where a line from the middle at `angle` (clockwise from up) meets the edge, moved along
    /// it when another arrow is already there.
    static func edgePoint(_ angle: Double, in rect: CGRect, avoiding taken: [CGPoint]) -> CGPoint {
        // The name hangs out below the arrow.
        let inner = rect.inset(by: UIEdgeInsets(top: edgeSize / 2 + 6, left: edgeSize / 2, bottom: edgeSize / 2 + 12, right: edgeSize / 2))
        for step in 0..<24 {
            let shifted = angle + Double((step + 1) / 2) * (step.isMultiple(of: 2) ? 0.2 : -0.2)
            let dx = sin(shifted), dy = -cos(shifted)
            let reach = min(abs(dx) < 1e-6 ? .infinity : inner.width / 2 / abs(dx),
                            abs(dy) < 1e-6 ? .infinity : inner.height / 2 / abs(dy))
            let point = CGPoint(x: inner.midX + dx * reach, y: inner.midY + dy * reach)
            if taken.allSatisfy({ !overlaps($0, point) }) { return point }
        }
        return CGPoint(x: inner.midX, y: inner.minY)
    }

    private func makeEdge(_ id: UUID) -> UIButton {
        let button = UIButton(type: .custom, primaryAction: UIAction { [weak self] _ in self?.onSelect?(id) })
        button.bounds = CGRect(x: 0, y: 0, width: Self.edgeSize, height: Self.edgeSize)
        button.layer.cornerRadius = Self.edgeSize / 2
        button.layer.borderWidth = 2
        button.layer.borderColor = UIColor.white.cgColor
        let arrow = UIImageView(image: UIImage(systemName: "arrow.up", withConfiguration:
            UIImage.SymbolConfiguration(pointSize: 19, weight: .heavy)))
        arrow.tag = 2
        arrow.tintColor = .white
        arrow.contentMode = .center
        arrow.frame = CGRect(x: 0, y: 0, width: Self.edgeSize, height: 42)
        button.addSubview(arrow)
        let name = UILabel(frame: CGRect(x: 0, y: 42, width: Self.edgeSize, height: 16))
        name.tag = 1
        name.font = .systemFont(ofSize: 11, weight: .bold)
        name.textAlignment = .center
        name.textColor = .white
        name.backgroundColor = UIColor.black.withAlphaComponent(0.7)
        name.lineBreakMode = .byTruncatingTail
        name.shadowColor = .black
        name.shadowOffset = CGSize(width: 0, height: 1)
        button.addSubview(name)
        addSubview(button)
        edges[id] = button
        return button
    }

    var edgeCount: Int { edges.count }
}
