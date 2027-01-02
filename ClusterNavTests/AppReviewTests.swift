import Foundation
import RideCore
import SwiftUI
import Testing
import UIKit
import XCTest
@testable import ClusterNav

private final class LicenceLoadThread: @unchecked Sendable {
    private let lock = NSLock()
    private var main: Bool?
    func record() { lock.lock(); defer { lock.unlock() }; main = Thread.isMainThread }
    var wasMain: Bool? { lock.lock(); defer { lock.unlock() }; return main }
}

@MainActor
final class RideCueRenderingTests: XCTestCase {
    func testJustRideDetailsRenderInLightAppearanceAtLargestText() async throws {
        let h = RideHarness()
        h.model.startFreeRide()
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let previous = scene.windows.first { $0.isKeyWindow }
        let window = UIWindow(windowScene: scene)
        window.overrideUserInterfaceStyle = .light
        window.traitOverrides.preferredContentSizeCategory = .accessibilityExtraExtraExtraLarge
        defer { window.isHidden = true; previous?.makeKeyAndVisible() }
        let content = FreeRideView(coveredTop: .constant(0), coveredBottom: .constant(0), opensDetailsOnAppearance: true)
            .environment(h.model)
            .environment(\.dynamicTypeSize, .accessibility5)
        let host = UIHostingController(rootView: content)
        window.rootViewController = host
        window.makeKeyAndVisible()
        try await Task.sleep(for: .milliseconds(700))
        XCTAssertNotNil(host.presentedViewController)
        let image = UIGraphicsImageRenderer(bounds: window.bounds).image { _ in
            XCTAssertTrue(window.drawHierarchy(in: window.bounds, afterScreenUpdates: true))
        }
        let attachment = XCTAttachment(image: image)
        attachment.name = "just-ride-details-light-largest"
        attachment.lifetime = .keepAlways
        add(attachment)
    }

    func testCloseTurnsRenderOnACompactScreenAtLargestText() async throws {
        let h = RideHarness()
        h.startRide()
        guard case .navigating(let pending) = h.model.stage else { return XCTFail("Ride did not start") }
        let fix = AdmittedFix(sample: LocationSample(coordinate: h.office, horizontalAccuracy: 5, timestamp: h.clock.wallNow),
                              measuredAt: h.clock.now, expiresAt: h.clock.now + .seconds(5))
        h.spy.lastFix = fix
        h.model.warnsOfBends = true
        h.spy.sharpBend = SharpBend(isLeft: true, isHairpin: true, distanceMetres: 50, isHeavy: true, along: 500)
        let first = GuidanceStep(maneuver: .turnLeft, distanceMetres: 110, roadText: "First Cross")
        let following = GuidanceStep(maneuver: .turnRight, distanceMetres: 30)
        h.spy.onSnapshot?(NavigationSnapshot(session: h.session, generation: RouteGeneration(0), observedAt: h.clock.now,
                                             state: .active, step: first, remainingMetres: 4_000, remainingSeconds: 600,
                                             measurementAt: h.clock.now, followingStep: following))
        XCTAssertTrue(h.model.health.directionEligible)
        XCTAssertEqual(h.model.guidance?.followingStep?.distanceMetres, 30)
        XCTAssertNotNil(h.model.bend)
        XCTAssertEqual(ActiveRideView.spokenCue(first, following: following),
                       "Turn left in 110 metres. First Cross. Then turn right 30 metres after this turn.")

        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let previous = scene.windows.first { $0.isKeyWindow }
        let window = UIWindow(windowScene: scene)
        window.frame = CGRect(x: 0, y: 0, width: 375, height: 600)
        defer { window.isHidden = true; previous?.makeKeyAndVisible() }
        for cockpit in [false, true] {
            let content = ActiveRideView(pending: pending, showingCockpit: .constant(cockpit),
                                         coveredTop: .constant(0), coveredBottom: .constant(0))
                .environment(h.model)
                .environment(\.dynamicTypeSize, .accessibility5)
                .background(Color.black)
            window.rootViewController = UIHostingController(rootView: content)
            window.makeKeyAndVisible()
            window.layoutIfNeeded()
            try await Task.sleep(for: .milliseconds(600))
            XCTAssertEqual(window.bounds.width, 375, accuracy: 0.5)
            XCTAssertEqual(window.bounds.height, 600, accuracy: 0.5)
            let renderer = UIGraphicsImageRenderer(bounds: window.bounds)
            let image = renderer.image { _ in XCTAssertTrue(window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)) }
            let attachment = XCTAttachment(image: image)
            attachment.name = cockpit ? "close-turns-cockpit-375-largest" : "close-turns-map-375-largest"
            attachment.lifetime = .keepAlways
            add(attachment)
        }
    }
}

@MainActor
struct AppReviewTests {
    @Test func motionUsageDescriptionExplainsOptionalCrashDetection() throws {
        let text = try #require(Bundle.main.infoDictionary?["NSMotionUsageDescription"] as? String)
        #expect(text.localizedCaseInsensitiveContains("crash") && text.localizedCaseInsensitiveContains("turn"))
    }

    /// Apple refuses an upload that uses one of these APIs without its reason. scripts/privacy-check.sh finds the uses.
    @Test func thePrivacyManifestIsInTheAppAndNamesWhatItUses() throws {
        let url = try #require(Bundle.main.url(forResource: "PrivacyInfo", withExtension: "xcprivacy"))
        let plist = try #require(try PropertyListSerialization.propertyList(from: Data(contentsOf: url), format: nil) as? [String: Any])
        let used = try #require(plist["NSPrivacyAccessedAPITypes"] as? [[String: Any]])
        var reasons: [String: Set<String>] = [:]
        for entry in used {
            let category = try #require(entry["NSPrivacyAccessedAPIType"] as? String)
            #expect(reasons[category] == nil, "\(category) is declared twice")
            reasons[category] = Set(try #require(entry["NSPrivacyAccessedAPITypeReasons"] as? [String]))
        }
        #expect(reasons == [
            "NSPrivacyAccessedAPICategoryUserDefaults": ["CA92.1"],
            // The routing library looks at its own tile files.
            "NSPrivacyAccessedAPICategoryFileTimestamp": ["C617.1"],
            // Whether an offline map fits, and showing how much room there is.
            "NSPrivacyAccessedAPICategoryDiskSpace": ["85F4.1", "E174.1"],
        ])
        #expect(plist["NSPrivacyTracking"] as? Bool == false)
        #expect((plist["NSPrivacyTrackingDomains"] as? [Any])?.isEmpty == true && (plist["NSPrivacyCollectedDataTypes"] as? [Any])?.isEmpty == true)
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

    /// App Store Connect has the same two addresses, and Apple opens both.
    @Test func theAppOpensThePagesTheListingNames() {
        #expect(WebPages.privacyPolicy.absoluteString == "https://dakuaisu.github.io/ClusterNav/privacy.html")
        #expect(WebPages.support.absoluteString == "https://dakuaisu.github.io/ClusterNav/support.html")
    }

    @Test func sizesNeverReadAThousandMegabytes() {
        #expect([999_499_999, 999_500_000, 1_630_000_000, 400, 0, -1, 999_499, 999_500, 4_223].map(Format.bytes) == ["999 MB", "1.0 GB", "1.6 GB", "1 kB", "0 MB", "--", "999 kB", "1 MB", "4 kB"])
    }

    /// A purpose that leaves out a use is a reason to refuse the app.
    @Test func theBluetoothQuestionCoversADisplayTheRiderFitted() {
        #expect((Bundle.main.infoDictionary?["NSBluetoothAlwaysUsageDescription"] as? String)?.contains("display") == true)
    }

    @Test func theBikeIconExists() {
        for name in [BikeSymbol.filled, BikeSymbol.outline, "bicycle"] { #expect(UIImage(systemName: name) != nil, "\(name)") }
    }

    @Test func distancesNeverReadAThousandMetres() {
        #expect([994, 995, 999.9, 1_000].map(Format.distance) == ["990 m", "1.0 km", "1.0 km", "1.0 km"])
    }

    @Test func theAccessibleTurnIncludesTheFollowingTurnAfterTheFirst() {
        let first = GuidanceStep(maneuver: .turnLeft, distanceMetres: 110)
        let following = GuidanceStep(maneuver: .turnRight, distanceMetres: 30)
        #expect(ActiveRideView.spokenCue(first, following: following) == "Turn left in 110 metres. Then turn right 30 metres after this turn.")
    }

    /// Turning any of these into a whole number would end the app.
    @Test(arguments: [Double.nan, Double.infinity, -Double.infinity, Double.greatestFiniteMagnitude, -1e30])
    func whatCannotBeTrueIsNotShownAsANumber(_ value: Double) {
        #expect(Format.distance(value) == "--" && Format.metres(value) == "--" && Format.duration(value) == "--" && Format.clock(value) == "--")
    }

    @Test func timesAndHeightsAreShortened() {
        #expect(Format.distance(-20) == "0 m" && Format.metres(-12.4) == "-12 m" && Format.metres(900.6) == "901 m")
        #expect(Format.duration(20) == "1 min" && Format.duration(5_400) == "1 h 30 min")
        #expect(Format.clock(65) == "1:05" && Format.clock(3_845) == "1:04:05" && Format.clock(-5) == "0:00")
    }

    @Test func recapSecondsRollOverToMinutes() {
        #expect(RideRecapDetailView.summaryTime(59.4) == "59 sec")
        #expect(RideRecapDetailView.summaryTime(59.5) == "1 min")
    }

    @Test func aSharedRouteHasOnlyOneGPXExtension() {
        #expect(SharedGPX(name: "Hill route.GPX") { nil }.fileName == "Hill route.gpx")
        #expect(SharedGPX(name: "Hill route") { nil }.fileName == "Hill route.gpx")
    }

    @Test func aPlaceWithoutANameIsCalledByWhereItIs() {
        let place = Coordinate(latitude: 12.97, longitude: 77.59)!
        #expect(RideView.title("Ooty", at: place) == "Ooty" && RideView.title("", at: place) == "12.97000, 77.59000")
    }

    /// Its clause about "any part of the software" would leave the folder's own licence arguable.
    @Test func theOpenHUDFolderIsLeftOutOfTheAppsLicence() {
        #expect(LicenceView.paragraphs(of: .own).first?.text.contains("hud/LICENSE") == true)
    }

    /// Reading and parsing the bundled licence should not hold up the screen.
    @Test func licenceParagraphsLoadOffTheMainThread() async {
        let thread = LicenceLoadThread()
        let paragraphs = await LicenceView.load(.own) { file in
            thread.record()
            return LicenceView.paragraphs(of: file)
        }
        #expect(!paragraphs.isEmpty && thread.wasMain == false)
    }

    @Test func theLicencesComeWithTheApp() {
        let own = LicenceView.paragraphs(of: .own), others = LicenceView.paragraphs(of: .others)
        #expect(own.contains { $0.text.hasPrefix("Required Notice: Copyright 2026 Dakuaisu") })
        #expect(own.contains { $0.isHeading && $0.text == "Noncommercial Purposes" })
        #expect(own.contains { $0.text == "Any noncommercial purpose is a permitted purpose." })
        for name in ["Mano K", "th4rv4", "Sumedh Sankhe", "davi <davi@agst.dev>", "Google LLC", "Open-Meteo.com", "END OF TERMS AND CONDITIONS"] {
            #expect(others.contains { $0.text.contains(name) }, "\(name)")
        }
        let offline = LicenceView.paragraphs(of: .offline)
        for name in ["OpenStreetMap contributors", "Open Database License", "MapLibre contributors", "Protomaps LLC", "SIL OPEN FONT LICENSE", "Mapzen"] {
            #expect(offline.contains { $0.text.contains(name) }, "\(name)")
        }
        #expect((own + others + offline).allSatisfy { !$0.text.contains(/^[#>]|\]\(|[`*\n]/) })
    }

    @Test func theOfflineMapDataIsCredited() {
        #expect(LicenceView.paragraphs(of: .others).contains { $0.text.contains("OpenStreetMap contributors") && $0.text.contains("Open Database License") && $0.text.contains("the app can download") })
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
