import RideCore
import Testing
@testable import ClusterNav

struct MotionTimestampTests {
    private func time(_ milliseconds: Int) -> MonotonicInstant { MonotonicInstant(offset: .milliseconds(milliseconds)) }

    @Test func mapsSensorUptimeWithoutRestampingOrAcceptingOldSamples() throws {
        var admission = MotionTimestampAdmission()
        let firstResult = admission.accept(timestamp: 100, receivedUptime: 100.1, at: time(10_000))
        let first = try #require(firstResult)
        #expect(abs(first.duration(since: time(9_900)).seconds) < 0.001)
        #expect(admission.accept(timestamp: 100, receivedUptime: 100.2, at: time(10_100)) == nil)
        #expect(admission.accept(timestamp: 99, receivedUptime: 100.2, at: time(10_100)) == nil)
        #expect(admission.accept(timestamp: 100.4, receivedUptime: 100.2, at: time(10_100)) == nil)
        #expect(admission.accept(timestamp: .nan, receivedUptime: 100.2, at: time(10_100)) == nil)
        let nextResult = admission.accept(timestamp: 100.2, receivedUptime: 100.2, at: time(10_100))
        let next = try #require(nextResult)
        #expect(next > first)
    }
}
