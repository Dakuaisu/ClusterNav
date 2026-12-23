import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct AppReviewTests {
    @Test func thePrivacyManifestIsInTheAppAndNamesWhatItUses() throws {
        let url = try #require(Bundle.main.url(forResource: "PrivacyInfo", withExtension: "xcprivacy"))
        let plist = try #require(try PropertyListSerialization.propertyList(from: Data(contentsOf: url), format: nil) as? [String: Any])
        let used = try #require(plist["NSPrivacyAccessedAPITypes"] as? [[String: Any]])
        #expect(used.count == 1 && used[0]["NSPrivacyAccessedAPITypeReasons"] as? [String] == ["CA92.1"] && plist["NSPrivacyTracking"] as? Bool == false)
    }

    /// Somebody trying the app out may well have refused location.
    @Test func aSimulatedRideNeedsNoLocationPermission() {
        let h = RideHarness()
        h.model.locationAuthorization = { .denied }
        h.model.setSimulationMode(true)
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: false)
        h.model.startNavigation()
        h.wait(2)
        #expect(h.model.isRiding && h.model.health.directionEligible && h.model.guidance?.step != nil)
    }
}
