import Foundation
import RideCore

extension AppModel {
    func previewFavourite(_ id: UUID) -> String? {
        if let reason = previewBlocker { return reason }
        guard let place = savedPlace(id) else { return "That favourite is no longer saved." }
        selectedTab = .ride
        linkMessage = nil
        navigate(to: place)
        return nil
    }

    private var previewBlocker: String? {
        guard recoveryOffer == nil, ride == nil else {
            return "Finish or discard your unfinished ride before opening another route."
        }
        switch stage {
        case .choosing, .failed:
            break
        default:
            return "Finish or cancel the current route before opening another route."
        }
        return nil
    }

    func previewSavedPlace(_ shortcut: Shortcut) -> String? {
        if let reason = previewBlocker { return reason }
        let place = shortcut == .home ? places.home : places.work
        guard let place else {
            selectedTab = .ride
            return shortcut == .home
                ? "Set Home when you confirm a destination on the Ride screen."
                : "Set Work when you confirm a destination on the Ride screen."
        }
        selectedTab = .ride
        linkMessage = nil
        navigate(to: place)
        return nil
    }

    /// For shortcuts made earlier: also a favourite that Home or Work has since taken the name of.
    func savedPlace(_ id: UUID) -> Favourite? {
        ([places.home, places.work].compactMap { $0 } + favourites.items).first { $0.id == id }
    }

    /// Everything Siri knows by name.
    var spokenPlaces: [Favourite] {
        let own = [places.home, places.work].compactMap { $0 }
        return own + favourites.items.filter { item in
            !own.contains { $0.id == item.id || $0.label.caseInsensitiveCompare(item.label) == .orderedSame }
        }
    }

    /// A saved place is ridden to at once; anything Siri had to look up is only shown.
    func rideByVoice(_ ride: SavedPlaceShortcutHandoff.Ride) -> String? {
        if let reason = previewBlocker { return reason }
        switch ride {
        case .home:
            startsWhenReady = true
            return previewSavedPlace(.home).map(notStarting)
        case .favourite(let id):
            startsWhenReady = true
            return previewFavourite(id).map(notStarting)
        case .place(let place):
            selectedTab = .ride
            linkMessage = nil
            navigate(to: place)
            return nil
        case .free:
            selectedTab = .ride
            startFreeRide()
            return asksForFreeRideLocation ? nil : freeRideMessage
        }
    }

    private func notStarting(_ reason: String) -> String {
        startsWhenReady = false
        return reason
    }

    /// Siri's answer. The route itself is asked for once the app is in front.
    func showRouteByVoice(to name: String, handoff: SavedPlaceShortcutHandoff = .shared) async -> String {
        if let reason = previewBlocker { return reason }
        guard let place = await placeByName(name) else { return "I couldn't find \(name)." }
        handoff.enqueue(ride: .place(place))
        return "Here's the route to \(place.label)."
    }

    func placeByName(_ name: String) async -> Favourite? {
        if let own = spokenPlaces.first(where: { $0.label.caseInsensitiveCompare(name) == .orderedSame }) { return own }
        return await lookUpPlace(name)
    }
}
