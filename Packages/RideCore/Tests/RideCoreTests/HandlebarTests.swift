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

    /// Every 0.3 seconds for a second and a half, as published for a PCX125.
    @Test func aHeldHondaButtonIsOneLongPress() {
        var decided: [HandlebarInput] = []
        for _ in 0..<5 {
            decided += recognizer.handle(HandlebarEvent(.select, .tap))
            pass(300)
            decided += recognizer.poll()
        }
        pass(600)
        decided += recognizer.poll()
        #expect(decided == long(.select))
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

@Suite("Handlebar bindings")
struct HandlebarBindingsTests {
    private func trigger(_ button: HandlebarButton, _ press: HandlebarPress) -> HandlebarBindings.Trigger { .init(button: button, press: press) }

    /// A slip of a glove must not send the group a message or change the route. A keyboard remote times the press itself
    /// and sends another key for a long one: `B` and `D` on the popular ones.
    @Test func consequencesAreOnLongPressesOrLongPressKeys() {
        for (trigger, action) in HandlebarBindings.standard where action == .roadBlocked || action == .skipStop || action.note != nil {
            if trigger.button.isKey { #expect([.key("b"), .key("d")].contains(trigger.button), "\(trigger)") } else { #expect(trigger.press == .long, "\(trigger)") }
        }
        for action in RiderAction.allCases {
            let word = action.rawValue.lowercased()
            #expect(!word.contains("help") && !word.contains("end"), "nobody can bind a call for help or the end of a ride: \(word)")
        }
    }

    @Test(arguments: [("n", RiderAction.repeatInstruction, "BarButtons"), ("return", .repeatInstruction, "Carpe Iter"), ("c", .recentreMap, "BarButtons, SilverFox"),
                      ("l", .recentreMap, "Remotek One"), ("d", .skipStop, "BarButtons, held"), ("b", .roadBlocked, "SilverFox, held"),
                      ("m", .toggleVoice, "Remotek One, twice"), ("=", .zoomIn, "BarButtons, without Shift"), ("+", .zoomIn, "a number pad"),
                      ("-", .zoomOut, "BarButtons"), ("f6", .zoomIn, "DMD Remote 2"), ("f7", .zoomOut, "DMD Remote 2"),
                      ("up", .zoomIn, "WunderLINQ"), ("down", .zoomOut, "WunderLINQ")])
    func theStandardKeysAreTheOnesPopularRemotesSend(key: String, action: RiderAction, remote: String) {
        #expect(HandlebarBindings().action(for: .key(key), .short) == action, "\(remote)")
    }

    @Test func onlyZoomGoesOnWhileAButtonIsHeld() {
        #expect(RiderAction.allCases.filter(\.mayRepeat) == [.zoomIn, .zoomOut])
        #expect(RiderAction.allCases.filter { $0.guardTime == .zero } == [.zoomIn, .zoomOut], "two steps are two taps")
    }

    @Test func aRidersChoiceWinsAndNothingCanBeChosen() {
        var bindings = HandlebarBindings()
        #expect(bindings.isStandard && bindings.action(for: .select, .long) == .roadBlocked && bindings.action(for: .key("a"), .short) == nil)
        bindings.set(.tellGroupFuel, for: .key("a"), .short)
        bindings.set(nil, for: .select, .long)
        #expect(bindings.action(for: .key("a"), .short) == .tellGroupFuel && bindings.action(for: .select, .long) == nil && !bindings.isStandard)
        #expect(bindings.action(for: .select, .short) == .repeatInstruction, "the other press keeps its own")
        #expect(bindings.triggers(dashboard: false).contains(trigger(.key("a"), .short)) && !bindings.triggers(dashboard: false).contains { !$0.button.isKey })
        #expect(bindings.triggers(dashboard: true).contains(trigger(.select, .long)), "also one that does nothing now")
        #expect(bindings.triggers(dashboard: true) == bindings.triggers(dashboard: true) && Set(bindings.triggers(dashboard: true)).count == bindings.triggers(dashboard: true).count)
        bindings.set(nil, for: .key("a"), .short)
        bindings.set(.roadBlocked, for: .select, .long)
        #expect(bindings == HandlebarBindings() && bindings.isStandard, "back to the standard leaves nothing behind")
    }

    @Test func bindingsSurviveStorageAndUnknownWordsFallBack() throws {
        var bindings = HandlebarBindings()
        bindings.set(.toggleVoice, for: .key("f6"), .short)
        bindings.set(nil, for: .key("b"), .short)
        #expect(try JSONDecoder().decode(HandlebarBindings.self, from: JSONEncoder().encode(bindings)) == bindings)
        let newer = Data(#"{"changed":{"key.n/short":"openSunroof","key.c/short":"none","nonsense":"toggleVoice"}}"#.utf8)
        let read = try JSONDecoder().decode(HandlebarBindings.self, from: newer)
        #expect(read.action(for: .key("n"), .short) == .repeatInstruction && read.action(for: .key("c"), .short) == nil)
        #expect(!read.triggers(dashboard: true).contains { $0.button.rawValue == "nonsense" })
    }

    /// By its place on the keyboard, whatever layout the phone is set to.
    @Test func keysAreNamedByWhatTheRemoteSends() {
        let expected: [(Int, HandlebarButton?)] = [(0x04, .key("a")), (0x06, .key("c")), (0x1D, .key("z")), (0x1E, .key("1")), (0x27, .key("0")), (0x28, .key("return")),
                                                   (0x58, .key("return")), (0x29, .key("escape")), (0x2C, .key("space")), (0x2D, .key("-")), (0x56, .key("-")),
                                                   (0x2E, .key("=")), (0x57, .key("+")), (0x3A, .key("f1")), (0x3F, .key("f6")), (0x45, .key("f12")),
                                                   (0x4F, .key("right")), (0x50, .key("left")), (0x51, .key("down")), (0x52, .key("up")),
                                                   (0x2B, nil), (0xE1, nil), (0x03, nil), (0x46, nil), (-1, nil)]
        for (usage, button) in expected { #expect(HandlebarButton.key(usage: usage) == button, "\(usage)") }
        #expect(HandlebarButton.key("c").isKey && !HandlebarButton.select.isKey)
    }

    @Test func everyActionAndButtonHasWordsForTheRider() {
        #expect(Set(RiderAction.allCases.map(\.title)).count == RiderAction.allCases.count && RiderAction.allCases.allSatisfy { !$0.title.isEmpty })
        #expect([HandlebarButton.select, .key("c"), .key("up"), .key("return"), .key("f6"), .key("="), .key("7")].map(\.name)
            == ["Select", "C key", "Up arrow key", "Return key", "F6 key", "= key", "7 key"])
        #expect(RiderAction.allCases.compactMap(\.note).count == 5 && RiderAction.allCases.allSatisfy { $0.note != .help })
        for action in RiderAction.allCases where !action.mayRepeat {
            let hasConsequences = action == .skipStop || action == .roadBlocked || action.note != nil
            #expect(action.guardTime == (hasConsequences ? .seconds(5) : .milliseconds(1_500)), "\(action)")
        }
    }
}
