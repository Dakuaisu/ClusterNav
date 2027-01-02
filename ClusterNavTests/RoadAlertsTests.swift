import Foundation
import RideCore
import Testing
@testable import ClusterNav

private actor RoadAlertLookup {
    private(set) var calls = 0
    private var rows: [HazardRecord] = []
    private var pending: CheckedContinuation<[HazardRecord], Never>?
    private var waiters: [CheckedContinuation<Void, Never>] = []
    var holds = false

    func setRows(_ rows: [HazardRecord]) { self.rows = rows }
    func hold() { holds = true }
    func release() { pending?.resume(returning: rows); pending = nil; holds = false }
    func waitForCall() async {
        if calls > 0 { return }
        await withCheckedContinuation { waiters.append($0) }
    }
    func find(_ centre: Coordinate, _ box: HazardBounds) async -> [HazardRecord] {
        calls += 1
        waiters.forEach { $0.resume() }
        waiters = []
        if holds { return await withCheckedContinuation { pending = $0 } }
        return rows
    }
}

@MainActor
private final class RoadAlertHarness {
    let clock = ManualClock()
    let speech = FakeSpeech()
    let audio = FakeAudio()
    let lookup = RoadAlertLookup()
    let defaults = UserDefaults(suiteName: "RoadAlerts-\(UUID())")!
    let store: HazardPackStore
    var voiceTime = ContinuousClock.now
    init() { store = HazardPackStore(directory: TestStorage.directory()) }
    lazy var timers = ManualRideTimers(clock: clock)
    lazy var voice = VoiceGuide(speech: speech, audio: audio, style: .essential, now: { [unowned self] in self.voiceTime })
    lazy var alerts = makeAlerts()

    private func makeAlerts() -> RoadAlerts {
        let lookup = lookup
        return RoadAlerts(store: store, defaults: defaults, clock: clock, timers: timers, voice: voice,
                          now: { [unowned self] in self.voiceTime },
                          query: { centre, box in await lookup.find(centre, box) })
    }

    func at(_ north: Double) -> Coordinate { Coordinate(latitude: north / 111_200, longitude: 0)! }
    func row(_ id: Int64, _ kind: HazardKind, _ north: Double) -> HazardRecord {
        HazardRecord(id: id, at: at(north), kind: kind, bearing: 0, oneway: false)
    }
    func move(_ north: Double = 0) {
        alerts.moved(to: LocationSample(coordinate: at(north), horizontalAccuracy: 5, timestamp: clock.wallNow,
                                        speed: 12.5, course: 0), route: nil)
    }
    func advance(_ seconds: Int) {
        voiceTime = voiceTime.advanced(by: .seconds(seconds))
        timers.advance(by: .seconds(seconds))
    }
}

@MainActor
struct RoadAlertsTests {
    @Test func slowingDownKeepsAnActiveWarningUntilExpiry() async {
        let h = RoadAlertHarness()
        await h.lookup.setRows([h.row(1, .bump, 100)])
        h.move(); await h.alerts.settle()
        h.alerts.moved(to: LocationSample(coordinate: h.at(50), horizontalAccuracy: 5, timestamp: h.clock.wallNow,
                                         speed: 1, course: 0), route: nil)
        #expect(h.alerts.current?.id == 1 && h.alerts.hapticCount == 1)
        h.advance(10)
        #expect(h.alerts.current == nil)
    }

    @Test func cameraBetweenBreakersHasItsOwnTurn() async {
        let h = RoadAlertHarness()
        h.alerts.speedCameras = true
        await h.lookup.setRows([h.row(1, .bump, 60), h.row(2, .speedCamera, 100), h.row(3, .hump, 140)])
        h.move(); await h.alerts.settle()
        #expect(h.alerts.current?.id == 1)
        h.move(70)
        #expect(h.alerts.current?.id == 2)
        h.move(110)
        #expect(h.alerts.current?.id == 3)
    }

    @Test func failedLookupDoesNotCacheAnEmptyKilometre() async {
        let h = RoadAlertHarness(), lookup = h.lookup
        let alerts = RoadAlerts(store: h.store, defaults: h.defaults, clock: h.clock, timers: h.timers, voice: h.voice,
                                now: { .now }, query: { point, box in
            _ = await lookup.find(point, box)
            throw HazardPack.Failure.unreadable
        })
        for _ in 0..<2 {
            alerts.moved(to: LocationSample(coordinate: h.at(0), horizontalAccuracy: 5, timestamp: h.clock.wallNow), route: nil)
            await alerts.settle()
            h.advance(5)
        }
        #expect(await lookup.calls == 2)
    }

    /// Position fixes must not cause a database query until the rider has moved a kilometre.
    @Test func queriesOnlyAfterMovingAKilometre() async {
        let h = RoadAlertHarness()
        h.move(); await h.alerts.settle()
        h.move(500); await h.alerts.settle()
        #expect(await h.lookup.calls == 1)
        h.move(1_050); await h.alerts.settle()
        #expect(await h.lookup.calls == 2)
    }

    /// Cameras are off until chosen, while speed breakers are on by default.
    @Test func theTwoPreferencesControlTheirOwnWarnings() async {
        let h = RoadAlertHarness()
        #expect(h.alerts.speedBreakers && !h.alerts.speedCameras)
        await h.lookup.setRows([h.row(1, .speedCamera, 100), h.row(2, .bump, 110)])
        h.move(); await h.alerts.settle()
        #expect(h.speech.texts == ["Speed bump ahead."] && h.alerts.current?.kind == .bump)
        h.speech.finish(); h.advance(9)
        h.alerts.speedBreakers = false
        h.alerts.speedCameras = true
        h.move(); await h.alerts.settle()
        #expect(h.speech.texts.last == "Speed camera in 100 metres.")
    }

    /// Several breakers are one essential warning, in the selected spoken language.
    @Test func multipleBreakersAreSpokenInEssentialAndSpanish() async {
        let h = RoadAlertHarness()
        h.speech.language = .spanish
        await h.lookup.setRows([h.row(1, .bump, 80), h.row(2, .hump, 120)])
        h.move(); await h.alerts.settle()
        #expect(h.speech.texts == ["Reductores de velocidad adelante."])
        #expect(h.alerts.hapticCount == 1 && h.alerts.current != nil)
    }

    /// A second kind of hazard in the same lookup remains available after the first is passed.
    @Test func differentHazardsFromOneLookupAreNotLost() async {
        let h = RoadAlertHarness()
        h.alerts.speedCameras = true
        await h.lookup.setRows([h.row(1, .speedCamera, 80), h.row(2, .bump, 120)])
        h.move(); await h.alerts.settle()
        #expect(h.alerts.current?.kind == .speedCamera)
        h.advance(1); h.move(90)
        #expect(h.alerts.current?.kind == .bump && h.alerts.hapticCount == 2)
    }

    /// Slowing below alert speed must not forget a second feature still ahead.
    @Test func slowingDownDoesNotDiscardAWaitingWarning() async {
        let h = RoadAlertHarness()
        h.alerts.speedCameras = true
        await h.lookup.setRows([h.row(1, .speedCamera, 80), h.row(2, .bump, 120)])
        h.move(); await h.alerts.settle()
        h.advance(1)
        h.alerts.moved(to: LocationSample(coordinate: h.at(90), horizontalAccuracy: 5, timestamp: h.clock.wallNow,
                                         speed: 1, course: 0), route: nil)
        h.move(90)
        #expect(h.alerts.current?.kind == .bump)
    }

    /// A warning delayed by a direction starts the eight-second gap when it is actually heard.
    @Test func queuedWarningsStillRespectTheSpokenGap() async {
        let h = RoadAlertHarness()
        h.voice.speakSample("Direction")
        await h.lookup.setRows([h.row(1, .bump, 100), h.row(2, .rumbleStrip, 250)])
        h.move(); await h.alerts.settle()
        h.advance(4); h.move(); h.advance(3); h.speech.finish()
        #expect(h.speech.texts == ["Direction", "Speed bump ahead."])
        h.advance(1); h.move(100); await h.alerts.settle()
        h.speech.finish()
        #expect(h.speech.texts == ["Direction", "Speed bump ahead."])
    }

    /// A warning held behind a direction is dropped when the rider has passed the feature.
    @Test func aPassedWarningIsNotSpokenAfterADirection() async {
        let h = RoadAlertHarness()
        h.voice.speakSample("Direction")
        await h.lookup.setRows([h.row(1, .bump, 100)])
        h.move(); await h.alerts.settle()
        h.advance(3); h.move(150)
        h.speech.finish()
        #expect(h.speech.texts == ["Direction"] && h.alerts.current == nil)
    }

    /// A grouped warning remains useful while any of its speed breakers is still ahead.
    @Test func groupedWarningSurvivesPassingTheFirstBreaker() async {
        let h = RoadAlertHarness()
        h.voice.speakSample("Direction")
        await h.lookup.setRows([h.row(1, .bump, 80), h.row(2, .hump, 140)])
        h.move(); await h.alerts.settle()
        h.advance(1); h.move(100)
        h.speech.finish()
        #expect(h.speech.texts == ["Direction", "Speed bumps ahead."] && h.alerts.current != nil)
    }

    /// A warning remains ahead across 180 degrees, then clears after passing it.
    @Test func passedWarningsWorkAcrossTheDateLine() async {
        let h = RoadAlertHarness()
        let target = Coordinate(latitude: 0, longitude: -179.9999)!
        await h.lookup.setRows([HazardRecord(id: 1, at: target, kind: .bump, bearing: 90, oneway: true)])
        let before = Coordinate(latitude: 0, longitude: 179.9993)!
        h.alerts.moved(to: LocationSample(coordinate: before, horizontalAccuracy: 5, timestamp: h.clock.wallNow,
                                         speed: 12.5, course: 90), route: nil)
        await h.alerts.settle()
        #expect(h.alerts.current != nil)
        h.advance(1)
        let after = Coordinate(latitude: 0, longitude: -179.9990)!
        h.alerts.moved(to: LocationSample(coordinate: after, horizontalAccuracy: 5, timestamp: h.clock.wallNow,
                                         speed: 12.5, course: 90), route: nil)
        #expect(h.alerts.current == nil)
    }

    /// A slow disk result from a ride that has ended must never announce afterwards.
    @Test func endingARideDiscardsAnOutstandingQuery() async {
        let h = RoadAlertHarness()
        await h.lookup.setRows([h.row(1, .bump, 100)])
        await h.lookup.hold()
        h.move(); await h.lookup.waitForCall()
        h.alerts.stop()
        await h.lookup.release()
        await h.alerts.settle()
        #expect(h.speech.texts.isEmpty && h.alerts.current == nil && h.alerts.hapticCount == 0)
    }

    /// A bad fix invalidates the earlier fix while an asynchronous lookup is pending.
    @Test func anInaccurateFixCannotReviveThePreviousPosition() async {
        let h = RoadAlertHarness()
        await h.lookup.setRows([h.row(1, .bump, 100)])
        await h.lookup.hold()
        h.move(); await h.lookup.waitForCall()
        h.alerts.moved(to: LocationSample(coordinate: h.at(0), horizontalAccuracy: 100, timestamp: h.clock.wallNow,
                                         speed: 12.5, course: 0), route: nil)
        await h.lookup.release()
        await h.alerts.settle()
        #expect(h.speech.texts.isEmpty && h.alerts.current == nil)
    }

    /// A future-dated position is not evidence for a road warning.
    @Test func aFutureFixDoesNotQueryOrWarn() async {
        let h = RoadAlertHarness()
        h.alerts.moved(to: LocationSample(coordinate: h.at(0), horizontalAccuracy: 5,
                                         timestamp: h.clock.wallNow.addingTimeInterval(0.5),
                                         speed: 12.5, course: 0), route: nil)
        await h.alerts.settle()
        #expect(await h.lookup.calls == 0 && h.alerts.current == nil)
    }

    /// A failed audio activation does not start the spoken-warning cooldown.
    @Test func anUnheardWarningDoesNotStartTheSpeechGap() async {
        let h = RoadAlertHarness()
        h.audio.activationSucceeds = false
        await h.lookup.setRows([h.row(1, .bump, 80), h.row(2, .rumbleStrip, 250)])
        h.move(); await h.alerts.settle()
        #expect(h.speech.texts.isEmpty)
        h.audio.activationSucceeds = true
        h.advance(1); h.move(100)
        #expect(h.speech.texts == ["Rumble strips ahead."])
    }

    /// Off the route its progress stands still, and says nothing about what lies ahead.
    @Test func progressCountsOnlyWhileOnTheRoute() throws {
        let h = RideHarness()
        h.startRide()
        h.spy.riddenLine = (try #require(RouteLine(points: [h.office, FakeDirections.point(h.office, x: 0, y: 9_000)])), 100)
        h.emit()
        #expect(h.model.progressOnRoute?.along == 100)
        h.clock.advance(by: .seconds(1))
        h.spy.lastFix = AdmittedFix(sample: LocationSample(coordinate: h.office, horizontalAccuracy: 5, timestamp: h.clock.wallNow),
                                    measuredAt: h.clock.now, expiresAt: h.clock.now + .seconds(5))
        #expect(h.model.progressOnRoute == nil, "the turn is held from an earlier position")
        h.emit(.rerouting)
        #expect(h.model.progressOnRoute == nil)
    }

    /// Preview and an ended ride cannot query the local hazard database.
    @Test func appQueriesOnlyDuringALiveRide() async {
        let lookup = RoadAlertLookup()
        let h = RideHarness(roadAlertQuery: { point, box in await lookup.find(point, box) })
        func sendFix() {
            let sample = LocationSample(coordinate: h.office, horizontalAccuracy: 5, timestamp: h.clock.wallNow,
                                        speed: 12.5, course: 0)
            let fix = AdmittedFix(sample: sample, measuredAt: h.clock.now, expiresAt: h.clock.now + .seconds(5))
            h.spy.lastFix = fix
            h.spy.onFix?(fix)
            h.spy.onFixHandled?(fix)
        }
        sendFix(); await h.model.roadAlerts.settle()
        #expect(await lookup.calls == 0)
        h.startRide()
        sendFix(); await h.model.roadAlerts.settle()
        #expect(await lookup.calls == 1)
        h.model.stopNavigation()
        sendFix(); await h.model.roadAlerts.settle()
        #expect(await lookup.calls == 1)
    }

    /// A ride without a destination receives the same offline warnings.
    @Test func freeRideAlsoQueriesForAlerts() async {
        let lookup = RoadAlertLookup()
        let h = RideHarness(roadAlertQuery: { point, box in await lookup.find(point, box) })
        h.model.startFreeRide()
        let sample = LocationSample(coordinate: h.office, horizontalAccuracy: 5, timestamp: h.clock.wallNow,
                                    speed: 12.5, course: 0)
        let fix = AdmittedFix(sample: sample, measuredAt: h.clock.now, expiresAt: h.clock.now + .seconds(5))
        h.spy.lastFix = fix
        h.spy.onFix?(fix)
        h.spy.onFixHandled?(fix)
        await h.model.roadAlerts.settle()
        #expect(await lookup.calls == 1)
        h.model.stopNavigation()
    }

    /// A slow lookup cannot produce a road warning after final arrival.
    @Test func arrivalCancelsAnOutstandingLookup() async {
        let lookup = RoadAlertLookup()
        let h = RideHarness(roadAlertQuery: { point, box in await lookup.find(point, box) })
        await lookup.setRows([HazardRecord(id: 1, at: FakeDirections.point(h.office, x: 0, y: 100),
                                           kind: .bump, bearing: 0, oneway: false)])
        await lookup.hold()
        h.startRide()
        let sample = LocationSample(coordinate: h.office, horizontalAccuracy: 5, timestamp: h.clock.wallNow,
                                    speed: 12.5, course: 0)
        let fix = AdmittedFix(sample: sample, measuredAt: h.clock.now, expiresAt: h.clock.now + .seconds(5))
        h.spy.lastFix = fix
        h.spy.onFix?(fix)
        h.spy.onFixHandled?(fix)
        await lookup.waitForCall()
        h.emit(.arrived)
        await lookup.release()
        await Task.yield()
        #expect(h.model.roadAlerts.current == nil && h.model.roadAlerts.hapticCount == 0)
    }
}
