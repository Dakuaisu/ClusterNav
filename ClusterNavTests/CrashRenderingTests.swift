import RideCore
import SwiftUI
import UIKit
import XCTest
@testable import ClusterNav

final class CrashRenderingTests: XCTestCase {
    @MainActor
    private func scrollViews(in view: UIView) -> [UIScrollView] {
        ((view as? UIScrollView).map { [$0] } ?? []) + view.subviews.flatMap { scrollViews(in: $0) }
    }

    @MainActor
    func testEmergencyScreenRendersAtAccessibilitySizeWithoutContactingAnyone() async throws {
        let timers = ManualRideTimers(clock: ManualClock())
        let motion = FakeCrashMotion()
        let notifications = FakeCrashNotifications()
        let alarm = FakeCrashAlarm()
        var dependencies = AppDependencies.virtual(timers)
        dependencies.crashMotion = motion
        dependencies.crashNotifications = notifications
        dependencies.crashAlarm = alarm
        let model = AppModel(configuration: AppConfiguration(navigationProvider: .apple, googleAPIKey: nil,
                                                              liveNavigationAuthorized: false, provenStatusProfile: nil),
                             defaults: UserDefaults(suiteName: "CrashRendering-\(UUID())")!,
                             provider: SpyProvider(), dependencies: dependencies)
        XCTAssertTrue(model.crashEmergency.save(.init(emergencyNumber: "112", contactNumber: "5550101",
                                                       medicalLine: "Allergy", showMedicalOnLockScreen: false)))
        model.crashWatch.setEnabled(true)
        model.crashWatch.setRideActive(true)
        model.crashWatch.possibleCrash()
        let incident = try XCTUnwrap(model.crashWatch.incident)
        notifications.onFailure?(incident.id)
        let content = CrashAlertView().environment(model).environment(\.dynamicTypeSize, .accessibility3)
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let previous = scene.windows.first { $0.isKeyWindow }
        let window = UIWindow(windowScene: scene)
        window.frame = scene.coordinateSpace.bounds
        window.rootViewController = UIHostingController(rootView: content)
        window.makeKeyAndVisible()
        defer { window.isHidden = true; previous?.makeKeyAndVisible() }
        window.layoutIfNeeded()
        for _ in 0..<20 { await Task.yield() }
        func capture(_ name: String) async throws {
            let renderer = UIGraphicsImageRenderer(bounds: window.bounds)
            let image = renderer.image { _ in XCTAssertTrue(window.drawHierarchy(in: window.bounds, afterScreenUpdates: true)) }
            let encoded = await Task.detached { image.pngData() }.value
            let decoded = try XCTUnwrap(UIImage(data: try XCTUnwrap(encoded)))
            XCTAssertGreaterThan(decoded.size.width, 300)
            XCTAssertGreaterThan(decoded.size.height, 700)
            let attachment = XCTAttachment(image: decoded)
            attachment.name = name
            attachment.lifetime = .keepAlways
            add(attachment)
        }
        try await capture("crash-notification-failure-large-text")
        timers.advance(by: .seconds(30))
        XCTAssertEqual(model.crashWatch.incident?.phase, .emergency)
        window.layoutIfNeeded()
        for _ in 0..<20 { await Task.yield() }
        try await capture("crash-emergency-large-text")
        let scroll = try XCTUnwrap(scrollViews(in: window).first { $0.contentSize.height > $0.bounds.height + 1 })
        let bottom = max(0, scroll.contentSize.height - scroll.bounds.height + scroll.adjustedContentInset.bottom)
        scroll.setContentOffset(CGPoint(x: 0, y: bottom), animated: false)
        window.layoutIfNeeded()
        for _ in 0..<20 { await Task.yield() }
        XCTAssertGreaterThan(scroll.contentOffset.y, 0)
        try await capture("crash-emergency-large-text-scrolled")
    }
}
