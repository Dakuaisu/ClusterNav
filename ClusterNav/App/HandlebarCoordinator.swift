import Foundation
import Observation
import RideCore

/// Takes button presses from a dashboard or a remote, works out what the rider did and what it is bound to, and passes
/// the action on during a ride. What an action does stays with `AppModel`.
@MainActor
@Observable
final class HandlebarCoordinator {
    struct Seen: Equatable {
        let input: HandlebarInput
        let at: Date
        let action: RiderAction?
    }

    var bindings: HandlebarBindings {
        didSet { defaults.store(bindings, forKey: Self.bindingsKey) }
    }
    /// Off at first: no dashboard's buttons have been tried on a bike.
    var usesDashboardButtons: Bool {
        didSet { defaults.set(usesDashboardButtons, forKey: Self.dashboardKey) }
    }
    /// For the settings screen, which names each press.
    private(set) var lastSeen: Seen?
    /// That screen is open.
    var isLearning = false

    @ObservationIgnored var isOnRide: () -> Bool = { false }
    @ObservationIgnored var onAction: ((RiderAction) -> Void)?

    private static let bindingsKey = "handlebarBindings"
    private static let dashboardKey = "usesDashboardButtons"
    @ObservationIgnored private let clock: RideClock
    @ObservationIgnored private let timers: RideTimers
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let recognizer: HandlebarRecognizer
    @ObservationIgnored private var timer: TimerToken?
    @ObservationIgnored private var passedOnAt: [RiderAction: MonotonicInstant] = [:]

    init(clock: RideClock, timers: RideTimers, defaults: UserDefaults) {
        self.clock = clock
        self.timers = timers
        self.defaults = defaults
        recognizer = HandlebarRecognizer(clock: clock)
        bindings = defaults.data(forKey: Self.bindingsKey).flatMap { try? JSONDecoder().decode(HandlebarBindings.self, from: $0) } ?? HandlebarBindings()
        usesDashboardButtons = defaults.bool(forKey: Self.dashboardKey)
    }

    func dashboard(_ event: HandlebarEvent) { take(recognizer.handle(event)) }

    func keyboard(_ event: HandlebarEvent) { take(recognizer.handle(event)) }

    /// A button that was held when the link went has no end any more.
    func linkLost() {
        recognizer.reset()
        waitForMore()
    }

    private func take(_ inputs: [HandlebarInput]) {
        inputs.forEach(act)
        waitForMore()
    }

    /// Time alone can decide a press: held long enough, or let go long enough ago.
    private func waitForMore() {
        timer?.cancel()
        timer = recognizer.deadline.map { deadline in
            timers.schedule(after: max(deadline.duration(since: clock.now), .zero)) { [weak self] in
                guard let self else { return }
                take(recognizer.poll())
            }
        }
    }

    private func act(_ input: HandlebarInput) {
        let action = bindings.action(for: input.button, input.press)
        lastSeen = Seen(input: input, at: clock.wallNow, action: action)
        guard isOnRide(), input.button.isKey || usesDashboardButtons, let action, !input.isRepeat || action.mayRepeat,
              passedOnAt[action].map({ clock.now.duration(since: $0) >= action.guardTime }) ?? true else { return }
        passedOnAt[action] = clock.now
        onAction?(action)
    }
}
