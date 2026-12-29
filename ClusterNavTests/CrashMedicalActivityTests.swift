import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct CrashMedicalActivityTests {
    @Test func olderActivityStateWithoutMedicalLineStillDecodes() throws {
        let state = RideActivityAttributes.ContentState(symbol: "arrow.up", headline: "100 m", detail: "",
                                                        arrival: nil, remaining: "", warning: false)
        let data = try JSONEncoder().encode(state)
        var object = try #require(try JSONSerialization.jsonObject(with: data) as? [String: Any])
        object.removeValue(forKey: "medicalLine")
        let oldData = try JSONSerialization.data(withJSONObject: object)
        let decoded = try JSONDecoder().decode(RideActivityAttributes.ContentState.self, from: oldData)
        #expect(decoded.medicalLine == nil)
    }

    @Test func medicalLineIsOptionalAndSurvivesAStaleGuidancePresentation() async {
        let timers = ManualRideTimers(clock: ManualClock())
        let sink = FakeActivitySink()
        let activity = RideLiveActivity(enabled: true, sink: sink, timers: timers, now: { timers.clock.wallNow })
        activity.start(destination: "Destination")
        activity.setMedicalLine("Allergy")
        await activity.settle()
        #expect(sink.updatedStates.last?.medicalLine == "Allergy")
        #expect(sink.updatedStates.last?.expired.medicalLine == "Allergy")
        activity.setMedicalLine(nil)
        await activity.settle()
        #expect(sink.updatedStates.last?.medicalLine == nil)
    }
}
