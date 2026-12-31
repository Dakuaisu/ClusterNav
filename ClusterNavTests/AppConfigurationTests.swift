import Foundation
import RideCore
import Testing
@testable import ClusterNav

struct AppConfigurationTests {
    func config(_ provider: NavigationProviderKind, key: String?, authorised: Bool) -> AppConfiguration {
        AppConfiguration(navigationProvider: provider, googleAPIKey: key, liveNavigationAuthorized: authorised,
                         provenStatusProfile: nil)
    }

    @Test func appleIsUnmeteredWithoutKey() {
        #expect(config(.apple, key: nil, authorised: false).liveRoutePolicy == .unmetered)
    }

    @Test func googleWithoutKeyIsDisabled() {
        #expect(config(.google, key: nil, authorised: true).liveRoutePolicy == .disabled(reason: "No Google API key configured"))
    }

    @Test func googleKeyWithoutAuthorisationStaysDisabled() {
        #expect(config(.google, key: "k", authorised: false).liveRoutePolicy
            == .disabled(reason: "Google eligibility/billing gates not passed"))
    }

    @Test func authorisedGoogleIsMeteredWithLocalLimits() {
        #expect(config(.google, key: "k", authorised: true).liveRoutePolicy
            == .metered(RouteRequestLimits(perDay: 20, perMonth: 600)))
    }

    @Test func aPackHostGivesTheCatalogueAddress() {
        var configuration = config(.apple, key: nil, authorised: false)
        #expect(configuration.packCatalogue == nil, "none in this repository")
        configuration.packHost = "packs.example.org"
        #expect(configuration.packCatalogue?.absoluteString == "https://packs.example.org/v1/catalog.json")
        configuration.packHost = AppConfiguration.packHost(" name.github.io/clusternav-maps ")
        #expect(configuration.packCatalogue?.absoluteString == "https://name.github.io/clusternav-maps/v1/catalog.json")
        #expect(AppConfiguration.packHost("packs.example.org") == "packs.example.org")
        for text in ["", "maps", "https://example.org", "example.org/", "example.org/a/b", "example.org/..", "example.org/a?b", "me@example.org/a", "$(N250_PACK_HOST)"] {
            #expect(AppConfiguration.packHost(text) == nil, "\(text)")
        }
    }

    /// Whatever it holds: a misspelt key would hide the maps without a word.
    @Test func theBuildCarriesThePackHostKey() {
        #expect(Bundle.main.infoDictionary?["N250PackHost"] is String)
    }

    @Test func onlyThisMachineCanStandInForThePackHost() {
        let configured = URL(string: "https://packs.example.org/v1/catalog.json")
        func used(_ text: String?) -> String? { AppConfiguration.packCatalogue(configured: configured, override: text)?.absoluteString }
        for text in ["http://127.0.0.1:8788/v1/catalog.json", "http://127.0.0.1/catalog.json", "file:///tmp/packs/v1/catalog.json"] {
            #expect(used(text) == text && AppConfiguration.packCatalogue(configured: nil, override: text)?.absoluteString == text)
        }
        for text in [nil, "", "https://example.org/v1/catalog.json", "https://127.0.0.1/v1/catalog.json", "http://localhost:8788/v1/catalog.json",
                     "http://127.0.0.1.example.org/v1/catalog.json", "http://127.0.0.1:8788/other.json", "http://127.0.0.1@example.org/catalog.json", "file:///tmp/other.json"] {
            #expect(used(text) == configured?.absoluteString, "\(text ?? "nil")")
        }
        #expect(AppConfiguration.packCatalogue(configured: nil, override: "https://example.org/v1/catalog.json") == nil)
    }

    @Test func onlyAHostNameIsTakenForARelay() {
        #expect(AppConfiguration.relayHost(" relay.name.workers.dev\n") == "relay.name.workers.dev")
        for text in ["", " ", "$(N250_GROUP_RELAY_HOST)", "https://relay.example.dev", "relay.example.dev/join", "relay..dev", ".", "-relay.dev", "relay"] {
            #expect(AppConfiguration.relayHost(text) == nil, "\(text)")
        }
    }

    @Test func defaultBuildIsAppleWithNoGoogleKey() {
        let loaded = AppConfiguration.load(bundle: .main)
        #expect(loaded.navigationProvider == .apple)
        #expect(loaded.googleAPIKey == nil)
    }

    @Test func weatherHostAcceptsOnlyAHostNameAndMayBeEmpty() {
        #expect(AppConfiguration.load(info: ["N250WeatherHost": " api.open-meteo.com\n"]).weatherHost == "api.open-meteo.com")
        for host in ["", " ", "$(N250_WEATHER_HOST)", "https://api.open-meteo.com", "api.open-meteo.com/v1", "weather..com"] {
            #expect(AppConfiguration.load(info: ["N250WeatherHost": host]).weatherHost == nil, "\(host)")
        }
        #expect(AppConfiguration.load(info: [:]).weatherHost == nil)
    }
}
