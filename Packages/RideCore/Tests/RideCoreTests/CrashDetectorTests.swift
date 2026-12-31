import Foundation
import Testing
@testable import RideCore

@Suite("Crash detector")
struct CrashDetectorTests {
    private func time(_ milliseconds: Int) -> MonotonicInstant { MonotonicInstant(offset: .milliseconds(milliseconds)) }

    private func motion(_ milliseconds: Int, total: CrashVector = .init(x: 0, y: 0, z: -1),
                        gravity: CrashVector = .init(x: 0, y: 0, z: -1),
                        rotation: CrashVector = .init(x: 0, y: 0, z: 0.05)) -> CrashMotionSample {
        CrashMotionSample(measuredAt: time(milliseconds), totalAccelerationG: total, gravityG: gravity, rotationRadians: rotation)
    }

    private func fix(_ milliseconds: Int, speed: Double, accuracy: Double = 5) -> AdmittedFix {
        let sample = LocationSample(coordinate: Coordinate(latitude: 12.97, longitude: 77.59)!, horizontalAccuracy: accuracy,
                                    timestamp: Date(timeIntervalSince1970: Double(milliseconds) / 1_000), speed: speed)
        return AdmittedFix(sample: sample, measuredAt: time(milliseconds), expiresAt: time(milliseconds + 5_000))
    }

    private func positionFix(_ milliseconds: Int, northMetres: Double = 0, eastMetres: Double = 0, accuracy: Double = 0.5,
                             speed: Double? = nil, expiry: Int? = nil) -> AdmittedFix {
        let longitudeScale = 111_195 * cos(12.97 * Double.pi / 180)
        let coordinate = Coordinate(latitude: 12.97 + northMetres / 111_195, longitude: 77.59 + eastMetres / longitudeScale)!
        let sample = LocationSample(coordinate: coordinate, horizontalAccuracy: accuracy,
                                    timestamp: Date(timeIntervalSince1970: Double(milliseconds) / 1_000),
                                     speed: speed)
        return AdmittedFix(sample: sample, measuredAt: time(milliseconds), expiresAt: time(expiry ?? milliseconds + 5_000))
    }

    private func replayPositions(preSpeed: Double? = 9, preSpeedAccuracy: Double? = nil,
                                 freeFall: Bool = false, rotating: Bool = false,
                                 postFix: (Int) -> AdmittedFix?) -> (events: [CrashDetector.Event], confirmedAt: [Int]) {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        var detector = CrashDetector(tuning: tuning)
        var events: [CrashDetector.Event] = []
        var confirmedAt: [Int] = []
        for ms in stride(from: 0, through: 13_000, by: 100) {
            var received: [CrashDetector.Event] = []
            if ms == 0 || ms == 1_000 {
                var fix = positionFix(ms, speed: preSpeed)
                if let preSpeedAccuracy { fix.sample.speedAccuracy = preSpeedAccuracy }
                received += detector.accept(fix, at: time(ms))
            } else if ms >= 2_000, ms.isMultiple(of: 1_000), let fix = postFix(ms) {
                received += detector.accept(fix, at: time(ms))
            }
            if ms == 1_000, freeFall {
                for before in [920, 960, 990] {
                    received += detector.accept(motion(before, total: .init(x: 0, y: 0, z: 0)), at: time(before))
                }
            }
            let total = ms == 1_000 ? CrashVector(x: 0, y: 0, z: -5) : CrashVector(x: 0, y: 0, z: -1)
            let rotation = CrashVector(x: 0, y: 0, z: rotating && ms > 1_000 ? 1 : 0.05)
            received += detector.accept(motion(ms, total: total, rotation: rotation), at: time(ms))
            if !crashes(received).isEmpty { confirmedAt.append(ms) }
            events += received
        }
        return (events, confirmedAt)
    }

    private func replay(preSpeed: Double, impactG: Double, postSpeed: Double, freeFall: Bool = false,
                        tilted: Bool = false) -> [CrashDetector.Event] {
        var detector = CrashDetector()
        var events: [CrashDetector.Event] = []
        for index in 0...100 {
            let ms = index * 100
            if ms.isMultiple(of: 1_000) {
                events += detector.accept(fix(ms, speed: ms <= 1_000 ? preSpeed : postSpeed), at: time(ms))
            }
            if ms == 1_000, freeFall {
                for before in [920, 960, 990] {
                    events += detector.accept(motion(before, total: .init(x: 0, y: 0, z: 0)), at: time(before))
                }
            }
            let gravity: CrashVector = tilted && ms >= 2_000 ? .init(x: 1, y: 0, z: 0) : .init(x: 0, y: 0, z: -1)
            let total: CrashVector = ms == 1_000 ? .init(x: 0, y: 0, z: -impactG) : gravity
            events += detector.accept(motion(ms, total: total, gravity: gravity), at: time(ms))
        }
        return events
    }

    private func crashes(_ events: [CrashDetector.Event]) -> [CrashEvidence] {
        events.compactMap { if case .possibleCrash(let evidence) = $0 { evidence } else { nil } }
    }

    private func peaks(_ events: [CrashDetector.Event]) -> [CrashPeak] {
        events.compactMap { if case .peak(let peak) = $0 { peak } else { nil } }
    }

    @Test func aCrashNeedsImpactFreshSpeedLossAndSustainedStillness() throws {
        let events = replay(preSpeed: 9, impactG: 5, postSpeed: 0, tilted: true)
        let evidence = try #require(crashes(events).first)
        #expect(crashes(events).count == 1 && evidence.peakG >= 5)
        #expect(evidence.speedBeforeMetresPerSecond > 20 / 3.6 && evidence.speedAfterMetresPerSecond <= 1.5)
        #expect(!evidence.suspectedDrop && evidence.tilted)
    }

    @Test(arguments: [4_000, 6_000], 0..<32)
    func measuredZeroSpeedWithNoisyPositionsStillConfirmsAfterSettling(settlingMilliseconds: Int, seed: Int) {
        var state = UInt64(seed + 1)
        func noise() -> Double {
            var sum = 0.0
            for _ in 0..<12 {
                state = state &* 6_364_136_223_846_793_005 &+ 1_442_695_040_888_963_407
                sum += Double(state >> 11) / 9_007_199_254_740_992
            }
            return 3 * (sum - 6)
        }

        var detector = CrashDetector()
        var events: [CrashDetector.Event] = []
        for ms in stride(from: 0, through: 13_000, by: 100) {
            if ms == 0 || ms == 900 { events += detector.accept(positionFix(ms, speed: 9), at: time(ms)) }
            if ms >= 2_000, ms.isMultiple(of: 1_000) {
                events += detector.accept(positionFix(ms, northMetres: noise(), eastMetres: noise(),
                                                      accuracy: 5, speed: 0), at: time(ms))
            }
            let settling = ms > 1_000 && ms < 1_000 + settlingMilliseconds
            let strength = ms == 1_000 ? 5.0 : settling ? 1.3 : 1.0
            let rotation = CrashVector(x: 0, y: 0, z: settling ? 1 : 0.05)
            events += detector.accept(motion(ms, total: .init(x: 0, y: 0, z: -strength), rotation: rotation), at: time(ms))
        }
        #expect(crashes(events).map(\.measuredAt) == [time(1_000)], "settling \(settlingMilliseconds) ms, seed \(seed)")
    }

    @Test func aLatePreImpactPositionCannotSeedPostImpactStillness() {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        var detector = CrashDetector(tuning: tuning)
        var confirmedAt: [Int] = []
        _ = detector.accept(positionFix(0, speed: 9), at: time(0))
        _ = detector.accept(positionFix(1_000, speed: 9, expiry: 1_200), at: time(1_000))
        _ = detector.accept(motion(1_000, total: .init(x: 0, y: 0, z: -5)), at: time(1_000))
        _ = detector.accept(motion(1_100), at: time(1_100))
        _ = detector.accept(positionFix(900), at: time(1_100))
        for ms in stride(from: 1_200, through: 11_000, by: 100) {
            var received: [CrashDetector.Event] = []
            if ms >= 2_000, ms.isMultiple(of: 1_000) { received += detector.accept(positionFix(ms), at: time(ms)) }
            received += detector.accept(motion(ms), at: time(ms))
            if !crashes(received).isEmpty { confirmedAt.append(ms) }
        }
        #expect(confirmedAt.isEmpty)
    }

    @Test func missingStoppedSpeedCannotConfirmAfterASecondImpact() {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        var detector = CrashDetector(tuning: tuning)
        var events: [CrashDetector.Event] = []
        for ms in stride(from: 0, through: 13_000, by: 100) {
            if ms == 0 || ms == 1_000 { events += detector.accept(positionFix(ms, speed: 9), at: time(ms)) }
            if ms >= 2_000, ms.isMultiple(of: 1_000) { events += detector.accept(positionFix(ms), at: time(ms)) }
            let strength = ms == 1_000 ? 5.0 : ms == 7_000 ? 7.0 : 1.0
            events += detector.accept(motion(ms, total: .init(x: 0, y: 0, z: -strength)), at: time(ms))
        }
        #expect(peaks(events).map(\.measuredAt) == [time(1_000)])
        #expect(crashes(events).isEmpty)
    }

    @Test func entirelyMissingPostImpactSpeedCannotConfirmACrash() {
        let result = replayPositions { positionFix($0, accuracy: 5) }
        #expect(peaks(result.events).map(\.measuredAt) == [time(1_000)])
        #expect(crashes(result.events).isEmpty)
    }

    @Test func missingPreImpactSpeedCannotConfirmEvenWithMeasuredStop() {
        let result = replayPositions(preSpeed: nil) { positionFix($0, speed: 0) }
        #expect(peaks(result.events).count == 1 && peaks(result.events).first?.speedBeforeMetresPerSecond == nil)
        #expect(crashes(result.events).isEmpty)
    }

    @Test func nilSpeedFixCannotConfirmOrClearFreshMeasuredStillness() {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        var detector = CrashDetector(tuning: tuning)
        var events: [CrashDetector.Event] = []
        for ms in stride(from: 0, through: 6_900, by: 100) {
            if ms == 0 || ms == 1_000 { events += detector.accept(fix(ms, speed: 9), at: time(ms)) }
            if ms >= 2_000, ms.isMultiple(of: 1_000) { events += detector.accept(fix(ms, speed: 0), at: time(ms)) }
            let total = ms == 1_000 ? CrashVector(x: 0, y: 0, z: -5) : CrashVector(x: 0, y: 0, z: -1)
            events += detector.accept(motion(ms, total: total), at: time(ms))
        }
        #expect(crashes(events).isEmpty)
        #expect(detector.accept(positionFix(7_000, northMetres: 100, accuracy: 5), at: time(7_000)).isEmpty)
        #expect(crashes(detector.accept(motion(7_000), at: time(7_000))).map(\.measuredAt) == [time(1_000)])
    }

    @Test(arguments: [-1.0, -Double.infinity, Double.infinity, Double.nan, 3.01])
    func invalidMeasuredSpeedAccuracyCannotSupplyPreImpactSpeed(accuracy: Double) {
        let result = replayPositions(preSpeedAccuracy: accuracy) { positionFix($0) }
        #expect(peaks(result.events).count == 1)
        #expect(peaks(result.events).first?.speedBeforeMetresPerSecond == nil)
        #expect(crashes(result.events).isEmpty)
    }

    @Test(arguments: [-1.0, -Double.infinity, Double.infinity, Double.nan, 3.01])
    func invalidMeasuredSpeedAccuracyCannotSupplyStoppedSpeed(accuracy: Double) {
        let result = replayPositions { ms in
            var fix = positionFix(ms, speed: 0)
            fix.sample.speedAccuracy = accuracy
            return fix
        }
        #expect(peaks(result.events).count == 1 && crashes(result.events).isEmpty)
    }

    @Test func resumedMeasuredMovementCannotConfirmAfterMissingSpeed() {
        let result = replayPositions { ms in
            ms < 7_000 ? positionFix(ms) : positionFix(ms, speed: 9)
        }
        #expect(peaks(result.events).count == 1 && crashes(result.events).isEmpty)
    }

    @Test func oneMeasuredMovingFixInterruptsMeasuredStillness() {
        let result = replayPositions { ms in
            positionFix(ms, speed: ms <= 3_000 || ms >= 6_000 ? 0 : ms == 5_000 ? 9 : nil)
        }
        #expect(peaks(result.events).count == 1 && result.confirmedAt == [11_000])
        #expect(crashes(result.events).map(\.measuredAt) == [time(1_000)])
    }

    @Test func missingSpeedMovementDoesNotInterruptMeasuredStoppedEvidence() {
        let result = replayPositions { ms in
            if ms <= 3_000 { return positionFix(ms, speed: 0) }
            return positionFix(ms, northMetres: Double(ms - 4_000) * 0.003)
        }
        #expect(peaks(result.events).count == 1 && result.confirmedAt == [7_000])
        #expect(crashes(result.events).map(\.measuredAt) == [time(1_000)])
    }

    @Test(arguments: [6_500, 7_000])
    func interleavedMeasuredMovementCannotBeHiddenByANewerUnknownFix(measuredAt: Int) {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        var detector = CrashDetector(tuning: tuning)
        var events: [CrashDetector.Event] = []
        var confirmedAt: [Int] = []
        for ms in stride(from: 0, through: 13_000, by: 100) {
            var received: [CrashDetector.Event] = []
            if ms == 0 || ms == 1_000 { received += detector.accept(positionFix(ms, speed: 9), at: time(ms)) }
            if ms == 2_000 || ms == 3_000 || (ms >= 8_000 && ms.isMultiple(of: 1_000)) {
                received += detector.accept(positionFix(ms, speed: 0), at: time(ms))
            } else if ms >= 4_000, ms <= 7_000, ms.isMultiple(of: 1_000) {
                received += detector.accept(positionFix(ms), at: time(ms))
            }
            if ms == 7_000 { received += detector.accept(positionFix(measuredAt, speed: 9), at: time(ms)) }
            let total = ms == 1_000 ? CrashVector(x: 0, y: 0, z: -5) : CrashVector(x: 0, y: 0, z: -1)
            received += detector.accept(motion(ms, total: total), at: time(ms))
            if !crashes(received).isEmpty { confirmedAt.append(ms) }
            events += received
        }
        #expect(peaks(events).count == 1 && confirmedAt == [13_000])
        #expect(crashes(events).map(\.measuredAt) == [time(1_000)])
    }

    @Test func newerUnknownPositionDoesNotBlockAnOlderFreshStoppedFix() {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        var detector = CrashDetector(tuning: tuning)
        var confirmedAt: [Int] = []
        for ms in stride(from: 0, through: 10_000, by: 100) {
            var received: [CrashDetector.Event] = []
            if ms == 0 || ms == 1_000 { received += detector.accept(fix(ms, speed: 9), at: time(ms)) }
            if ms == 4_000 {
                received += detector.accept(positionFix(ms, accuracy: 20), at: time(ms))
                received += detector.accept(fix(3_500, speed: 0), at: time(ms))
            }
            if ms >= 5_000, ms.isMultiple(of: 1_000) { received += detector.accept(fix(ms, speed: 0), at: time(ms)) }
            let total = ms == 1_000 ? CrashVector(x: 0, y: 0, z: -5) : CrashVector(x: 0, y: 0, z: -1)
            received += detector.accept(motion(ms, total: total), at: time(ms))
            if !crashes(received).isEmpty { confirmedAt.append(ms) }
        }
        #expect(confirmedAt == [9_000])
    }

    @Test func resumedMeasuredStoppedSpeedCanConfirmTheCrash() throws {
        let result = replayPositions { ms in
            ms < 7_000 ? positionFix(ms) : positionFix(ms, speed: 0)
        }
        #expect(crashes(result.events).count == 1)
        let evidence = try #require(crashes(result.events).first)
        #expect(evidence.measuredAt == time(1_000) && evidence.speedBeforeMetresPerSecond == 9)
        #expect(result.confirmedAt == [12_000])
    }

    @Test(arguments: [2, 3], [5.0, 20.0])
    func unknownPositionsPreserveFreshMeasuredStop(nilCount: Int, accuracy: Double) throws {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        var detector = CrashDetector(tuning: tuning)
        let resume = 4_000 + nilCount * 1_000
        var events: [CrashDetector.Event] = []
        var confirmedAt: [Int] = []
        for ms in stride(from: 0, through: 9_000, by: 100) {
            var received: [CrashDetector.Event] = []
            if ms == 0 || ms == 1_000 { received += detector.accept(fix(ms, speed: 9), at: time(ms)) }
            if ms == 2_000 || ms == 3_000 || (ms >= resume && ms.isMultiple(of: 1_000)) {
                received += detector.accept(fix(ms, speed: 0), at: time(ms))
            } else if ms >= 4_000, ms < resume, ms.isMultiple(of: 1_000) {
                received += detector.accept(positionFix(ms, northMetres: ms == 5_000 ? accuracy : 0,
                                                        accuracy: accuracy), at: time(ms))
            }
            let total = ms == 1_000 ? CrashVector(x: 0, y: 0, z: -5) : CrashVector(x: 0, y: 0, z: -1)
            received += detector.accept(motion(ms, total: total), at: time(ms))
            if !crashes(received).isEmpty { confirmedAt.append(ms) }
            events += received
        }
        #expect(confirmedAt == [7_000])
        let evidence = try #require(crashes(events).first)
        #expect(crashes(events).count == 1 && evidence.measuredAt == time(1_000) && evidence.peakG == 5)
    }

    @Test(arguments: [5.0, 20.0])
    func unknownPositionsCannotExtendMeasuredStopExpiry(accuracy: Double) {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        tuning.stillness = .seconds(6)
        tuning.confirmationLimit = .seconds(15)
        var detector = CrashDetector(tuning: tuning)
        var events: [CrashDetector.Event] = []
        for ms in stride(from: 0, through: 12_000, by: 100) {
            if ms == 0 || ms == 1_000 { events += detector.accept(fix(ms, speed: 9), at: time(ms)) }
            if ms == 2_000 || ms == 3_000 { events += detector.accept(fix(ms, speed: 0), at: time(ms)) }
            if ms >= 4_000, ms.isMultiple(of: 1_000) {
                events += detector.accept(positionFix(ms, accuracy: accuracy), at: time(ms))
            }
            let total = ms == 1_000 ? CrashVector(x: 0, y: 0, z: -5) : CrashVector(x: 0, y: 0, z: -1)
            events += detector.accept(motion(ms, total: total), at: time(ms))
        }
        #expect(peaks(events).count == 1 && crashes(events).isEmpty)
    }

    @Test func frequentUnknownPositionsCannotExtendAnExpiredMeasuredStopInterval() {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        tuning.stillness = .seconds(6)
        tuning.confirmationLimit = .seconds(20)
        var detector = CrashDetector(tuning: tuning)
        var confirmedAt: [Int] = []
        for ms in stride(from: 0, through: 14_100, by: 100) {
            var received: [CrashDetector.Event] = []
            if ms == 0 || ms == 1_000 { received += detector.accept(fix(ms, speed: 9), at: time(ms)) }
            if ms == 2_000 || ms == 3_000 { received += detector.accept(fix(ms, speed: 0), at: time(ms)) }
            if ms >= 3_100, (ms - 3_100).isMultiple(of: 1_000) {
                received += detector.accept(positionFix(ms, accuracy: 5), at: time(ms))
            }
            let total = ms == 1_000 ? CrashVector(x: 0, y: 0, z: -5) : CrashVector(x: 0, y: 0, z: -1)
            received += detector.accept(motion(ms, total: total), at: time(ms))
            if !crashes(received).isEmpty { confirmedAt.append(ms) }
        }
        #expect(confirmedAt.isEmpty)
    }

    @Test(arguments: [5.0, 20.0])
    func unknownDisplacementDoesNotResetMeasuredStoppedStillness(accuracy: Double) {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        var detector = CrashDetector(tuning: tuning)
        var confirmedAt: [Int] = []
        for ms in stride(from: 0, through: 12_000, by: 100) {
            var received: [CrashDetector.Event] = []
            if ms == 0 || ms == 1_000 { received += detector.accept(fix(ms, speed: 9), at: time(ms)) }
            if ms == 2_000 || ms == 3_000 || (ms >= 6_000 && ms.isMultiple(of: 1_000)) {
                received += detector.accept(fix(ms, speed: 0), at: time(ms))
            } else if ms == 4_000 || ms == 5_000 {
                received += detector.accept(positionFix(ms, northMetres: ms == 5_000 ? 100 : 0,
                                                        accuracy: accuracy), at: time(ms))
            }
            let total = ms == 1_000 ? CrashVector(x: 0, y: 0, z: -5) : CrashVector(x: 0, y: 0, z: -1)
            received += detector.accept(motion(ms, total: total), at: time(ms))
            if !crashes(received).isEmpty { confirmedAt.append(ms) }
        }
        #expect(confirmedAt == [7_000])
    }

    @Test(arguments: [-1.0, 1.0])
    func resumedMeasuredStopIgnoresPositionDisplacement(direction: Double) {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        var detector = CrashDetector(tuning: tuning)
        var confirmedAt: [Int] = []
        for ms in stride(from: 0, through: 12_000, by: 100) {
            var received: [CrashDetector.Event] = []
            if ms == 0 || ms == 1_000 {
                received += detector.accept(fix(ms, speed: 9), at: time(ms))
            } else if ms == 2_000 || ms == 3_000 {
                received += detector.accept(positionFix(ms, accuracy: 5, speed: 0), at: time(ms))
            } else if ms == 4_000 || ms == 5_000 {
                received += detector.accept(positionFix(ms, northMetres: direction * Double(ms - 3_000) / 100,
                                                        accuracy: 20), at: time(ms))
            } else if ms >= 6_000, ms.isMultiple(of: 1_000) {
                received += detector.accept(positionFix(ms, northMetres: direction * 30, accuracy: 5, speed: 0), at: time(ms))
            }
            let total = ms == 1_000 ? CrashVector(x: 0, y: 0, z: -5) : CrashVector(x: 0, y: 0, z: -1)
            received += detector.accept(motion(ms, total: total), at: time(ms))
            if !crashes(received).isEmpty { confirmedAt.append(ms) }
        }
        #expect(confirmedAt == [7_000])
    }

    @Test func measuredStopCannotOverrideTheDropOrMotionGuards() {
        let drop = replayPositions(freeFall: true) { positionFix($0, speed: 0) }
        let moving = replayPositions(rotating: true) { positionFix($0, speed: 0) }
        #expect(peaks(drop.events).first?.suspectedDrop == true && crashes(drop.events).isEmpty)
        #expect(peaks(moving.events).count == 1 && crashes(moving.events).isEmpty)
    }

    @Test func speedBumpsPotholesAndHardBrakingDoNotConfirmACrash() {
        #expect(crashes(replay(preSpeed: 9, impactG: 2.5, postSpeed: 9)).isEmpty)
        #expect(crashes(replay(preSpeed: 9, impactG: 5, postSpeed: 9)).isEmpty)
        #expect(crashes(replay(preSpeed: 9, impactG: 1.2, postSpeed: 0)).isEmpty)
    }

    @Test func aParkedDropAndAnEjectedPhoneAreMarkedAsDrops() {
        let parked = replay(preSpeed: 0, impactG: 5, postSpeed: 0, freeFall: true)
        let ejected = replay(preSpeed: 9, impactG: 5, postSpeed: 0, freeFall: true)
        #expect(peaks(parked).contains { $0.suspectedDrop } && crashes(parked).isEmpty)
        #expect(peaks(ejected).contains { $0.suspectedDrop } && crashes(ejected).isEmpty)
    }

    @Test(arguments: [1_200, 1_300, 1_400, 1_500, 1_600, 1_700, 1_800, 1_900])
    func aThrownPhoneLandingKeepsTheOriginalCrash(delay: Int) throws {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        var detector = CrashDetector(tuning: tuning)
        let impact = 1_000
        let landing = impact + delay
        var events: [CrashDetector.Event] = []
        var confirmedAt: [Int] = []
        for ms in stride(from: 0, through: 10_000, by: 100) {
            var received: [CrashDetector.Event] = []
            if ms.isMultiple(of: 1_000) || ms == 1_500 {
                received += detector.accept(fix(ms, speed: ms <= 2_000 ? 9 : 0), at: time(ms))
            }
            if ms == landing {
                for before in [landing - 80, landing - 40, landing - 10] {
                    received += detector.accept(motion(before, total: .init(x: 0, y: 0, z: 0)), at: time(before))
                }
            }
            let strength = ms == impact ? 5.0 : ms == landing ? 7.0 : 1.0
            received += detector.accept(motion(ms, total: .init(x: 0, y: 0, z: -strength)), at: time(ms))
            if !crashes(received).isEmpty { confirmedAt.append(ms) }
            events += received
        }
        #expect(peaks(events).map(\.measuredAt) == [time(impact)])
        #expect(peaks(events).map(\.peakG) == [5])
        #expect(peaks(events).first?.suspectedDrop == false)
        #expect(crashes(events).count == 1)
        let evidence = try #require(crashes(events).first)
        #expect(evidence.measuredAt == time(impact) && evidence.peakG == 5 && !evidence.suspectedDrop)
        #expect(evidence.speedBeforeMetresPerSecond == 9 && evidence.speedAfterMetresPerSecond == 0)
        #expect(confirmedAt == [8_000])
    }

    @Test(arguments: [3_100, 6_000])
    func anUnrelatedLaterDropDoesNotConfirmAnEarlierPothole(landing: Int) {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        var detector = CrashDetector(tuning: tuning)
        var events: [CrashDetector.Event] = []
        for ms in stride(from: 0, through: 12_000, by: 100) {
            if ms.isMultiple(of: 1_000), ms <= 5_000 || ms >= 7_000 {
                events += detector.accept(fix(ms, speed: ms <= 5_000 ? 9 : 0), at: time(ms))
            }
            if ms == landing {
                for before in [landing - 80, landing - 40, landing - 10] {
                    events += detector.accept(motion(before, total: .init(x: 0, y: 0, z: 0)), at: time(before))
                }
            }
            let strength = ms == 1_000 ? 4.0 : ms == landing ? 7.0 : 1.0
            events += detector.accept(motion(ms, total: .init(x: 0, y: 0, z: -strength)), at: time(ms))
        }
        #expect(peaks(events).map(\.measuredAt) == [time(1_000), time(landing)])
        #expect(peaks(events).last?.suspectedDrop == true)
        #expect(crashes(events).isEmpty)
    }

    @Test(arguments: [1_200, 1_300, 1_400])
    func relatedLandingWindowComesFromTuning(window: Int) {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        tuning.maximumRelatedLandingDelay = .milliseconds(window)
        var detector = CrashDetector(tuning: tuning)
        var events: [CrashDetector.Event] = []
        for ms in stride(from: 0, through: 9_000, by: 100) {
            if ms.isMultiple(of: 1_000) {
                events += detector.accept(fix(ms, speed: ms <= 2_000 ? 9 : 0), at: time(ms))
            }
            if ms == 2_300 {
                for before in [2_220, 2_260, 2_290] {
                    events += detector.accept(motion(before, total: .init(x: 0, y: 0, z: 0)), at: time(before))
                }
            }
            let strength = ms == 1_000 ? 5.0 : ms == 2_300 ? 7.0 : 1.0
            events += detector.accept(motion(ms, total: .init(x: 0, y: 0, z: -strength)), at: time(ms))
        }
        if window < 1_300 {
            #expect(peaks(events).map(\.measuredAt) == [time(1_000), time(2_300)])
            #expect(peaks(events).last?.suspectedDrop == true && crashes(events).isEmpty)
        } else {
            #expect(peaks(events).map(\.measuredAt) == [time(1_000)])
            #expect(crashes(events).map(\.measuredAt) == [time(1_000)])
        }
    }

    @Test func aPocketFumbleWithoutRideSpeedIsNotACrash() {
        #expect(crashes(replay(preSpeed: 1, impactG: 5, postSpeed: 0)).isEmpty)
    }

    @Test func oldFutureRepeatedAndInaccurateEvidenceCannotAdvanceTheDetector() {
        var detector = CrashDetector()
        _ = detector.accept(fix(0, speed: 9), at: time(0))
        #expect(detector.accept(motion(0, total: .init(x: 0, y: 0, z: -8)), at: time(1_000)).isEmpty)
        #expect(detector.accept(motion(2_000, total: .init(x: 0, y: 0, z: -8)), at: time(1_000)).isEmpty)
        #expect(detector.accept(fix(0, speed: 0), at: time(1_000)).isEmpty)
        #expect(detector.accept(fix(1_000, speed: 0, accuracy: 80), at: time(1_000)).isEmpty)
        #expect(detector.accept(motion(1_000), at: time(1_000)).isEmpty)
    }

    @Test func impactMagnitudeHasNoAssumedSensorCeiling() throws {
        let evidence = try #require(crashes(replay(preSpeed: 9, impactG: 30, postSpeed: 0)).first)
        #expect(evidence.peakG == 30)
    }

    @Test func thePeakWindowIncludesOnlyTheFirstHalfSecond() throws {
        var detector = CrashDetector()
        _ = detector.accept(fix(0, speed: 9), at: time(0))
        _ = detector.accept(motion(0), at: time(0))
        _ = detector.accept(motion(100, total: .init(x: 0, y: 0, z: -4)), at: time(100))
        _ = detector.accept(motion(300, total: .init(x: 0, y: 0, z: -8)), at: time(300))
        _ = detector.accept(motion(500), at: time(500))
        let events = detector.accept(motion(600), at: time(600))
        let peak = try #require(peaks(events).first)
        #expect(peak.peakG == 8)
        #expect(peaks(detector.accept(motion(700, total: .init(x: 0, y: 0, z: -30)), at: time(700))).isEmpty)
    }

    @Test func motionGapsCannotAccumulateFiveSecondsOfStillness() {
        var detector = CrashDetector()
        var events: [CrashDetector.Event] = []
        for ms in stride(from: 0, through: 1_600, by: 100) {
            if ms == 0 { events += detector.accept(fix(ms, speed: 9), at: time(ms)) }
            let total = ms == 1_000 ? CrashVector(x: 0, y: 0, z: -5) : CrashVector(x: 0, y: 0, z: -1)
            events += detector.accept(motion(ms, total: total), at: time(ms))
        }
        for ms in stride(from: 2_000, through: 10_000, by: 1_000) {
            events += detector.accept(fix(ms, speed: 0), at: time(ms))
            events += detector.accept(motion(ms), at: time(ms))
        }
        #expect(peaks(events).count == 1 && crashes(events).isEmpty)
    }

    @Test func aFixAtItsExpiryCannotSupplyPreImpactSpeed() throws {
        var detector = CrashDetector()
        _ = detector.accept(fix(0, speed: 9), at: time(0))
        _ = detector.accept(motion(4_900), at: time(4_900))
        _ = detector.accept(motion(5_000, total: .init(x: 0, y: 0, z: -5)), at: time(5_000))
        for ms in stride(from: 5_100, through: 5_400, by: 100) {
            _ = detector.accept(motion(ms), at: time(ms))
        }
        let peak = try #require(peaks(detector.accept(motion(5_500), at: time(5_500))).first)
        #expect(peak.speedBeforeMetresPerSecond == nil)
    }

    @Test func aLaterGPSCallbackDoesNotHideTheLatestPreImpactSpeed() throws {
        var detector = CrashDetector()
        _ = detector.accept(fix(0, speed: 8), at: time(0))
        _ = detector.accept(fix(500, speed: 9), at: time(500))
        _ = detector.accept(fix(1_000, speed: 0), at: time(1_000))
        _ = detector.accept(motion(950, total: .init(x: 0, y: 0, z: -5)), at: time(1_000))
        let peak = try #require(peaks(detector.accept(motion(1_450), at: time(1_450))).first)
        #expect(peak.speedBeforeMetresPerSecond == 9)
    }

    @Test func aBackdatedImpactCanStillConfirmWithFreshPostImpactEvidence() {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        var detector = CrashDetector(tuning: tuning)
        _ = detector.accept(fix(0, speed: 9), at: time(0))
        _ = detector.accept(fix(1_000, speed: 0), at: time(1_000))
        var events = detector.accept(motion(950, total: .init(x: 0, y: 0, z: -5)), at: time(1_000))
        for ms in stride(from: 1_100, through: 7_000, by: 100) {
            if ms.isMultiple(of: 1_000) { events += detector.accept(fix(ms, speed: 0), at: time(ms)) }
            events += detector.accept(motion(ms), at: time(ms))
        }
        #expect(crashes(events).count == 1)
        #expect(crashes(events).first?.speedBeforeMetresPerSecond == 9)
    }

    @Test func rejectedGPSCallbacksCannotReplaceValidPreImpactSpeed() throws {
        var detector = CrashDetector()
        _ = detector.accept(fix(0, speed: 9), at: time(0))
        _ = detector.accept(fix(800, speed: 0, accuracy: 80), at: time(800))
        _ = detector.accept(fix(1_100, speed: 0), at: time(1_000))
        _ = detector.accept(fix(0, speed: 0), at: time(1_000))
        _ = detector.accept(motion(950, total: .init(x: 0, y: 0, z: -5)), at: time(1_000))
        let peak = try #require(peaks(detector.accept(motion(1_450), at: time(1_450))).first)
        #expect(peak.speedBeforeMetresPerSecond == 9)
    }

    @Test func aBurstOfLaterFixesDoesNotEraseTheOnlyPreImpactSpeed() throws {
        var detector = CrashDetector()
        _ = detector.accept(fix(0, speed: 9), at: time(0))
        for ms in 101...230 { _ = detector.accept(fix(ms, speed: 0), at: time(ms)) }
        _ = detector.accept(motion(100, total: .init(x: 0, y: 0, z: -5)), at: time(230))
        let peak = try #require(peaks(detector.accept(motion(600), at: time(600))).first)
        #expect(peak.speedBeforeMetresPerSecond == 9)
    }

    @Test func aBurstOfLaterFixesKeepsTheNewestEvictedPreImpactSpeed() throws {
        var detector = CrashDetector()
        _ = detector.accept(fix(0, speed: 8), at: time(0))
        _ = detector.accept(fix(50, speed: 9), at: time(50))
        for ms in 101...229 { _ = detector.accept(fix(ms, speed: 0), at: time(ms)) }
        _ = detector.accept(motion(100, total: .init(x: 0, y: 0, z: -5)), at: time(229))
        let peak = try #require(peaks(detector.accept(motion(600), at: time(600))).first)
        #expect(peak.speedBeforeMetresPerSecond == 9)
    }

    @Test func aHistoryGapCannotReviveAnOlderMovingFix() throws {
        var detector = CrashDetector()
        _ = detector.accept(fix(0, speed: 9), at: time(0))
        _ = detector.accept(fix(50, speed: 0), at: time(50))
        _ = detector.accept(fix(60, speed: 0), at: time(60))
        for ms in 101...230 { _ = detector.accept(fix(ms, speed: 0), at: time(ms)) }
        _ = detector.accept(motion(55, total: .init(x: 0, y: 0, z: -5)), at: time(230))
        let peak = try #require(peaks(detector.accept(motion(555), at: time(555))).first)
        #expect(peak.speedBeforeMetresPerSecond == nil)
    }

    @Test func anEvictedBoundaryInsideAnUnknownGapFailsClosed() throws {
        var detector = CrashDetector()
        _ = detector.accept(fix(0, speed: 8), at: time(0))
        _ = detector.accept(fix(50, speed: 9), at: time(50))
        _ = detector.accept(fix(60, speed: 9), at: time(60))
        for ms in 101...230 { _ = detector.accept(fix(ms, speed: 0), at: time(ms)) }
        _ = detector.accept(motion(50, total: .init(x: 0, y: 0, z: -5)), at: time(230))
        let peak = try #require(peaks(detector.accept(motion(550), at: time(550))).first)
        #expect(peak.speedBeforeMetresPerSecond == nil)
    }

    @Test func aNewerStoppedPreImpactFixCannotFallBackToAnOlderMovingFix() throws {
        var detector = CrashDetector()
        _ = detector.accept(fix(0, speed: 9), at: time(0))
        _ = detector.accept(fix(800, speed: 0), at: time(800))
        _ = detector.accept(fix(1_000, speed: 0), at: time(1_000))
        _ = detector.accept(motion(950, total: .init(x: 0, y: 0, z: -5)), at: time(1_000))
        let peak = try #require(peaks(detector.accept(motion(1_450), at: time(1_450))).first)
        #expect(peak.speedBeforeMetresPerSecond == nil)
    }

    @Test func anExpiredNewerPreImpactFixCannotReviveAnOlderFix() throws {
        var detector = CrashDetector()
        _ = detector.accept(fix(0, speed: 9), at: time(0))
        let newer = fix(1_000, speed: 9)
        let shortLived = AdmittedFix(sample: newer.sample, measuredAt: newer.measuredAt, expiresAt: time(1_200))
        _ = detector.accept(shortLived, at: time(1_000))
        _ = detector.accept(fix(1_500, speed: 0), at: time(1_500))
        _ = detector.accept(motion(1_450, total: .init(x: 0, y: 0, z: -5)), at: time(1_500))
        let peak = try #require(peaks(detector.accept(motion(1_950), at: time(1_950))).first)
        #expect(peak.speedBeforeMetresPerSecond == nil)
    }

    @Test func anExpiredPreImpactFixStaysExpiredAfterANewerCallback() throws {
        var detector = CrashDetector()
        _ = detector.accept(fix(0, speed: 9), at: time(0))
        _ = detector.accept(fix(5_050, speed: 0), at: time(5_050))
        _ = detector.accept(motion(5_000, total: .init(x: 0, y: 0, z: -5)), at: time(5_050))
        let peak = try #require(peaks(detector.accept(motion(5_500), at: time(5_500))).first)
        #expect(peak.speedBeforeMetresPerSecond == nil)
    }

    @Test func impactThresholdComesFromTuning() {
        var tuning = CrashTuning()
        tuning.impactG = 6
        var detector = CrashDetector(tuning: tuning)
        _ = detector.accept(fix(0, speed: 9), at: time(0))
        var events: [CrashDetector.Event] = []
        for ms in stride(from: 0, through: 1_000, by: 100) {
            let total = ms == 100 ? CrashVector(x: 0, y: 0, z: -5) : CrashVector(x: 0, y: 0, z: -1)
            events += detector.accept(motion(ms, total: total), at: time(ms))
        }
        #expect(events.isEmpty)
    }

    @Test func potholeThenSmoothMovingRideAndStopDoesNotReuseStillness() {
        var detector = CrashDetector()
        var events: [CrashDetector.Event] = []
        for ms in stride(from: 0, through: 8_000, by: 100) {
            if ms.isMultiple(of: 1_000) {
                events += detector.accept(fix(ms, speed: ms < 8_000 ? 9 : 0), at: time(ms))
            }
            let total = ms == 1_000 ? CrashVector(x: 0, y: 0, z: -5) : CrashVector(x: 0, y: 0, z: -1)
            events += detector.accept(motion(ms, total: total), at: time(ms))
        }
        #expect(peaks(events).count == 1)
        #expect(crashes(events).isEmpty)
    }

    @Test(arguments: [1_000, 2_000, 3_000, 4_000, 5_000, 6_000, 7_000, 8_000, 8_500, 9_000, 9_500,
                      10_000, 10_500, 11_000, 11_500, 12_000, 13_000, 14_000, 15_000, 16_000, 17_000,
                      18_000, 19_000, 20_000])
    func aPotholeDoesNotHideALaterCrashAfterContinuedMovement(delay: Int) throws {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        var detector = CrashDetector(tuning: tuning)
        let potholeAt = 1_000
        let crashAt = potholeAt + delay
        let stoppedAt = (crashAt / 1_000 + 1) * 1_000
        var events: [CrashDetector.Event] = []
        var confirmedAt: [Int] = []
        for ms in stride(from: 0, through: stoppedAt + 5_000, by: 100) {
            var received: [CrashDetector.Event] = []
            if ms.isMultiple(of: 1_000) {
                received += detector.accept(fix(ms, speed: ms <= crashAt ? 9 : 0), at: time(ms))
            }
            let strength = ms == potholeAt ? 4.0 : ms == crashAt ? 7.0 : 1.0
            received += detector.accept(motion(ms, total: .init(x: 0, y: 0, z: -strength)), at: time(ms))
            if !crashes(received).isEmpty { confirmedAt.append(ms) }
            events += received
        }
        #expect(peaks(events).map(\.measuredAt) == [time(potholeAt), time(crashAt)])
        #expect(peaks(events).map(\.peakG) == [4, 7])
        #expect(crashes(events).count == 1)
        let evidence = try #require(crashes(events).first)
        #expect(evidence.measuredAt == time(crashAt) && evidence.peakG == 7)
        #expect(evidence.speedBeforeMetresPerSecond == 9 && evidence.speedAfterMetresPerSecond == 0)
        #expect(confirmedAt == [stoppedAt + 5_000])
    }

    @Test func aSecondImpactWhileStoppedDoesNotReplaceTheFirstCrash() throws {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        var detector = CrashDetector(tuning: tuning)
        var events: [CrashDetector.Event] = []
        for ms in stride(from: 0, through: 9_000, by: 100) {
            if ms.isMultiple(of: 1_000) { events += detector.accept(fix(ms, speed: ms <= 1_000 ? 9 : 0), at: time(ms)) }
            let strength = ms == 1_000 ? 5.0 : ms == 3_000 ? 7.0 : 1.0
            events += detector.accept(motion(ms, total: .init(x: 0, y: 0, z: -strength)), at: time(ms))
        }
        #expect(peaks(events).map(\.measuredAt) == [time(1_000)])
        #expect(crashes(events).count == 1)
        let evidence = try #require(crashes(events).first)
        #expect(evidence.measuredAt == time(1_000) && evidence.peakG == 5)
    }

    @Test func aSecondImpactWithoutPostImpactMovementDoesNotReplaceTheFirstCrash() throws {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        var detector = CrashDetector(tuning: tuning)
        var events: [CrashDetector.Event] = []
        for ms in stride(from: 0, through: 8_000, by: 100) {
            if ms == 0 { events += detector.accept(fix(ms, speed: 9), at: time(ms)) }
            if ms >= 2_100, (ms - 2_100).isMultiple(of: 1_000) {
                events += detector.accept(fix(ms, speed: 0), at: time(ms))
            }
            let strength = ms == 1_000 ? 5.0 : ms == 2_000 ? 7.0 : 1.0
            events += detector.accept(motion(ms, total: .init(x: 0, y: 0, z: -strength)), at: time(ms))
        }
        #expect(peaks(events).map(\.measuredAt) == [time(1_000)])
        #expect(crashes(events).count == 1)
        let evidence = try #require(crashes(events).first)
        #expect(evidence.measuredAt == time(1_000) && evidence.peakG == 5)
    }

    @Test func aSecondImpactWithOnlyExpiredMovementDoesNotReplaceTheFirstCrash() throws {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        var detector = CrashDetector(tuning: tuning)
        var events: [CrashDetector.Event] = []
        for ms in stride(from: 0, through: 12_100, by: 100) {
            if ms == 0 || ms == 1_000 || ms == 1_100 {
                events += detector.accept(fix(ms, speed: 9), at: time(ms))
            }
            if ms >= 7_100, (ms - 7_100).isMultiple(of: 1_000) {
                events += detector.accept(fix(ms, speed: 0), at: time(ms))
            }
            let strength = ms == 1_000 ? 5.0 : ms == 7_000 ? 7.0 : 1.0
            events += detector.accept(motion(ms, total: .init(x: 0, y: 0, z: -strength)), at: time(ms))
        }
        #expect(peaks(events).map(\.measuredAt) == [time(1_000)])
        #expect(crashes(events).count == 1)
        let evidence = try #require(crashes(events).first)
        #expect(evidence.measuredAt == time(1_000) && evidence.peakG == 5)
    }

    @Test func aContinuousHighImpactDoesNotCreateADistinctCandidate() throws {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        var detector = CrashDetector(tuning: tuning)
        var events: [CrashDetector.Event] = []
        for ms in stride(from: 0, through: 8_000, by: 100) {
            if ms.isMultiple(of: 1_000) { events += detector.accept(fix(ms, speed: ms <= 2_000 ? 9 : 0), at: time(ms)) }
            let strength = ms == 1_000 ? 5.0 : (1_100...2_000).contains(ms) ? 6.0 : 1.0
            events += detector.accept(motion(ms, total: .init(x: 0, y: 0, z: -strength)), at: time(ms))
        }
        #expect(peaks(events).map(\.measuredAt) == [time(1_100)])
        #expect(crashes(events).count == 1)
        let evidence = try #require(crashes(events).first)
        #expect(evidence.measuredAt == time(1_100) && evidence.peakG == 6)
    }

    @Test func anImpactAtThePeakWindowBoundaryRemainsInTheFirstCandidate() throws {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        tuning.impactG = 4
        var detector = CrashDetector(tuning: tuning)
        var events: [CrashDetector.Event] = []
        for ms in stride(from: 0, through: 7_000, by: 100) {
            if ms == 0 || ms == 1_000 || ms == 1_500 { events += detector.accept(fix(ms, speed: 9), at: time(ms)) }
            if ms >= 2_000, ms.isMultiple(of: 1_000) { events += detector.accept(fix(ms, speed: 0), at: time(ms)) }
            let strength = ms == 1_000 ? 4.0 : ms == 1_500 ? 6.0 : 1.0
            events += detector.accept(motion(ms, total: .init(x: 0, y: 0, z: -strength)), at: time(ms))
        }
        #expect(peaks(events).map(\.measuredAt) == [time(1_500)])
        #expect(crashes(events).count == 1)
        let evidence = try #require(crashes(events).first)
        #expect(evidence.measuredAt == time(1_500) && evidence.peakG == 6)
    }

    @Test func aBackdatedSecondImpactUsesTheMovingFixBeforeIt() throws {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        var detector = CrashDetector(tuning: tuning)
        var events: [CrashDetector.Event] = []
        for ms in stride(from: 0, through: 1_900, by: 100) {
            if ms == 0 || ms == 1_000 || ms == 1_500 { events += detector.accept(fix(ms, speed: 9), at: time(ms)) }
            let strength = ms == 1_000 ? 4.0 : 1.0
            events += detector.accept(motion(ms, total: .init(x: 0, y: 0, z: -strength)), at: time(ms))
        }
        events += detector.accept(fix(2_000, speed: 0), at: time(2_000))
        events += detector.accept(motion(1_950, total: .init(x: 0, y: 0, z: -7)), at: time(2_000))
        for ms in stride(from: 2_000, through: 8_000, by: 100) {
            if ms > 2_000, ms.isMultiple(of: 1_000) { events += detector.accept(fix(ms, speed: 0), at: time(ms)) }
            events += detector.accept(motion(ms), at: time(ms))
        }
        #expect(peaks(events).map(\.measuredAt) == [time(1_000), time(1_950)])
        #expect(crashes(events).count == 1)
        let evidence = try #require(crashes(events).first)
        #expect(evidence.measuredAt == time(1_950) && evidence.peakG == 7)
    }

    @Test func aLateSecondImpactStartsANewCandidateAfterTheFirstExpires() throws {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        var detector = CrashDetector(tuning: tuning)
        var events: [CrashDetector.Event] = []
        events += detector.accept(fix(0, speed: 9), at: time(0))
        events += detector.accept(fix(1_000, speed: 9), at: time(1_000))
        events += detector.accept(motion(1_000, total: .init(x: 0, y: 0, z: -4)), at: time(1_000))
        events += detector.accept(motion(1_100), at: time(1_100))
        events += detector.accept(motion(1_500), at: time(1_500))
        events += detector.accept(fix(13_100, speed: 9), at: time(13_100))
        events += detector.accept(motion(13_100, total: .init(x: 0, y: 0, z: -7)), at: time(13_100))
        for ms in stride(from: 13_200, through: 18_600, by: 100) {
            if (ms - 13_200).isMultiple(of: 1_000) { events += detector.accept(fix(ms, speed: 0), at: time(ms)) }
            events += detector.accept(motion(ms), at: time(ms))
        }
        #expect(peaks(events).map(\.measuredAt) == [time(1_000), time(13_100)])
        #expect(crashes(events).count == 1)
        let evidence = try #require(crashes(events).first)
        #expect(evidence.measuredAt == time(13_100) && evidence.peakG == 7)
    }

    @Test func aDistinctImpactAfterThePeakWindowDoesNotChangeTheEarlierPeak() throws {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        var detector = CrashDetector(tuning: tuning)
        var events: [CrashDetector.Event] = []
        events += detector.accept(fix(0, speed: 9), at: time(0))
        events += detector.accept(fix(1_000, speed: 9), at: time(1_000))
        events += detector.accept(motion(1_000, total: .init(x: 0, y: 0, z: -4)), at: time(1_000))
        events += detector.accept(motion(1_100), at: time(1_100))
        events += detector.accept(fix(2_000, speed: 9), at: time(2_000))
        events += detector.accept(motion(2_000, total: .init(x: 0, y: 0, z: -7)), at: time(2_000))
        for ms in stride(from: 2_100, through: 7_500, by: 100) {
            if (ms - 2_100).isMultiple(of: 1_000) { events += detector.accept(fix(ms, speed: 0), at: time(ms)) }
            events += detector.accept(motion(ms), at: time(ms))
        }
        #expect(peaks(events).map(\.measuredAt) == [time(1_000), time(2_000)])
        #expect(peaks(events).map(\.peakG) == [4, 7])
        #expect(crashes(events).count == 1)
        let evidence = try #require(crashes(events).first)
        #expect(evidence.measuredAt == time(2_000) && evidence.peakG == 7)
    }

    @Test func aMovingFixRestartsTheStoppedStillnessInterval() {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        var detector = CrashDetector(tuning: tuning)
        var confirmedAt: [Int] = []
        for ms in stride(from: 0, through: 10_000, by: 100) {
            var events: [CrashDetector.Event] = []
            if ms.isMultiple(of: 1_000) {
                let moving = ms <= 1_000 || ms == 4_000
                events += detector.accept(fix(ms, speed: moving ? 9 : 0), at: time(ms))
            }
            let total = ms == 1_000 ? CrashVector(x: 0, y: 0, z: -5) : CrashVector(x: 0, y: 0, z: -1)
            events += detector.accept(motion(ms, total: total), at: time(ms))
            if !crashes(events).isEmpty { confirmedAt.append(ms) }
        }
        #expect(confirmedAt == [10_000])
    }

    @Test func expiredStoppedSpeedCannotBridgeAStillnessInterval() {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        tuning.stillness = .seconds(6)
        tuning.confirmationLimit = .seconds(15)
        var detector = CrashDetector(tuning: tuning)
        var confirmedAt: [Int] = []
        for ms in stride(from: 0, through: 13_500, by: 100) {
            var events: [CrashDetector.Event] = []
            if ms == 0 || ms == 1_000 { events += detector.accept(fix(ms, speed: 9), at: time(ms)) }
            if ms == 2_000 || (ms >= 7_500 && (ms - 7_500).isMultiple(of: 1_000)) {
                events += detector.accept(fix(ms, speed: 0), at: time(ms))
            }
            let total = ms == 1_000 ? CrashVector(x: 0, y: 0, z: -5) : CrashVector(x: 0, y: 0, z: -1)
            events += detector.accept(motion(ms, total: total), at: time(ms))
            if !crashes(events).isEmpty { confirmedAt.append(ms) }
        }
        #expect(confirmedAt == [13_500])
    }

    @Test func aDelayedMotionSampleDoesNotBreakContinuousStoppedSpeed() {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        var detector = CrashDetector(tuning: tuning)
        var confirmedAt: [Int] = []
        for ms in stride(from: 0, through: 7_000, by: 100) {
            var events: [CrashDetector.Event] = []
            if ms.isMultiple(of: 1_000) {
                events += detector.accept(fix(ms, speed: ms <= 1_000 ? 9 : 0), at: time(ms))
            }
            if ms == 3_000 {
                events += detector.accept(motion(2_950), at: time(ms))
            }
            let total = ms == 1_000 ? CrashVector(x: 0, y: 0, z: -5) : CrashVector(x: 0, y: 0, z: -1)
            events += detector.accept(motion(ms, total: total), at: time(ms))
            if !crashes(events).isEmpty { confirmedAt.append(ms) }
        }
        #expect(confirmedAt == [7_000])
    }

    @Test func aStoppedFixAtExpiryCannotBridgeWithoutAnInterveningMotionSample() {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        var detector = CrashDetector(tuning: tuning)
        for ms in stride(from: 0, through: 6_900, by: 100) {
            if ms == 0 || ms == 1_000 { _ = detector.accept(fix(ms, speed: 9), at: time(ms)) }
            if ms == 2_000 { _ = detector.accept(fix(ms, speed: 0), at: time(ms)) }
            let total = ms == 1_000 ? CrashVector(x: 0, y: 0, z: -5) : CrashVector(x: 0, y: 0, z: -1)
            let rotation = CrashVector(x: 0, y: 0, z: ms < 2_000 ? 1 : 0.05)
            #expect(crashes(detector.accept(motion(ms, total: total, rotation: rotation), at: time(ms))).isEmpty)
        }
        #expect(crashes(detector.accept(fix(7_000, speed: 0), at: time(7_000))).isEmpty)
        var confirmedAt: [Int] = []
        for ms in stride(from: 7_000, through: 12_000, by: 100) {
            var events: [CrashDetector.Event] = []
            if ms > 7_000, ms.isMultiple(of: 1_000) { events += detector.accept(fix(ms, speed: 0), at: time(ms)) }
            events += detector.accept(motion(ms), at: time(ms))
            if !crashes(events).isEmpty { confirmedAt.append(ms) }
        }
        #expect(confirmedAt == [12_000])
    }

    @Test func anOlderMovingFixDoesNotResetNewerStoppedEvidence() {
        var tuning = CrashTuning()
        tuning.filterAlpha = 1
        var detector = CrashDetector(tuning: tuning)
        var confirmedAt: [Int] = []
        for ms in stride(from: 0, through: 7_000, by: 100) {
            var events: [CrashDetector.Event] = []
            if ms.isMultiple(of: 1_000) { events += detector.accept(fix(ms, speed: ms <= 1_000 ? 9 : 0), at: time(ms)) }
            if ms == 3_500 { events += detector.accept(fix(2_500, speed: 9), at: time(ms)) }
            let total = ms == 1_000 ? CrashVector(x: 0, y: 0, z: -5) : CrashVector(x: 0, y: 0, z: -1)
            events += detector.accept(motion(ms, total: total), at: time(ms))
            if !crashes(events).isEmpty { confirmedAt.append(ms) }
        }
        #expect(confirmedAt == [7_000])
    }
}
