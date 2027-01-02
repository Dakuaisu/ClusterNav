import CoreLocation
import Observation
import RideCore

@MainActor
protocol AutoRideNotices: AnyObject {
    /// The rider tapped End ride on the notice.
    var onEnd: (() -> Void)? { get set }
    func requestPermission()
    func rideStarted()
    func rideEnded()
    func clear()
}

/// Starts Just ride once the connected bike moves, and ends it after the bike has been switched off.
@MainActor
@Observable
final class AutoRide {
    /// About 10 km/h: faster than pushing the bike or walking beside it.
    static let ridingMetresPerSecond = 2.8
    static let samplesNeeded = 3
    static let waitsToSetOff: Duration = .seconds(600)
    static let waitsAfterBike: Duration = .seconds(180)
    private static let key = "autoStartsRides"

    private(set) var enabled: Bool
    private(set) var isWaiting = false
    private(set) var isRunning = false

    @ObservationIgnored var makeLocation: () -> LocationClient = { CoreLocationClient() }
    @ObservationIgnored var mayLocate: () -> Bool = { false }
    @ObservationIgnored var canStart: () -> Bool = { false }
    @ObservationIgnored var isRiding: () -> Bool = { false }
    @ObservationIgnored var start: () -> Bool = { false }
    @ObservationIgnored var canEnd: () -> Bool = { false }
    @ObservationIgnored var end: () -> Void = {}

    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let clock: RideClock
    @ObservationIgnored private let timers: RideTimers
    @ObservationIgnored private let notices: AutoRideNotices?
    @ObservationIgnored private var location: LocationClient?
    @ObservationIgnored private var giveUp: TimerToken?
    @ObservationIgnored private var ending: TimerToken?
    @ObservationIgnored private var connected = false
    @ObservationIgnored private var lostAt: MonotonicInstant?
    /// One ride per time out: after one has ended, or nobody set off, only a new connection brings another.
    @ObservationIgnored private var hasChance = false
    @ObservationIgnored private var isStarting = false
    @ObservationIgnored private var fast = 0
    @ObservationIgnored private var lastSample = Date.distantPast

    init(defaults: UserDefaults, clock: RideClock, timers: RideTimers, notices: AutoRideNotices?) {
        (self.defaults, self.clock, self.timers, self.notices) = (defaults, clock, timers, notices)
        enabled = defaults.bool(forKey: Self.key)
        notices?.onEnd = { [weak self] in
            guard let self, isRunning else { return }
            end()
        }
    }

    func setEnabled(_ on: Bool) {
        guard on != enabled else { return }
        enabled = on
        defaults.set(on, forKey: Self.key)
        if on {
            notices?.requestPermission()
            hasChance = connected && !isRiding()
            waitForMovement()
        } else {
            stopWaiting()
            ending?.cancel()
            isRunning = false
            notices?.clear()
        }
    }

    func bikeConnected() {
        connected = true
        ending?.cancel()
        // A link that only dropped out for a moment is still the same time out.
        if lostAt.map({ clock.now.duration(since: $0) >= Self.waitsAfterBike }) ?? true { hasChance = !isRiding() }
        waitForMovement()
    }

    func bikeLeft() {
        connected = false
        lostAt = clock.now
        stopWaiting()
        if isRunning { endSoon() }
    }

    /// The app was opened, the first moment it can look with location allowed only while using it, or a place was looked up.
    func resume() { waitForMovement() }

    func rideStarted() {
        hasChance = false
        if !isStarting { stopWaiting() }
    }

    func rideEnded() {
        guard isRunning else { return }
        isRunning = false
        ending?.cancel()
        notices?.clear()
    }

    /// Every position during a ride. Riding on without the link puts the end off.
    func rode(_ sample: LocationSample) {
        guard isRunning, !connected, isRiding(sample) else { return }
        endSoon()
    }

    private func waitForMovement() {
        guard enabled, connected, hasChance else { return }
        guard canStart() else { return stopWaiting() }
        guard !isWaiting, mayLocate() else { return }
        let location = location ?? makeLocation()
        self.location = location
        location.onSamples = { [weak self] in $0.forEach { self?.moved($0) } }
        location.onAuthorizationDenied = { [weak self] in self?.stopWaiting() }
        (isWaiting, fast, lastSample) = (true, 0, .distantPast)
        location.start(background: true, precise: false)
        giveUp = timers.schedule(after: Self.waitsToSetOff) { [weak self] in
            self?.hasChance = false
            self?.stopWaiting()
        }
    }

    private func stopWaiting() {
        giveUp?.cancel()
        guard isWaiting else { return }
        isWaiting = false
        location?.stop()
    }

    private func moved(_ sample: LocationSample) {
        guard isWaiting, sample.timestamp > lastSample else { return }
        guard canStart() else { return stopWaiting() }
        lastSample = sample.timestamp
        fast = isRiding(sample) ? fast + 1 : 0
        guard fast >= Self.samplesNeeded else { return }
        // These positions stop only once the ride has its own: in the background iOS lets an app go on with them, but not begin.
        isStarting = true
        isRunning = start()
        isStarting = false
        if isRunning { stopWaiting() }
        if isRunning { notices?.rideStarted() }
    }

    private func isRiding(_ sample: LocationSample) -> Bool {
        let age = clock.wallNow.timeIntervalSince(sample.timestamp)
        return (sample.speed ?? 0) >= Self.ridingMetresPerSecond && (0...50).contains(sample.horizontalAccuracy) && (-1...10).contains(age)
    }

    private func endSoon() {
        ending?.cancel()
        ending = timers.schedule(after: Self.waitsAfterBike) { [weak self] in
            guard let self, isRunning, !connected else { return }
            guard canEnd() else { return endSoon() }
            end()
            notices?.rideEnded()
        }
    }
}
