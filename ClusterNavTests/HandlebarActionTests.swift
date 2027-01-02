import Foundation
import RideCore
import Testing
import UIKit
@testable import ClusterNav

@MainActor
struct HandlebarActionTests {
    private let h = RideHarness()

    private func press(_ key: String, on harness: RideHarness? = nil) { (harness ?? h).model.handlebar.keyboard(HandlebarEvent(.key(key), .press(.short))) }
    private func ride(stop: Favourite? = nil) {
        h.startRide(stop: stop)
        h.emit(metres: 300)
        h.speech.finish()
    }

    @Test func nothingHappensOffARideButThePressIsNoted() {
        press("n")
        press("m")
        #expect(h.speech.texts.isEmpty && h.model.voiceEnabled)
        let seen = h.model.handlebar.lastSeen
        #expect(seen?.input.button == .key("m") && seen?.action == .toggleVoice && seen?.at == h.clock.wallNow)
    }

    @Test func learningDuringARideOnlyShowsThePressEvenIfItFinishesLater() {
        ride()
        let handlebar = h.model.handlebar
        handlebar.usesDashboardButtons = true
        handlebar.isLearning = true
        press("m")
        #expect(handlebar.lastSeen?.action == .toggleVoice && h.model.voiceEnabled)
        let before = h.speech.texts.count
        handlebar.dashboard(HandlebarEvent(.select, .tap))
        handlebar.isLearning = false
        h.timers.advance(by: .milliseconds(700))
        #expect(h.speech.texts.count == before)
    }

    @Test func leavingThePreviousFieldDoesNotStealFocusFromTheNext() {
        let handlebar = h.model.handlebar
        handlebar.isLearning = true
        let field = UITextField(), view = UITextView()
        let centre = NotificationCenter.default
        centre.post(name: UITextField.textDidBeginEditingNotification, object: field)
        centre.post(name: UITextView.textDidBeginEditingNotification, object: view)
        centre.post(name: UITextField.textDidEndEditingNotification, object: field)
        #expect(!handlebar.wantsKeys)
        centre.post(name: UITextView.textDidEndEditingNotification, object: view)
        #expect(handlebar.wantsKeys)
    }

    @Test func repeatSaysTheDirectionAgainOrThatThereIsNone() {
        ride()
        let before = h.speech.texts.count
        press("n")
        #expect(h.speech.texts.count == before + 1 && h.speech.texts.last?.contains("300 metres") == true)
        h.speech.finish()
        h.wait(20)
        h.model.foregroundSafetyCheck()
        h.speech.finish()
        press("n")
        #expect(h.speech.texts.last == "There's no direction to repeat right now.", "the position is too old")
    }

    @Test func skippingAStopHappensOnceAndSaysSo() {
        ride(stop: h.fuel)
        h.wait()
        h.emit(metres: 300)
        h.speech.finish()
        let before = h.spy.routeRequests
        press("d")
        h.wait(1)
        press("d")
        #expect(h.spy.routeRequests == before + 1)
        #expect(h.speech.texts.contains("Skipping Fuel. Finding a route to Office."))
    }

    @Test func aBlockedRoadIsReportedOnce() {
        ride()
        h.wait()
        h.spy.riddenLine = (RouteLine(points: [h.office, FakeDirections.point(h.office, x: 0, y: 9_000)])!, 0)
        h.emit(metres: 300)
        h.speech.finish()
        press("b")
        h.wait(1)
        press("b")
        #expect(h.model.blocked.count == 1 && h.speech.texts.last == "Looking for a way round the next 500 metres.")
    }

    @Test func aNoteGoesToTheGroupAndHelpCannotBeSent() {
        let relay = FakeRelay(), asha = RideHarness(relay: relay), ravi = RideHarness(relay: relay)
        asha.model.group.name = "Asha"
        ravi.model.group.name = "Ravi"
        asha.model.handlebar.bindings.set(.tellGroupWait, for: .key("a"), .short)
        asha.startRide()
        press("a", on: asha)
        #expect(asha.speech.texts.last == "You're not in a group ride.")
        asha.speech.finish()
        asha.model.group.start()
        let invite = asha.model.group.membership?.invite
        invite.map(ravi.model.group.join)
        asha.wait(6)
        press("a", on: asha)
        #expect(ravi.model.group.banner?.text == "Asha: wait for me")
        #expect(asha.speech.texts.last == "Telling your group: wait for me.")
        #expect(!RiderAction.allCases.contains { $0.note == .help })
    }

    @Test func mutingSaysSoOnceAndStaysSilentAfter() {
        ride()
        press("m")
        #expect(!h.model.voiceEnabled && h.speech.texts.last == "Spoken directions off.")
        h.speech.finish()
        let said = h.speech.texts.count
        h.emit(metres: 100)
        press("n")
        #expect(h.speech.texts.count == said)
        h.wait(2)
        press("m")
        #expect(h.model.voiceEnabled && h.speech.texts.last == "Spoken directions on.")
    }

    @Test func reCentringNeedsTheAppInFront() {
        ride()
        h.model.isInBackground = { true }
        press("c")
        #expect(h.spy.recentres == 0)
        h.wait(2)
        h.model.isInBackground = { false }
        press("c")
        #expect(h.spy.recentres == 1)
    }

    @Test func zoomKeysStepTheMapAndAHeldKeyKeepsGoing() {
        ride()
        h.model.isInBackground = { false }
        let said = h.speech.texts.count
        press("+")
        press("-")
        #expect(h.spy.zooms == [-1, 1] && h.speech.texts.count == said, "the map moving says enough")
        for _ in 0..<5 {
            h.timers.advance(by: .milliseconds(100))
            press("up")
        }
        #expect(h.spy.zooms.suffix(5) == [-1, -1, -1, -1, -1])
        h.spy.zoomAnswer = false
        h.wait(2)
        press("f7")
        h.timers.advance(by: .milliseconds(100))
        press("f7")
        #expect(h.spy.zooms.count == 9 && h.speech.texts.count == said + 1 && h.speech.texts.last == "The map can't zoom right now.", "said once, not for every repeat")
    }

    @Test func zoomIsLeftAloneInTheBackground() {
        ride()
        h.model.isInBackground = { true }
        let said = h.speech.texts.count
        press("+")
        #expect(h.spy.zooms.isEmpty && h.speech.texts.count == said)
    }

    /// Some remotes go on sending the key while the button is held.
    @Test func aHeldKeyDoesNotRepeatAnAction() {
        ride()
        h.model.isInBackground = { false }
        for _ in 0..<40 {
            press("c")
            h.timers.advance(by: .milliseconds(100))
        }
        #expect(h.spy.recentres == 1)
    }

    @Test func onAJustRideRouteButtonsSayThereIsNoRoute() {
        h.model.startFreeRide()
        #expect(h.model.takesHandlebarPresses)
        press("n")
        #expect(h.speech.texts.last == "There's no route on this ride.")
        h.speech.finish()
        press("m")
        #expect(!h.model.voiceEnabled)
    }

    @Test func withASpanishVoiceTheAnswersAreSpanish() {
        h.speech.language = .spanish
        h.model.startFreeRide()
        press("n")
        #expect(h.speech.texts.last == "Este viaje no tiene ruta.")
        h.speech.finish()
        press("m")
        #expect(h.speech.texts.last == "Indicaciones por voz desactivadas.")
    }

    /// A Honda says only that a button was pressed, again and again while it is held.
    @Test func aHeldSelectBlocksTheRoadAndATapRepeatsTheDirection() {
        ride()
        h.wait()
        h.spy.riddenLine = (RouteLine(points: [h.office, FakeDirections.point(h.office, x: 0, y: 9_000)])!, 0)
        h.emit(metres: 300)
        h.speech.finish()
        h.model.handlebar.usesDashboardButtons = true
        h.model.bike.onButton?(HandlebarEvent(.select, .tap))
        let before = h.speech.texts.count
        h.timers.advance(by: .milliseconds(700))
        #expect(h.speech.texts.count == before + 1 && h.speech.texts.last?.contains("300 metres") == true && h.model.blocked.isEmpty)
        h.speech.finish()
        h.wait(1)
        for _ in 0..<5 {
            h.model.bike.onButton?(HandlebarEvent(.select, .tap))
            h.timers.advance(by: .milliseconds(300))
        }
        h.wait(1)
        #expect(h.model.blocked.count == 1 && h.speech.texts.last == "Looking for a way round the next 500 metres.")
    }

    private static let c = 0x06, n = 0x11

    /// A friend's name typed during a ride must not skip a stop.
    @Test func keysAreIgnoredWhileTextIsBeingTyped() {
        ride()
        h.model.isInBackground = { false }
        let handlebar = h.model.handlebar
        for (begins, ends) in [(UITextField.textDidBeginEditingNotification, UITextField.textDidEndEditingNotification),
                               (UITextView.textDidBeginEditingNotification, UITextView.textDidEndEditingNotification)] {
            let before = h.spy.recentres
            NotificationCenter.default.post(name: begins, object: nil)
            handlebar.key(usage: Self.c, modifiers: [])
            #expect(!handlebar.wantsKeys && h.spy.recentres == before)
            NotificationCenter.default.post(name: ends, object: nil)
            handlebar.key(usage: Self.c, modifiers: [])
            #expect(handlebar.wantsKeys && h.spy.recentres == before + 1)
            h.wait(2)
        }
    }

    @Test func keysHeldWithCommandAreLeftToTheSystem() {
        ride()
        h.model.isInBackground = { false }
        for held in [UIKeyModifierFlags.command, .control, .alternate] { h.model.handlebar.key(usage: Self.c, modifiers: held) }
        #expect(h.spy.recentres == 0 && h.model.handlebar.lastSeen == nil)
        h.model.handlebar.key(usage: Self.c, modifiers: .alphaShift)
        #expect(h.spy.recentres == 1, "caps lock doesn't matter")
    }

    @Test func aKeyIsNotEvenNotedOutsideARideAndTheSettings() {
        let handlebar = h.model.handlebar
        handlebar.key(usage: Self.n, modifiers: [])
        #expect(handlebar.lastSeen == nil)
        handlebar.isLearning = true
        handlebar.key(usage: Self.n, modifiers: [])
        #expect(handlebar.lastSeen?.input.button == .key("n") && h.speech.texts.isEmpty, "named, and nothing more")
        handlebar.key(usage: 0x2B, modifiers: [])
        #expect(handlebar.lastSeen?.input.button == .key("n"), "Tab is no button")
    }

    /// Away from a ride nothing in the app may lose the keyboard to it.
    @Test func theKeyViewCanHoldTheFocusOnlyWhileKeysAreWanted() {
        let view = HandlebarKeyView(handlebar: h.model.handlebar)
        #expect(!view.canBecomeFirstResponder)
        view.isListening = true
        #expect(view.canBecomeFirstResponder)
        view.isListening = false
        #expect(!view.canBecomeFirstResponder)
    }

    /// Nobody should look for a button that their dashboard doesn't have.
    @Test func dashboardButtonsAreListedOnlyForADashboardThatHasThem() {
        #expect(!h.model.bike.profile.reportsButtons)
        let shown = h.model.handlebar.bindings.triggers(dashboard: h.model.bike.profile.reportsButtons)
        #expect(!shown.isEmpty && shown.allSatisfy { $0.button.isKey })
    }

    @Test func theRidersButtonsAreStillThereNextTime() {
        h.model.handlebar.bindings.set(.toggleVoice, for: .key("f6"), .short)
        h.model.handlebar.usesDashboardButtons = true
        let again = RideHarness(storage: h.storage, defaults: h.defaults).model.handlebar
        #expect(again.bindings.action(for: .key("f6"), .short) == .toggleVoice && again.usesDashboardButtons)
        #expect(!RideHarness().model.handlebar.usesDashboardButtons, "off until the rider turns them on")
    }
}
