import RideCore
import Testing
@testable import ClusterNav

struct MotionTimestampTests {
    private func time(_ milliseconds: Int) -> MonotonicInstant { MonotonicInstant(offset: .milliseconds(milliseconds)) }

    @Test func mapsSensorUptimeWithoutRestampingOrAcceptingOldSamples() throws {
        var admission = MotionTimestampAdmission()
        admission.begin(receivedUptime: 99.9, before: time(9_800), at: time(9_800))
        let firstResult = admission.accept(timestamp: 100, receivedUptime: 100.1, before: time(10_000), at: time(10_000))
        let first = try #require(firstResult)
        #expect(abs(first.duration(since: time(9_850)).seconds) < 0.001)
        #expect(admission.accept(timestamp: 100, receivedUptime: 100.2, before: time(10_100), at: time(10_100)) == nil)
        #expect(admission.accept(timestamp: 99, receivedUptime: 100.2, before: time(10_100), at: time(10_100)) == nil)
        #expect(admission.accept(timestamp: 100.4, receivedUptime: 100.2, before: time(10_100), at: time(10_100)) == nil)
        #expect(admission.accept(timestamp: .nan, receivedUptime: 100.2, before: time(10_100), at: time(10_100)) == nil)
        let nextResult = admission.accept(timestamp: 100.2, receivedUptime: 100.2, before: time(10_100), at: time(10_100))
        let next = try #require(nextResult)
        #expect(next > first)
    }

    @Test func missingRawClockNeverRestampsAMotionSample() {
        var admission = MotionTimestampAdmission()
        #expect(admission.accept(timestamp: 100, receivedUptime: nil, before: time(10_000), at: time(10_000)) == nil)
    }

    @Test func sleepGapRejectsBufferedSamplesUntilANewMeasurement() throws {
        var admission = MotionTimestampAdmission()
        admission.begin(receivedUptime: 99.9, before: time(9_800), at: time(9_800))
        #expect(admission.accept(timestamp: 100, receivedUptime: 100.1, before: time(10_000), at: time(10_000)) != nil)
        #expect(admission.accept(timestamp: 100.15, receivedUptime: 100.2, before: time(20_100), at: time(20_100)) == nil)
        #expect(admission.accept(timestamp: 100.19, receivedUptime: 100.21, before: time(20_110), at: time(20_110)) == nil)
        #expect(admission.accept(timestamp: 100.22, receivedUptime: 100.23, before: time(20_130), at: time(20_130)) == nil)
        let result = admission.accept(timestamp: 100.26, receivedUptime: 100.27, before: time(20_170), at: time(20_170))
        let fresh = try #require(result)
        #expect(abs(fresh.duration(since: time(20_110)).seconds) < 0.001)
    }

    @Test func sleepInsideTheCurrentClockReadCannotRestampBufferedMotion() {
        var admission = MotionTimestampAdmission()
        admission.begin(receivedUptime: 99.9, before: time(9_800), at: time(9_800))
        #expect(admission.accept(timestamp: 100, receivedUptime: 100.1, before: time(10_000), at: time(10_000)) != nil)
        #expect(admission.accept(timestamp: 100.15, receivedUptime: 100.2,
                                 before: time(10_050), at: time(20_100)) == nil)
        #expect(admission.accept(timestamp: 100.19, receivedUptime: 100.21,
                                 before: time(20_100), at: time(20_110)) == nil)
        #expect(admission.accept(timestamp: 100.22, receivedUptime: 100.23,
                                 before: time(20_120), at: time(20_130)) == nil)
        #expect(admission.accept(timestamp: 100.28, receivedUptime: 100.29,
                                 before: time(20_180), at: time(20_190)) != nil)
    }

    @Test func shortSleepInsideTheClockReadIsIncludedInSampleAge() throws {
        var admission = MotionTimestampAdmission()
        admission.begin(receivedUptime: 99.9, before: time(9_800), at: time(9_800))
        #expect(admission.accept(timestamp: 100, receivedUptime: 100.1, before: time(10_000), at: time(10_000)) != nil)
        let result = admission.accept(timestamp: 100.15, receivedUptime: 100.2,
                                      before: time(10_050), at: time(10_250))
        let measured = try #require(result)
        #expect(abs(measured.duration(since: time(10_000)).seconds) < 0.001)
    }

    @Test func sleepInsideTheSessionBaselineDoesNotMakeOldSamplesFresh() {
        var admission = MotionTimestampAdmission()
        admission.begin(receivedUptime: 100.1, before: time(0), at: time(10_000))
        #expect(admission.accept(timestamp: 100.11, receivedUptime: 100.12,
                                 before: time(10_010), at: time(10_020)) == nil)
        #expect(admission.accept(timestamp: 100.13, receivedUptime: 100.14,
                                 before: time(10_030), at: time(10_040)) == nil)
        #expect(admission.accept(timestamp: 100.19, receivedUptime: 100.2,
                                 before: time(10_100), at: time(10_110)) != nil)
    }

    @Test func equalRawTimeAfterSleepDoesNotMakeAnOldSampleFresh() {
        var admission = MotionTimestampAdmission()
        admission.begin(receivedUptime: 99.9, before: time(0), at: time(0))
        #expect(admission.accept(timestamp: 100, receivedUptime: 100,
                                 before: time(10_000), at: time(10_000)) == nil)
        #expect(admission.accept(timestamp: 100.02, receivedUptime: 100.03,
                                 before: time(10_020), at: time(10_030)) == nil)
        #expect(admission.accept(timestamp: 100.06, receivedUptime: 100.07,
                                 before: time(10_060), at: time(10_070)) != nil)
    }

    @Test func smallSensorLeadCannotReviveBufferedSamplesAfterSleep() {
        var admission = MotionTimestampAdmission()
        admission.begin(receivedUptime: 99.9, before: time(0), at: time(0))
        #expect(admission.accept(timestamp: 99.981, receivedUptime: 100.0005,
                                 before: time(10_000), at: time(10_000)) == nil)
        #expect(admission.accept(timestamp: 100.001, receivedUptime: 100.002,
                                 before: time(10_002), at: time(10_002)) == nil)
        #expect(admission.accept(timestamp: 100.06, receivedUptime: 100.061,
                                 before: time(10_060), at: time(10_061)) != nil)
    }

    @Test func sparseFreshSamplesRemainUsableAcrossAwakeIntervals() {
        var admission = MotionTimestampAdmission()
        admission.begin(receivedUptime: 100, before: time(0), at: time(0))
        #expect(admission.accept(timestamp: 100.9, receivedUptime: 101,
                                 before: time(1_000), at: time(1_000)) != nil)
        #expect(admission.accept(timestamp: 101.9, receivedUptime: 102,
                                 before: time(2_000), at: time(2_000)) != nil)
    }

    @Test func normalDelayedSamplesRemainFreshWithoutRestamping() throws {
        var admission = MotionTimestampAdmission()
        admission.begin(receivedUptime: 100, before: time(0), at: time(0))
        for index in 1...300 {
            let sample = 100 + Double(index) * 0.02
            let now = index * 20 + 100
            let result = admission.accept(timestamp: sample, receivedUptime: sample + 0.1,
                                          before: time(now - 1), at: time(now))
            if index <= 2 {
                #expect(result == nil)
            } else {
                let measured = try #require(result)
                #expect(abs(measured.duration(since: time(index * 20 - 50)).seconds) < 0.002)
            }
        }
    }

    @Test func aNewSessionRejectsSamplesFromBeforeItsClockBaseline() {
        var admission = MotionTimestampAdmission()
        admission.begin(receivedUptime: 100.2, before: time(10_000), at: time(10_000))
        #expect(admission.accept(timestamp: 100.19, receivedUptime: 100.21, before: time(10_010), at: time(10_010)) == nil)
        #expect(admission.accept(timestamp: 100.22, receivedUptime: 100.23, before: time(10_030), at: time(10_030)) == nil)
        #expect(admission.accept(timestamp: 100.26, receivedUptime: 100.27, before: time(10_070), at: time(10_070)) != nil)
    }

    @Test func aFailedInitialClockReadRequiresANewBaseline() {
        var admission = MotionTimestampAdmission()
        admission.begin(receivedUptime: nil, before: time(10_000), at: time(10_000))
        #expect(admission.accept(timestamp: 100, receivedUptime: 100.1, before: time(10_100), at: time(10_100)) == nil)
        #expect(admission.accept(timestamp: 100.2, receivedUptime: 100.2, before: time(10_200), at: time(10_200)) != nil)
    }

    @Test func rawClockConversionRejectsFailureAndInvalidTimespecs() {
        #expect(MotionUptimeClock.seconds(status: 0, seconds: 123, nanoseconds: 250_000_000) == 123.25)
        #expect(MotionUptimeClock.seconds(status: -1, seconds: 123, nanoseconds: 0) == nil)
        #expect(MotionUptimeClock.seconds(status: 0, seconds: -1, nanoseconds: 0) == nil)
        #expect(MotionUptimeClock.seconds(status: 0, seconds: 123, nanoseconds: 1_000_000_000) == nil)
    }

    @Test func rawClockCanBeReadWithoutRegressing() throws {
        let first = try #require(MotionUptimeClock.read())
        let second = try #require(MotionUptimeClock.read())
        #expect(first >= 0 && second >= first)
    }

    @Test func roundingCannotAdmitASampleAtTheFreshnessCutoff() {
        var admission = MotionTimestampAdmission()
        admission.begin(receivedUptime: 200.2, before: time(0), at: time(0))
        #expect(admission.accept(timestamp: 200.75, receivedUptime: 200.95,
                                 before: time(1_000), at: time(1_000)) == nil)
        #expect(admission.accept(timestamp: 200.7501, receivedUptime: 200.95,
                                 before: time(1_000), at: time(1_000)) != nil)
    }

    @Test func rawClockNanosecondTruncationCannotAdmitACutoffSample() {
        var admission = MotionTimestampAdmission()
        admission.begin(receivedUptime: 200.200000041, before: time(0), at: time(0))
        let sensor = Double(200.750000041666).nextDown
        #expect(admission.accept(timestamp: sensor, receivedUptime: 200.950000041,
                                 before: time(1_000), at: time(1_000)) == nil)
    }

    @Test func sensorLeadAtTheToleranceFailsClosedButJustInsideCanPass() {
        var admission = MotionTimestampAdmission()
        admission.begin(receivedUptime: 99.8, before: time(0), at: time(0))
        #expect(admission.accept(timestamp: 100.05, receivedUptime: 100,
                                 before: time(200), at: time(200)) == nil)
        #expect(admission.accept(timestamp: 100.049, receivedUptime: 100,
                                 before: time(200), at: time(200)) != nil)
    }
}
