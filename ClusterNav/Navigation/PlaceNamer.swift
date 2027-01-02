import CoreLocation
import RideCore

/// A short name for a point on the map; nil without a connection or when there is none.
enum PlaceNamer {
    @MainActor static func name(_ place: Coordinate) async -> String? {
        guard !Task.isCancelled else { return nil }
        let location = CLLocation(latitude: place.latitude, longitude: place.longitude)
        let geocoder = CLGeocoder()
        let timeout = SystemRideTimers().schedule(after: .seconds(15)) { geocoder.cancelGeocode() }
        defer { timeout.cancel() }
        let cancel: @MainActor @Sendable () -> Void = { geocoder.cancelGeocode() }
        let mark = await withTaskCancellationHandler {
            try? await geocoder.reverseGeocodeLocation(location).first
        } onCancel: { Task { @MainActor in cancel() } }
        guard let mark, !Task.isCancelled else { return nil }
        return mark.areasOfInterest?.first ?? mark.name ?? mark.subLocality ?? mark.locality
    }
}
