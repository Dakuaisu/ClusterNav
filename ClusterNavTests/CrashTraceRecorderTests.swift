import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct CrashTraceRecorderTests {
    private func time(_ milliseconds: Int) -> MonotonicInstant { MonotonicInstant(offset: .milliseconds(milliseconds)) }
    private func sample(_ milliseconds: Int, g: Double = 1) -> CrashMotionSample {
        CrashMotionSample(measuredAt: time(milliseconds), totalAccelerationG: .init(x: 0, y: 0, z: -g),
                          gravityG: .init(x: 0, y: 0, z: -1), rotationRadians: .init(x: 0, y: 0, z: 0))
    }

    @Test func recordingIsOptInBoundedAndContainsNoCoordinates() throws {
        let defaults = UserDefaults(suiteName: "CrashTraceTests-\(UUID())")!
        let recorder = CrashTraceRecorder(defaults: defaults)
        recorder.record(sample(0), at: time(0))
        recorder.peak(at: time(0))
        #expect(recorder.export() == nil)
        recorder.setEnabled(true)
        recorder.recordAltitude(12.5, measuredAt: time(900), at: time(900))
        for ms in stride(from: 0, through: 1_500, by: 100) { recorder.record(sample(ms, g: ms == 1_000 ? 5 : 1), at: time(ms)) }
        recorder.peak(at: time(1_000))
        recorder.record(sample(1_600), at: time(1_600))
        let text = try #require(recorder.export())
        #expect(text.contains("total_x_g") && text.contains("relative_altitude_m") && text.contains("12.500") && text.contains("5.000"))
        #expect(!text.localizedCaseInsensitiveContains("latitude") && !text.localizedCaseInsensitiveContains("longitude"))
        #expect(recorder.sampleCount <= 128)
        recorder.setEnabled(false)
        #expect(recorder.export() == nil)
    }

    @Test func staleFutureAndRepeatedSamplesAreNotRecorded() {
        let recorder = CrashTraceRecorder(defaults: UserDefaults(suiteName: "CrashTraceTests-\(UUID())")!)
        recorder.setEnabled(true)
        recorder.record(sample(0), at: time(1_000))
        recorder.record(sample(2_000), at: time(1_000))
        recorder.record(sample(1_000), at: time(1_000))
        recorder.record(sample(1_000), at: time(1_100))
        recorder.peak(at: time(1_000))
        #expect(recorder.sampleCount == 1)
    }

    @Test func aTraceWithoutAnImpactStillReportsMotionDeliveryGaps() throws {
        let recorder = CrashTraceRecorder(defaults: UserDefaults(suiteName: "CrashTraceTests-\(UUID())")!)
        recorder.setEnabled(true)
        recorder.record(sample(0), at: time(0))
        recorder.record(sample(100), at: time(100))
        recorder.record(sample(1_000), at: time(1_000))
        let text = try #require(recorder.export())
        #expect(text.contains("samples_received=3") && text.contains("maximum_gap_seconds=0.900"))
        #expect(!text.localizedCaseInsensitiveContains("latitude") && !text.localizedCaseInsensitiveContains("longitude"))
    }
}
