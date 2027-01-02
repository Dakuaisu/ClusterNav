import MapKit
import RideCore
import UIKit

@MainActor
final class CarPlayMapController: UIViewController, MKMapViewDelegate {
    let map = MKMapView()
    private lazy var groupLayer = GroupMapLayer(map: map)
    private var route: MKPolyline?
    private var points: [Coordinate] = []
    private var rider: MKPointAnnotation?
    private var content: CarPlayMapContent?
    private var camera = FollowCamera()
    private var lastCourse: Double?
    private var follows = true

    override func loadView() {
        view = map
        map.delegate = self
        map.isUserInteractionEnabled = false
        map.showsUserLocation = false
        map.showsCompass = false
        groupLayer.isHidden = true
    }

    func show(_ next: CarPlayMapContent) {
        loadViewIfNeeded()
        let previous = content?.fix
        let wasPreview = content?.isPreview ?? false
        let routeChanged = points != next.line
        content = next
        if routeChanged {
            if let route { map.removeOverlay(route) }
            points = next.line
            route = nil
            if points.count >= 2 {
                let coordinates = points.map { CLLocationCoordinate2D(latitude: $0.latitude, longitude: $0.longitude) }
                let line = MKPolyline(coordinates: coordinates, count: coordinates.count)
                route = line
                map.addOverlay(line)
            }
        }
        groupLayer.show(next.markers, meeting: next.meeting, animated: false)
        if next.isPreview, (!wasPreview || routeChanged), let route {
            follows = false
            map.setVisibleMapRect(route.boundingMapRect, edgePadding: UIEdgeInsets(top: 50, left: 50, bottom: 50, right: 50), animated: false)
        } else if wasPreview, !next.isPreview {
            follows = true
        }
        guard let fix = next.fix else {
            if let rider { map.removeAnnotation(rider); self.rider = nil }
            return
        }
        let annotation: MKPointAnnotation
        if let rider { annotation = rider } else {
            annotation = MKPointAnnotation()
            annotation.title = "You"
            rider = annotation
            map.addAnnotation(annotation)
        }
        annotation.coordinate = CLLocationCoordinate2D(latitude: fix.coordinate.latitude, longitude: fix.coordinate.longitude)
        if follows, previous != fix || wasPreview != next.isPreview { follow(fix, metresToTurn: next.metresToTurn) }
    }

    func recenter() {
        follows = true
        if let fix = content?.fix { follow(fix, metresToTurn: content?.metresToTurn) }
        else if let route { map.setVisibleMapRect(route.boundingMapRect, edgePadding: UIEdgeInsets(top: 50, left: 50, bottom: 50, right: 50), animated: false) }
    }

    func zoom(by factor: Double) {
        guard factor.isFinite, factor > 0, factor != 1 else { return }
        if follows, let fix = content?.fix {
            if camera.nudge(by: factor < 1 ? -1 : 1) { follow(fix, metresToTurn: content?.metresToTurn) }
            return
        }
        let distance = min(max(map.camera.centerCoordinateDistance * factor, 150), 100_000)
        let next = MKMapCamera(lookingAtCenter: map.camera.centerCoordinate, fromDistance: distance,
                               pitch: map.camera.pitch, heading: map.camera.heading)
        map.setCamera(next, animated: false)
    }

    func pan(horizontal: CGFloat, vertical: CGFloat) {
        follows = false
        let point = CGPoint(x: map.bounds.midX + horizontal * map.bounds.width / 3,
                            y: map.bounds.midY + vertical * map.bounds.height / 3)
        map.setCenter(map.convert(point, toCoordinateFrom: map), animated: false)
    }

    private func follow(_ sample: LocationSample, metresToTurn: Double?) {
        let speed = max(sample.speed ?? 0, 0)
        if speed >= 2.5, let course = sample.course, course.isFinite, course >= 0 { lastCourse = course }
        let heading = lastCourse ?? 0
        camera.update(speed: speed, metresToTurn: metresToTurn)
        let ahead = sample.coordinate.moved(camera.aheadMetres, towards: heading) ?? sample.coordinate
        let next = MKMapCamera(lookingAtCenter: CLLocationCoordinate2D(latitude: ahead.latitude, longitude: ahead.longitude),
                               fromDistance: camera.distance, pitch: camera.pitch, heading: heading)
        map.setCamera(next, animated: false)
    }

    func mapView(_ mapView: MKMapView, rendererFor overlay: any MKOverlay) -> MKOverlayRenderer {
        guard let line = overlay as? MKPolyline else { return MKOverlayRenderer(overlay: overlay) }
        let renderer = MKPolylineRenderer(polyline: line)
        renderer.strokeColor = .systemBlue
        renderer.lineWidth = 6
        return renderer
    }

    func mapView(_ mapView: MKMapView, viewFor annotation: any MKAnnotation) -> MKAnnotationView? {
        if let friend = annotation as? FriendAnnotation { return groupLayer.view(for: friend) }
        if let meeting = annotation as? MeetingPointAnnotation { return groupLayer.view(for: meeting) }
        guard annotation === rider else { return nil }
        let view = MKMarkerAnnotationView(annotation: annotation, reuseIdentifier: nil)
        view.markerTintColor = .systemBlue
        view.glyphImage = UIImage(systemName: "location.fill")
        return view
    }

    func mapViewDidChangeVisibleRegion(_ mapView: MKMapView) { groupLayer.cameraMoved() }
}
