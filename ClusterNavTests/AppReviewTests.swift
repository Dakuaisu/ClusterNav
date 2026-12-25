import Foundation
import RideCore
import Testing
import UIKit
@testable import ClusterNav

@MainActor
struct AppReviewTests {
    @Test func thePrivacyManifestIsInTheAppAndNamesWhatItUses() throws {
        let url = try #require(Bundle.main.url(forResource: "PrivacyInfo", withExtension: "xcprivacy"))
        let plist = try #require(try PropertyListSerialization.propertyList(from: Data(contentsOf: url), format: nil) as? [String: Any])
        let used = try #require(plist["NSPrivacyAccessedAPITypes"] as? [[String: Any]])
        #expect(used.count == 1 && used[0]["NSPrivacyAccessedAPITypeReasons"] as? [String] == ["CA92.1"] && plist["NSPrivacyTracking"] as? Bool == false)
    }

    @Test func theBikeIconExists() {
        for name in [BikeSymbol.filled, BikeSymbol.outline, "bicycle"] { #expect(UIImage(systemName: name) != nil, "\(name)") }
    }

    @Test func theLicencesComeWithTheApp() {
        let own = LicenceView.paragraphs(of: .own), others = LicenceView.paragraphs(of: .others)
        #expect(own.contains { $0.text.hasPrefix("Required Notice: Copyright 2026 Dakuaisu") })
        #expect(own.contains { $0.isHeading && $0.text == "Noncommercial Purposes" })
        #expect(own.contains { $0.text == "Any noncommercial purpose is a permitted purpose." })
        for name in ["Mano K", "th4rv4", "Sumedh Sankhe", "davi <davi@agst.dev>", "Google LLC", "END OF TERMS AND CONDITIONS"] {
            #expect(others.contains { $0.text.contains(name) }, "\(name)")
        }
        #expect((own + others).allSatisfy { !$0.text.contains(/^[#>]|\]\(|[`*\n]/) })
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
