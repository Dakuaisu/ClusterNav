import CoreLocation
import RideCore

/// A short name for a point on the map; nil without a connection or when there is none.
enum PlaceNamer {
    static func name(_ place: Coordinate) async -> String? {
        let location = CLLocation(latitude: place.latitude, longitude: place.longitude)
        guard let mark = try? await CLGeocoder().reverseGeocodeLocation(location).first else { return nil }
        return mark.areasOfInterest?.first ?? mark.name ?? mark.subLocality ?? mark.locality
    }
}
