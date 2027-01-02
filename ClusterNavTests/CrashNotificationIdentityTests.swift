import Foundation
import Testing
@testable import ClusterNav

struct CrashNotificationIdentityTests {
    @MainActor @Test func emergencyReplacesTheCountdownWithoutAnAllClearActionOrAlarm() {
        let id = UUID()
        let initial = SystemCrashNotifications.request(id, emergency: false)
        let end = SystemCrashNotifications.request(id, emergency: true)
        #expect(end.identifier == initial.identifier && end.content.categoryIdentifier.isEmpty)
        #expect(end.content.interruptionLevel == .timeSensitive && end.content.sound == nil)
        #expect(end.content.body.contains("emergency options"))
    }

    @Test func onlyTheExplicitOkayActionWithAnIncidentIdentifierIsAccepted() {
        let incident = UUID()
        let request = CrashNotificationIdentity.request(for: incident)
        #expect(CrashNotificationIdentity.incident(request: request, action: CrashNotificationIdentity.okayAction) == incident)
        #expect(CrashNotificationIdentity.incident(request: request, action: "other") == nil)
        #expect(CrashNotificationIdentity.incident(request: "crash.not-a-uuid", action: CrashNotificationIdentity.okayAction) == nil)
        #expect(CrashNotificationIdentity.incident(request: incident.uuidString, action: CrashNotificationIdentity.okayAction) == nil)
    }
}
