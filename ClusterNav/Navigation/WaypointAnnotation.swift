import MapKit
import RideCore

extension RouteWaypoint {
    var title: String {
        guard name.isEmpty else { return name }
        return switch kind {
        case .fuel: "Fuel"
        case .food: "Food"
        case .view: "Viewpoint"
        case .pass: "Pass"
        case .sleep: "Place to stay"
        case .camp: "Campsite"
        case .parking: "Parking"
        case .other: "Pin"
        }
    }

    var symbol: String {
        switch kind {
        case .fuel: "fuelpump.fill"
        case .food: "fork.knife"
        case .view: "binoculars.fill"
        case .pass: "mountain.2.fill"
        case .sleep: "bed.double.fill"
        case .camp: "tent.fill"
        case .parking: "parkingsign"
        case .other: "mappin"
        }
    }
}

@MainActor
final class WaypointAnnotation: NSObject, @preconcurrency MKAnnotation {
    let waypoint: RouteWaypoint
    let coordinate: CLLocationCoordinate2D
    let title: String?

    init(_ waypoint: RouteWaypoint) {
        self.waypoint = waypoint
        coordinate = CLLocationCoordinate2D(latitude: waypoint.at.latitude, longitude: waypoint.at.longitude)
        title = waypoint.title
    }
}

/// A small disc that gives way to friends, the meeting point and route labels.
@MainActor
final class WaypointAnnotationView: MKAnnotationView {
    init(_ pin: WaypointAnnotation) {
        super.init(annotation: pin, reuseIdentifier: nil)
        frame = CGRect(x: 0, y: 0, width: 26, height: 26)
        displayPriority = .defaultHigh
        collisionMode = .circle
        zPriority = .min
        canShowCallout = true
        backgroundColor = .systemIndigo
        layer.cornerRadius = 13
        layer.borderWidth = 1.5
        layer.borderColor = UIColor.white.cgColor
        let icon = UIImageView(image: UIImage(systemName: pin.waypoint.symbol,
                                              withConfiguration: UIImage.SymbolConfiguration(pointSize: 11, weight: .bold)))
        icon.tintColor = .white
        icon.contentMode = .center
        icon.frame = bounds
        addSubview(icon)
        isAccessibilityElement = true
        accessibilityLabel = pin.title
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) is not supported") }
}
