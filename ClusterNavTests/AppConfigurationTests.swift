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
