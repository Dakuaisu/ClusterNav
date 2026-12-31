import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct SharpBendWarningTests {
    let h = RideHarness()

    private func meet(_ along: Double, _ metres: Int = 100, heavy: Bool = true, turnIn: Int = 2_000) {
        h.spy.sharpBend = SharpBend(isLeft: true, isHairpin: true, distanceMetres: metres, isHeavy: heavy, along: along)
        h.emit(metres: turnIn)
        h.speech.finish()
    }

    private var spoken: Int { h.speech.texts.filter { $0 == "Hairpin left." }.count }

    @Test func theSharpestAreSpokenOnceAndNotTooOften() {
        h.startRide()
        meet(500)
        #expect(h.model.bend?.along == 500 && spoken == 1)
        h.wait(1)
        meet(500, 80)
        #expect(spoken == 1 && h.model.bend?.distanceMetres == 80)
        h.wait(5)
        meet(700)
        #expect(spoken == 1 && h.model.bend?.along == 700, "still shown")
        h.wait(20)
        meet(900, heavy: false)
        #expect(spoken == 1 && h.model.bend != nil)
        meet(1_100)
        #expect(spoken == 2)
        h.spy.sharpBend = nil
        h.emit(metres: 2_000)
        #expect(h.model.bend == nil)
    }

    @Test func aBendOnThePhoneIsAlsoSentToADisplayThatCanShowIt() throws {
        for isWanted in [true, false] {
            let h = RideHarness(), transport = RecordingTransport()
            h.model.warnsOfBends = isWanted
            let driver = try #require(ClusterProfile.openHUD.driver(name: "OpenHUD"))
            let pump = h.model.bike.installValidatedLink(transport, info: .init(navigationWriteMode: .withResponse, statusWriteMode: nil, maximumWriteLength: 20), driver: driver)
            func answerAll() { while pump.hasWriteInFlight { pump.didCompleteWrite(on: .navigation, success: true) } }
            answerAll()
            h.startRide()
            h.spy.sharpBend = SharpBend(isLeft: true, isHairpin: true, distanceMetres: 100, isHeavy: true, along: 500)
            h.emit(metres: 2_000)
            answerAll()
            #expect(try #require(transport.writes.last { $0[0] == 1 })[15] == (isWanted ? 0x07 : 0), "as on the phone")
            h.spy.sharpBend = nil
            h.wait(1)
            h.emit(metres: 1_990)
            answerAll()
            #expect(try #require(transport.writes.last { $0[0] == 1 })[15] == 0)
        }
    }

    /// Directions cut news, so a warning said first would be lost.
    @Test func aWarningThatComesWithADirectionIsHeardAfterIt() {
        h.startRide()
        h.spy.sharpBend = SharpBend(isLeft: true, isHairpin: true, distanceMetres: 100, isHeavy: true, along: 500)
        h.emit(metres: 290)
        #expect(h.speech.texts == ["In 300 metres, turn left."] && h.speech.stops == 0)
        h.speech.finish()
        #expect(h.speech.texts.last == "Hairpin left.")
    }

    /// A bend passed while a direction was playing is no longer useful news.
    @Test func aPassedBendIsNotAnnouncedAfterADirection() {
        h.startRide()
        h.spy.sharpBend = SharpBend(isLeft: true, isHairpin: true, distanceMetres: 100, isHeavy: true, along: 500)
        h.emit(metres: 290)
        h.spy.sharpBend = nil
        h.emit(metres: 200)
        h.speech.finish()
        #expect(h.speech.texts == ["In 300 metres, turn left."])
    }

    @Test func aBendOfTheOldRouteIsNotShownOnTheNewOne() {
        h.startRide()
        meet(500)
        #expect(h.model.bend != nil)
        h.wait()
        h.spy.sharpBend = nil
        h.spy.onRerouteNeeded?()
        h.spy.pendingReroute?(.success(()))
        #expect(h.model.bend == nil)
    }

    /// A new route can have a different bend at the same distance along it.
    @Test func aBendOnTheNewRouteIsSpokenAfterThePause() {
        let clock = ManualClock(), timers = ManualRideTimers(clock: clock)
        let speech = FakeSpeech(), audio = FakeAudio()
        let voice = VoiceGuide(speech: speech, audio: audio)
        let monitor = RouteMonitor(clock: clock, timers: timers, voice: voice)
        let bend = SharpBend(isLeft: true, isHairpin: true, distanceMetres: 100, isHeavy: true, along: 500)
        monitor.showBend(bend)
        speech.finish()
        #expect(speech.texts == ["Hairpin left."])
        monitor.routeChanged(to: nil)
        timers.advance(by: .seconds(1))
        monitor.showBend(bend)
        #expect(speech.texts.count == 1, "the pause is still in force")
        timers.advance(by: .seconds(20))
        monitor.showBend(bend)
        #expect(speech.texts.count == 2, "the old route's bend is no longer the same one")
    }

    @Test func aTurnBeforeTheBendComesFirstAndTheSettingIsRespected() {
        h.startRide()
        meet(500, 100, turnIn: 60)
        #expect(h.model.bend == nil)
        h.model.warnsOfBends = false
        meet(600)
        #expect(h.model.bend == nil && spoken == 0)
        h.model.warnsOfBends = true
        meet(700)
        #expect(h.model.bend != nil)
        h.model.stopNavigation()
        #expect(h.model.bend == nil)
    }
}
