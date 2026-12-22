import Foundation
import RideCore

extension AppModel {
    func previewFavourite(_ id: UUID) -> String? {
        if let reason = previewBlocker { return reason }
        guard let place = favourites.items.first(where: { $0.id == id }) else { return "That favourite is no longer saved." }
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
}
