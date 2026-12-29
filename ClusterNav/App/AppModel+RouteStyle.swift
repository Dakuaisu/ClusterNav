import RideCore

extension AppModel {
    var canPreferPaved: Bool { provider?.capabilities.prefersPaved ?? false }

    var twistiestRouteID: RouteOption.ID? {
        Twistiness.standout(routeOptions.map { $0.twistiness ?? 0 }).map { routeOptions[$0].id }
    }

    var canLookForTwistierRoute: Bool {
        guard canEditStops, !previewExpired, startStatus != .checking, case .unmetered = routeGate.policy else { return false }
        return twistySearch != .searching && twistiestRouteID == nil && preparedPreview?.context.preferences.avoidHighways == false
    }

    func lookForTwistierRoute() { searchTwistierRoute(automatically: false) }

    func searchTwistierRoute(automatically: Bool) {
        guard let preview = preparedPreview, let provider, canEditStops, !previewExpired, startStatus != .checking,
              case .unmetered = routeGate.policy, twistySearch != .searching,
              !preview.context.preferences.avoidHighways,
              automatically || canLookForTwistierRoute else { return }
        let selected = selectedRouteID
        routeStyle.search(preview.handle, provider: provider) { [weak self] option in
            guard let option else { return }
            self?.acceptTwistierRoute(option, handle: preview.handle, selected: selected)
        }
    }
}
