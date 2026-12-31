import CarPlay
import MapKit
import RideCore

@MainActor
enum CarPlayTripBuilder {
    static func make(_ trip: CarPlayTrip, previewTag: String = "Current ride") -> CPTrip {
        let origin = MKMapItem(placemark: MKPlacemark(coordinate: location(trip.origin)))
        let destination = MKMapItem(placemark: MKPlacemark(coordinate: location(trip.destination)))
        destination.name = trip.title
        let choices = trip.choices.enumerated().map { index, option in
            let name = option.name.isEmpty ? "Route" : option.name
            let distance = Format.distance(option.distanceMetres)
            let choice = CPRouteChoice(summaryVariants: [name],
                                       additionalInformationVariants: [distance, "\(distance) · \(previewTag)"],
                                       selectionSummaryVariants: [Format.duration(option.expectedSeconds), "Route \(index + 1)"])
            return choice
        }
        return CPTrip(origin: origin, destination: destination, routeChoices: choices)
    }

    static func routeID(for choice: CPRouteChoice, in trip: CarPlayTrip) -> RouteOption.ID? {
        guard let index = trip.choices.indices.first(where: { choice.selectionSummaryVariants?.contains("Route \($0 + 1)") == true }) else {
            return nil
        }
        return trip.choices[index].id
    }

    private static func location(_ coordinate: Coordinate) -> CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: coordinate.latitude, longitude: coordinate.longitude)
    }
}
