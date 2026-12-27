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

    /// App Store Connect wants every orientation from an iPad app, and the same version in each extension.
    @Test func theAppIsForIPhoneAndItsExtensionsHaveItsVersion() throws {
        let folder = try #require(Bundle.main.builtInPlugInsURL)
        let extensions = try FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil)
            .filter { $0.pathExtension == "appex" }.compactMap(Bundle.init(url:))
        #expect(extensions.count == 2)
        let version = try #require(Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String)
        #expect(version.contains(/^\d+\.\d+/))
        for bundle in [Bundle.main] + extensions {
            let info = try #require(bundle.infoDictionary)
            #expect(info["UIDeviceFamily"] as? [Int] == [1], "\(bundle.bundlePath)")
            #expect(info["CFBundleShortVersionString"] as? String == version)
            #expect(info["CFBundleVersion"] as? String == Bundle.main.infoDictionary?["CFBundleVersion"] as? String)
        }
    }

    /// Each one has its reason in docs/app-review-notes.md, which Apple asks for.
    @Test func theAppDeclaresTheBackgroundWorkItDoes() {
        #expect(Bundle.main.infoDictionary?["UIBackgroundModes"] as? [String] == ["bluetooth-central", "bluetooth-peripheral", "location", "audio"])
    }

    /// Without it, a shared place could only be handed over on a pasteboard.
    @Test func theExtensionsShareAFolderWithTheApp() throws {
        let group = try #require(Bundle.main.infoDictionary?["N250AppGroup"] as? String)
        #expect(group.hasPrefix("group.") && AppGroup.folder != nil && AppGroup.ownFolder == AppGroup.folder)
        let extensions = try FileManager.default.contentsOfDirectory(at: #require(Bundle.main.builtInPlugInsURL), includingPropertiesForKeys: nil)
            .filter { $0.pathExtension == "appex" }.compactMap(Bundle.init(url:))
        #expect(extensions.count == 2 && extensions.allSatisfy { $0.infoDictionary?["N250AppGroup"] as? String == group })
    }

    @Test func theBikeIconExists() {
        for name in [BikeSymbol.filled, BikeSymbol.outline, "bicycle"] { #expect(UIImage(systemName: name) != nil, "\(name)") }
    }

    @Test func distancesNeverReadAThousandMetres() {
        #expect([994, 995, 999.9, 1_000].map(Format.distance) == ["990 m", "1.0 km", "1.0 km", "1.0 km"])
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
