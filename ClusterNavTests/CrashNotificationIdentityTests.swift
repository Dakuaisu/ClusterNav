import Foundation
import Testing
@testable import ClusterNav

struct CrashNotificationIdentityTests {
    @Test func onlyTheExplicitOkayActionWithAnIncidentIdentifierIsAccepted() {
        let incident = UUID()
        let request = CrashNotificationIdentity.request(for: incident)
        #expect(CrashNotificationIdentity.incident(request: request, action: CrashNotificationIdentity.okayAction) == incident)
        #expect(CrashNotificationIdentity.incident(request: request, action: "other") == nil)
        #expect(CrashNotificationIdentity.incident(request: "crash.not-a-uuid", action: CrashNotificationIdentity.okayAction) == nil)
        #expect(CrashNotificationIdentity.incident(request: incident.uuidString, action: CrashNotificationIdentity.okayAction) == nil)
    }
}
