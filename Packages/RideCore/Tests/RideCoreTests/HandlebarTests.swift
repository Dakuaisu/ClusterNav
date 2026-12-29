import Foundation
import Testing
@testable import RideCore

@Suite("Handlebar presses")
struct HandlebarPressTests {
    private let clock = ManualClock()
    private let recognizer: HandlebarRecognizer

    init() { recognizer = HandlebarRecognizer(clock: clock) }

    private func pass(_ milliseconds: Int) { clock.advance(by: .milliseconds(milliseconds)) }
    private func short(_ button: HandlebarButton, isRepeat: Bool = false) -> [HandlebarInput] {
        [HandlebarInput(button: button, press: .short, isRepeat: isRepeat)]
    }
    private func long(_ button: HandlebarButton) -> [HandlebarInput] { [HandlebarInput(button: button, press: .long, isRepeat: false)] }

    @Test func aDecidedPressPassesStraightThrough() {
        #expect(recognizer.handle(HandlebarEvent(.select, .press(.short))) == short(.select))
        #expect(recognizer.handle(HandlebarEvent(.select, .press(.long))) == long(.select), "another press of the same button is its own")
        #expect(recognizer.deadline == nil && recognizer.poll().isEmpty)
    }

    /// A remote that repeats while it is held, or a switch that bounces, must not act twice.
    @Test func theSamePressAgainAtOnceIsMarkedAsARepeat() {
        let key = HandlebarButton.key("n")
        var inputs: [HandlebarInput] = []
        for _ in 0..<10 {
            inputs += recognizer.handle(HandlebarEvent(key, .press(.short)))
            pass(100)
        }
        #expect(inputs.count == 10 && inputs.filter { !$0.isRepeat }.count == 1 && inputs[0].isRepeat == false)
        pass(599)
        #expect(recognizer.handle(HandlebarEvent(key, .press(.short))) == short(key, isRepeat: true), "699 ms after the last")
        pass(700)
        #expect(recognizer.handle(HandlebarEvent(key, .press(.short))) == short(key))
    }

    @Test func aQuickDownAndUpIsAShortPress() {
        #expect(recognizer.handle(HandlebarEvent(.next, .down)).isEmpty)
        pass(599)
        #expect(recognizer.poll().isEmpty && recognizer.handle(HandlebarEvent(.next, .up)) == short(.next))
        #expect(recognizer.deadline == nil)
    }

    @Test func aButtonHeldDownIsALongPressWhileStillHeld() {
        _ = recognizer.handle(HandlebarEvent(.next, .down))
        #expect(recognizer.deadline == clock.now + .milliseconds(600))
        pass(300)
        #expect(recognizer.handle(HandlebarEvent(.next, .down)).isEmpty, "said again, it is still the same press")
        pass(300)
        #expect(recognizer.poll() == long(.next) && recognizer.poll().isEmpty && recognizer.deadline == nil)
        pass(500)
        #expect(recognizer.handle(HandlebarEvent(.next, .up)).isEmpty)
        _ = recognizer.handle(HandlebarEvent(.back, .down))
        pass(900)
        #expect(recognizer.handle(HandlebarEvent(.back, .up)) == long(.back), "nobody asked in between")
    }

    @Test func anUpWithoutADownIsIgnored() {
        #expect(recognizer.handle(HandlebarEvent(.next, .up)).isEmpty && recognizer.deadline == nil)
    }

    /// Honda's dashboard sends the same byte again and again while the button is held.
    @Test func aRunOfRepeatsFromAHeldButtonIsOneLongPress() {
        var decided: [(Int, HandlebarInput)] = []
        for time in stride(from: 0, through: 1_200, by: 300) {
            decided += recognizer.handle(HandlebarEvent(.select, .tap)).map { (time, $0) }
            pass(300)
        }
        pass(300)
        #expect(recognizer.poll().isEmpty, "the rest of it is swallowed")
        #expect(decided.map(\.0) == [900] && decided.map(\.1) == long(.select) && recognizer.deadline == nil)
    }

    @Test func oneTapIsAShortPressOnceTheButtonIsKnownToBeUp() {
        #expect(recognizer.handle(HandlebarEvent(.select, .tap)).isEmpty)
        #expect(recognizer.deadline == clock.now + .milliseconds(600))
        pass(599)
        #expect(recognizer.poll().isEmpty)
        pass(1)
        #expect(recognizer.poll() == short(.select) && recognizer.deadline == nil)
    }

    @Test func anotherButtonEndsARunAtOnce() {
        _ = recognizer.handle(HandlebarEvent(.select, .tap))
        pass(200)
        #expect(recognizer.handle(HandlebarEvent(.back, .tap)) == short(.select))
        pass(600)
        #expect(recognizer.poll() == short(.back))
        _ = recognizer.handle(HandlebarEvent(.select, .tap))
        pass(1_000)
        #expect(recognizer.handle(HandlebarEvent(.select, .tap)) == short(.select), "the one before was over long ago")
    }

    @Test func forgettingDropsAHalfPress() {
        _ = recognizer.handle(HandlebarEvent(.next, .down))
        _ = recognizer.handle(HandlebarEvent(.select, .tap))
        recognizer.reset()
        pass(2_000)
        #expect(recognizer.deadline == nil && recognizer.poll().isEmpty && recognizer.handle(HandlebarEvent(.next, .up)).isEmpty)
    }
}
