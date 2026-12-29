import Foundation

/// Tells short presses from long ones, whatever a source reports, and marks the ones that are a held or bouncing button.
public final class HandlebarRecognizer {
    /// After what other apps and remotes use. **Never measured on a device.**
    public struct Timing: Sendable, Equatable {
        public var longPress: Duration = .milliseconds(600)
        /// Reports closer together than this are one button being held.
        public var tapGap: Duration = .milliseconds(600)
        public var tapRun: Duration = .milliseconds(800)
        public var repeatWindow: Duration = .milliseconds(700)
        public init() {}
    }

    private struct Trigger: Hashable { let button: HandlebarButton, press: HandlebarPress }
    private struct Hold { let since: MonotonicInstant; var isDecided = false }
    private struct Run {
        let button: HandlebarButton
        let since: MonotonicInstant
        var last: MonotonicInstant
        var isDecided = false
    }

    private let clock: RideClock
    private let timing: Timing
    private var held: [HandlebarButton: Hold] = [:]
    private var run: Run?
    private var decidedAt: [Trigger: MonotonicInstant] = [:]

    public init(clock: RideClock, timing: Timing = Timing()) {
        self.clock = clock
        self.timing = timing
    }

    public func handle(_ event: HandlebarEvent) -> [HandlebarInput] {
        let button = event.button, now = clock.now
        switch event.kind {
        case .press(let press): return [decide(button, press)]
        case .down:
            if held[button] == nil { held[button] = Hold(since: now) }
            return []
        case .up:
            guard let hold = held.removeValue(forKey: button), !hold.isDecided else { return [] }
            return [decide(button, now.duration(since: hold.since) < timing.longPress ? .short : .long)]
        case .tap:
            guard var current = run, current.button == button, now.duration(since: current.last) < timing.tapGap else {
                let ended = endRun()
                run = Run(button: button, since: now, last: now)
                return ended
            }
            current.last = now
            let isLong = !current.isDecided && now.duration(since: current.since) >= timing.tapRun
            if isLong { current.isDecided = true }
            run = current
            return isLong ? [decide(button, .long)] : []
        }
    }

    /// What time alone has decided since. Worth asking at `deadline`.
    public func poll() -> [HandlebarInput] {
        let now = clock.now
        var inputs: [HandlebarInput] = []
        for (button, hold) in held.sorted(by: { $0.value.since < $1.value.since })
        where !hold.isDecided && now.duration(since: hold.since) >= timing.longPress {
            held[button]?.isDecided = true
            inputs.append(decide(button, .long))
        }
        if let run, now.duration(since: run.last) >= timing.tapGap { inputs += endRun() }
        return inputs
    }

    public var deadline: MonotonicInstant? {
        let holds = held.values.filter { !$0.isDecided }.map { $0.since + timing.longPress }
        return (holds + [run.map { $0.last + timing.tapGap }].compactMap { $0 }).min()
    }

    /// Forgets presses that are only half done, such as when the link is lost.
    public func reset() {
        held = [:]
        run = nil
    }

    private func endRun() -> [HandlebarInput] {
        defer { run = nil }
        return run.map { $0.isDecided ? [] : [decide($0.button, .short)] } ?? []
    }

    private func decide(_ button: HandlebarButton, _ press: HandlebarPress) -> HandlebarInput {
        let trigger = Trigger(button: button, press: press), now = clock.now
        let isRepeat = decidedAt[trigger].map { now.duration(since: $0) < timing.repeatWindow } ?? false
        decidedAt[trigger] = now
        return HandlebarInput(button: button, press: press, isRepeat: isRepeat)
    }
}
