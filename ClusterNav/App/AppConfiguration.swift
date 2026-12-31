import Foundation
import RideCore

enum NavigationProviderKind: String {
    /// Apple MapKit car-profile routing (owner decision 2026-11-12).
    case apple
    /// Google Navigation SDK; needs the SDK linked, a key and GATE-1/GATE-2.
    case google
}

/// Build-time configuration read from Info.plist (populated from Config/*.xcconfig).
struct AppConfiguration {
    var navigationProvider: NavigationProviderKind
    var googleAPIKey: String?
    /// Set only after GATE-1 and GATE-2 pass and the owner authorises activation (task 10).
    var liveNavigationAuthorized: Bool
    /// The phone status layout known to work on Bajaj's one-colour dashboards.
    var provenStatusProfile: GeneralStatusProfile?
    /// The owner's relay for group rides, e.g. clusternav-relay.name.workers.dev.
    var groupRelayHost: String?
    /// Server with the list of offline maps, with a folder if it is in one. Without one the app offers none.
    var packHost: String?
    var weatherHost: String?

    var liveRoutePolicy: RouteRequestPolicy {
        switch navigationProvider {
        case .apple:
            return .unmetered
        case .google:
            guard googleAPIKey != nil else { return .disabled(reason: "No Google API key configured") }
            guard liveNavigationAuthorized else {
                return .disabled(reason: "Google eligibility/billing gates not passed")
            }
            return .metered(RouteRequestLimits())
        }
    }

    static func load(bundle: Bundle = .main) -> AppConfiguration {
        load(info: bundle.infoDictionary ?? [:])
    }

    static func load(info: [String: Any]) -> AppConfiguration {
        let key = (info["N250GoogleAPIKey"] as? String) ?? ""
        return AppConfiguration(
            navigationProvider: (info["N250NavigationProvider"] as? String).flatMap(NavigationProviderKind.init) ?? .apple,
            googleAPIKey: key.isEmpty || key.hasPrefix("$(") ? nil : key,
            liveNavigationAuthorized: (info["N250LiveNavigationAuthorized"] as? String) == "YES",
            provenStatusProfile: (info["N250StatusProfile"] as? String).flatMap(GeneralStatusProfile.init(rawValue:)),
            groupRelayHost: (info["N250GroupRelayHost"] as? String).flatMap(relayHost),
            packHost: (info["N250PackHost"] as? String).flatMap(packHost),
            weatherHost: (info["N250WeatherHost"] as? String).flatMap(relayHost)
        )
    }

    /// The list of offline maps on that server.
    var packCatalogue: URL? { packHost.flatMap { URL(string: "https://\($0)/v1/catalog.json") } }

    /// For tests and for trying a pack build on this Mac. No other host can be put here.
    static func packCatalogue(configured: URL?, override: String?) -> URL? {
        guard let text = override, let url = URL(string: text), url.lastPathComponent == "catalog.json" else { return configured }
        if url.scheme == "http", url.host(percentEncoded: false) == "127.0.0.1", url.user() == nil { return url }
        #if targetEnvironment(simulator)
        if url.isFileURL { return url }
        #endif
        return configured
    }

    /// Nil for anything that isn't a host name, such as a setting left empty or a whole address.
    /// A host, or a host and one folder such as name.github.io/maps.
    static func packHost(_ text: String) -> String? {
        let parts = text.trimmingCharacters(in: .whitespacesAndNewlines).split(separator: "/", maxSplits: 1, omittingEmptySubsequences: false)
        guard let host = parts.first.flatMap({ relayHost(String($0)) }) else { return nil }
        guard parts.count == 2 else { return host }
        return parts[1].wholeMatch(of: /[A-Za-z0-9][A-Za-z0-9._-]*/) == nil ? nil : "\(host)/\(parts[1])"
    }

    static func relayHost(_ text: String) -> String? {
        let host = text.trimmingCharacters(in: .whitespacesAndNewlines)
        return host.wholeMatch(of: /(?:[A-Za-z0-9](?:[A-Za-z0-9-]*[A-Za-z0-9])?\.)+[A-Za-z]{2,}/) == nil ? nil : host
    }
}
