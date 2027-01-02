import CoreLocation
import Observation
import RideCore

/// Works out where the bike was left once its link is gone, and keeps that in the store.
@MainActor
@Observable
final class ParkedBikeCoordinator {
    static let ridingMetresPerSecond = 3.0
    /// Faster than anyone walks away from a parked bike.
    static let walkingMetresPerSecond = 2.2

    private(set) var isLocating = false
    @ObservationIgnored var authorization: () -> CLAuthorizationStatus = { .notDetermined }
    @ObservationIgnored var isInBackground: () -> Bool = { false }
    @ObservationIgnored private let store: ParkedBikeStore
    @ObservationIgnored private let locator: ParkingLocator
    @ObservationIgnored private let clock: RideClock
    /// The link was lost on the move, so the bike is wherever the rider next stops.
    @ObservationIgnored private var parksWhenStopped = false
    /// Faster than walking since the last saved spot.
    @ObservationIgnored private var rodeOn = false
    /// The rider asked for the position being looked for.
    @ObservationIgnored private var locatesForRider = false

    init(store: ParkedBikeStore, locator: ParkingLocator, clock: RideClock) {
        self.store = store
        self.locator = locator
        self.clock = clock
    }

    /// The bike's link is gone, but it was still moving when last seen.
    var isOnTheMove: Bool { parksWhenStopped && rodeOn }

    func saveHere() { locate(manual: true, orUse: nil) }

    func bikeConnected() {
        parksWhenStopped = false
        if !locatesForRider {
            locator.cancel()
            isLocating = false
        }
        store.bikeConnected()
    }

    func bikeLeft(at recent: LocationSample?, duringRide: Bool) {
        guard store.automatic else { return }
        let now = clock.wallNow
        // A link lost at speed is only a bad link; the ride goes on to where it really ends.
        if duringRide, let recent, (recent.speed ?? 0) > Self.ridingMetresPerSecond,
           FixRequirement(maxAge: 15, maxAccuracy: 100).accepts(recent, now: now) {
            parksWhenStopped = true
            rodeOn = true
            return
        }
        parksWhenStopped = false
        if let recent, FixRequirement(maxAge: 15, maxAccuracy: 30).accepts(recent, now: now) {
            return store.save(recent, manual: false)
        }
        locate(manual: false, orUse: recent)
    }

    /// After losing the link on the move: every stop from then on may be the last one.
    func moved(to sample: LocationSample) {
        guard parksWhenStopped, let speed = sample.speed else { return }
        if speed > Self.walkingMetresPerSecond { rodeOn = true }
        guard rodeOn, speed < 1, store.automatic, (0...30).contains(sample.horizontalAccuracy) else { return }
        rodeOn = false
        store.save(sample, manual: false)
    }

    /// The ride, or one leg of it, ends without the bike's link, so this may be where it is parked. Called before
    /// positions stop: with the phone locked, iOS lets an app go on with them but not begin.
    func rideEnds(at last: LocationSample?, ridesOn: Bool = false) {
        if isOnTheMove, store.automatic { locate(manual: false, orUse: last) }
        parksWhenStopped = parksWhenStopped && ridesOn
        rodeOn = false
    }

    /// Never asks for permission itself: a disconnection is no moment for a prompt.
    private func locate(manual: Bool, orUse fallback: LocationSample?) {
        // The ignition is often turned off right after asking for it.
        if !manual, locatesForRider { return }
        switch authorization() {
        case .authorizedAlways, .authorizedWhenInUse: break
        default:
            store.missed(manual: manual)
            return
        }
        let isRefused = !manual && authorization() == .authorizedWhenInUse && isInBackground()
        isLocating = true
        locatesForRider = manual
        locator.locate { [weak self] sample in
            guard let self else { return }
            (isLocating, locatesForRider) = (false, false)
            let usable = fallback.flatMap {
                FixRequirement(maxAge: 60, maxAccuracy: 100).accepts($0, now: self.clock.wallNow) ? $0 : nil
            }
            if let sample = sample ?? usable { store.save(sample, manual: manual) } else { store.missed(manual: manual, needsAlways: isRefused) }
        }
    }
}
