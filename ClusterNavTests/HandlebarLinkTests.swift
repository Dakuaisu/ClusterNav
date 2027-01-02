import Foundation
import RideCore
import Testing
@testable import ClusterNav

/// A dashboard that passes its buttons on, before any driver does: byte 1 is a press, byte 2 makes it write something.
private struct PressingSession: ClusterSession {
    var opening: [ClusterStep] = []

    mutating func start() -> [ClusterStep] { opening }
    mutating func received(_ bytes: [UInt8], from characteristic: String) -> [ClusterStep] {
        switch bytes.first {
        case 1: [.button(HandlebarEvent(.select, .press(.short)))]
        case 2: [.write([9], to: "FFF1", response: true), .wait(milliseconds: 5_000)]
        case 3: [.write([8], to: "FFF1", response: true), .button(HandlebarEvent(.next, .down))]
        default: []
        }
    }
    mutating func timedOut() -> [ClusterStep] { [.button(HandlebarEvent(.menu, .press(.short)))] }
}

@MainActor
struct HandlebarLinkTests {
    private final class Heard { var events: [HandlebarEvent] = [] }

    private func link(_ session: PressingSession = PressingSession()) -> (LinkHarness, FakeBike, Heard) {
        let (h, bike) = LinkHarness.ready("SBM210000000", .suzuki), heard = Heard()
        h.link.onButton = { heard.events.append($0) }
        h.link.begin(session)
        return (h, bike, heard)
    }

    @Test func aPressFromTheDashboardReachesTheAppAtOnce() {
        let (h, bike, heard) = link()
        bike.say([1], on: "FFF2", to: h.link)
        #expect(heard.events == [HandlebarEvent(.select, .press(.short))] && h.link.state.isReady)
    }

    @Test func aPressIsNotHeldBackByAStepThatWaits() {
        let (h, bike, heard) = link(), before = bike.writes.count
        bike.say([2], on: "FFF2", to: h.link)
        #expect(bike.writes.count == before + 1 && !bike.unanswered.isEmpty)
        bike.say([1], on: "FFF2", to: h.link)
        bike.say([3], on: "FFF2", to: h.link)
        #expect(heard.events == [HandlebarEvent(.select, .press(.short)), HandlebarEvent(.next, .down)])
        #expect(bike.writes.count == before + 1, "what else it wants still waits its turn")
    }

    /// Any answer stops the clock that a session has set. A press isn't one.
    @Test func aPressDoesNotStopTheSetupClock() {
        let (h, bike, heard) = link(PressingSession(opening: [.timer(milliseconds: 1_000)]))
        h.pass(.milliseconds(500))
        bike.say([1], on: "FFF2", to: h.link)
        h.pass(.milliseconds(600))
        #expect(heard.events.map(\.button) == [.select, .menu], "it was asked again when the time was up")
    }

    @Test func anAnswerBeforeWriteConfirmationCancelsTheQueuedTimer() {
        let (h, bike, heard) = link(PressingSession(opening: [.write([9], to: "FFF1", response: true), .timer(milliseconds: 1_000)]))
        bike.say([3], on: "FFF2", to: h.link)
        bike.answerAll(h.link)
        h.pass(.seconds(2))
        #expect(heard.events.map(\.button) == [.next])
    }

    @Test func dashboardPressesActOnlyOnceTheRiderAllowsThem() {
        let h = RideHarness(), press = HandlebarEvent(.select, .press(.short))
        h.startRide()
        h.emit(metres: 300)
        h.speech.finish()
        let before = h.speech.texts.count
        h.model.bike.onButton?(press)
        #expect(h.speech.texts.count == before && h.model.handlebar.lastSeen?.action == .repeatInstruction)
        h.model.handlebar.usesDashboardButtons = true
        h.wait(2)
        h.emit(metres: 250)
        h.speech.finish()
        let said = h.speech.texts.count
        h.model.bike.onButton?(press)
        #expect(h.speech.texts.count == said + 1 && h.speech.texts.last?.contains("250 metres") == true)
    }

    @Test func aLostLinkForgetsAHalfPress() {
        let h = RideHarness(), pump = h.attachBike(RecordingTransport())
        h.startRide()
        h.model.handlebar.usesDashboardButtons = true
        h.model.bike.onButton?(HandlebarEvent(.select, .down))
        h.model.bike.disconnect()
        while pump.hasWriteInFlight { pump.didCompleteWrite(on: .navigation, success: true) }
        #expect(!h.model.bike.state.isReady)
        h.wait(1)
        #expect(h.model.handlebar.lastSeen == nil)
    }
}
