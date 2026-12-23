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
}
