import CarPlay
import MapKit
import RideCore

@MainActor
enum CarPlayTripBuilder {
    static func make(_ trip: CarPlayTrip) -> CPTrip {
        let origin = MKMapItem(placemark: MKPlacemark(coordinate: location(trip.origin)))
        let destination = MKMapItem(placemark: MKPlacemark(coordinate: location(trip.destination)))
        destination.name = trip.title
        let choices = trip.choices.map { option in
            let name = option.name.isEmpty ? "Route" : option.name
            let distance = Format.distance(option.distanceMetres)
            return CPRouteChoice(summaryVariants: [name], additionalInformationVariants: [distance],
                                 selectionSummaryVariants: [Format.duration(option.expectedSeconds)])
        }
        return CPTrip(origin: origin, destination: destination, routeChoices: choices)
    }

    static func option(for choice: CPRouteChoice, preview: CPTrip, model: CarPlayTrip) -> RouteOption? {
        guard let index = preview.routeChoices.firstIndex(of: choice), model.choices.indices.contains(index) else { return nil }
        return model.choices[index]
    }

    private static func location(_ coordinate: Coordinate) -> CLLocationCoordinate2D {
        CLLocationCoordinate2D(latitude: coordinate.latitude, longitude: coordinate.longitude)
    }
}
