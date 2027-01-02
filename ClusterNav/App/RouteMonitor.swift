import Observation
import Foundation
import RideCore

enum RideAlertPriority {
    struct Input {
        var guidanceEligible = true
        var crash = false
        var imminentTurn = false
        var bend = false
        var hazard = false
        var groupHelp = false
        var routeFailure = false
    }

    struct Selection: Equatable {
        let turn: Bool
        let warning: Bool
        let groupHelp: Bool
        let routeFailure: Bool
        let routine: Bool
        let automaticSwitch: Bool
    }

    static func select(_ input: Input) -> Selection {
        let turn = input.guidanceEligible && !input.crash
        let warning = turn && (input.bend || input.hazard)
        let help = input.groupHelp && !input.crash
        let failure = input.routeFailure && !input.crash && !input.imminentTurn && !warning && !help
        let routine = turn && !input.imminentTurn && !warning && !help && !input.routeFailure
        return Selection(turn: turn, warning: warning, groupHelp: help, routeFailure: failure,
                         routine: routine, automaticSwitch: routine)
    }

    static func imminent(_ step: GuidanceStep?) -> Bool {
        guard let step, (0...150).contains(step.distanceMetres) else { return false }
        return step.maneuver != .straight && step.maneuver != .arrival && step.maneuver != .unsupported
    }

    @MainActor static func forRide(_ model: AppModel) -> Selection {
        let failed: Bool
        if case .failed = model.routeOperation { failed = true } else { failed = false }
        return select(Input(guidanceEligible: model.health.directionEligible,
                            crash: model.crashWatch.incident != nil,
                            imminentTurn: imminent(model.guidance?.step),
                            bend: model.bend != nil, hazard: model.roadAlerts.current != nil,
                            groupHelp: model.group.someoneNeedsHelp, routeFailure: failed))
    }
}

/// What is said and shown about the road ahead during a ride: a faster route, traffic, sharp bends. It decides what is
/// worth mentioning and for how long; changing the route stays with `AppModel`.
@MainActor
@Observable
final class RouteMonitor {
    /// What the rider wants to hear about.
    struct Wishes {
        let fasterRoutes: Bool
        let switches: Bool
        let traffic: Bool
    }

    private(set) var fasterRoute: FasterRouteOffer?
    /// A bend close ahead that calls for slowing down. On the phone, and on a display that has a sign for it.
    private(set) var bend: SharpBend?
    /// Minutes that traffic has added since the route was chosen, for a moment after it is noticed.
    private(set) var trafficDelay: Int?
    /// How much slower than the quickest one the rider's own choice was. An offer has to beat that too.
    @ObservationIgnored var acceptedSeconds = 0.0

    @ObservationIgnored var onCheckDue: (() -> Void)?
    /// The rider has said nothing about the offer in time.
    @ObservationIgnored var onOfferUnanswered: (() -> Void)?
    @ObservationIgnored var onDiscard: ((PreparedRouteHandle) -> Void)?

    @ObservationIgnored private let clock: RideClock
    @ObservationIgnored private let timers: RideTimers
    @ObservationIgnored private let voice: VoiceGuide
    @ObservationIgnored private var bendSpoken: (along: Double?, at: MonotonicInstant)?
    @ObservationIgnored private var traffic = TrafficWatch()
    @ObservationIgnored private var trafficTimer: TimerToken?
    @ObservationIgnored private var checkRequest: UUID?
    @ObservationIgnored private var checkTimer: TimerToken?
    @ObservationIgnored private var pausedUntil: MonotonicInstant?
    @ObservationIgnored private var offerTimer: TimerToken?
    @ObservationIgnored private var offerPresentation: UUID?
    @ObservationIgnored private var routineIsVisible = true
    private(set) var offerIsPresented = false

    init(clock: RideClock, timers: RideTimers, voice: VoiceGuide) {
        self.clock = clock
        self.timers = timers
        self.voice = voice
    }

    // MARK: Checks

    /// Starts the wait for the next check again, or ends it.
    func schedule(_ isWanted: Bool) {
        checkTimer?.cancel()
        checkRequest = nil
        guard isWanted else { return }
        checkTimer = timers.schedule(after: AppModel.routeCheckInterval) { [weak self] in self?.onCheckDue?() }
    }

    func beginCheck() -> UUID {
        let id = UUID()
        checkRequest = id
        return id
    }

    func dropCheck() { checkRequest = nil }

    func answered(_ id: UUID, _ check: RouteCheck, isWanted: Bool, _ wishes: Wishes, canPresentRoutine: Bool = true) {
        guard checkRequest == id, isWanted else {
            if let offer = check.offer { onDiscard?(offer.handle) }
            return
        }
        checkRequest = nil
        routineIsVisible = canPresentRoutine
        let delay = check.left.flatMap { traffic.update(secondsLeft: $0.seconds, metresLeft: $0.metres, at: clock.now) }
        if let offer = check.offer {
            if wishes.fasterRoutes, offer.savedSeconds >= acceptedSeconds + 120, pausedUntil.map({ clock.now >= $0 }) ?? true {
                return show(offer, switches: wishes.switches, canPresent: canPresentRoutine)
            }
            onDiscard?(offer.handle)
        }
        if wishes.traffic, let delay { showTrafficDelay(minutes: Int((delay / 60).rounded()), announce: canPresentRoutine) }
    }

    /// Another route is being ridden: what was known about the old one no longer counts.
    func routeChanged(to option: RouteOption?) {
        traffic = TrafficWatch()
        if let option { _ = traffic.update(secondsLeft: option.expectedSeconds, metresLeft: option.distanceMetres, at: clock.now) }
        dismissTrafficDelay()
        withdrawOffer()
        bend = nil
        if let bendSpoken { self.bendSpoken = (nil, bendSpoken.at) }
    }

    /// The ride, or this leg of it, is over.
    func end() {
        schedule(false)
        pausedUntil = nil
        routeChanged(to: nil)
        bendSpoken = nil
    }

    // MARK: Traffic

    private func showTrafficDelay(minutes: Int, announce: Bool) {
        trafficTimer?.cancel()
        trafficDelay = minutes
        trafficTimer = timers.schedule(after: AppModel.trafficDelayLifetime) { [weak self] in self?.trafficDelay = nil }
        if announce {
            voice.announce(SpokenLine("Traffic ahead. About \(minutes) minutes more.", "Hay tráfico más adelante. Unos \(minutes) minutos más."),
                           aboutRoute: true, importance: .routine,
                           whileRelevant: { [weak self] in self?.routineIsVisible == true && self?.trafficDelay == minutes })
        }
    }

    func dismissTrafficDelay() {
        trafficTimer?.cancel()
        trafficDelay = nil
    }

    // MARK: Faster routes

    private func show(_ offer: FasterRouteOffer, switches: Bool, canPresent: Bool) {
        if fasterRoute?.handle != offer.handle { withdrawOffer() }
        dismissTrafficDelay()
        fasterRoute = offer
        offerIsPresented = false
        setOfferVisible(canPresent, switches: switches)
    }

    func setOfferVisible(_ visible: Bool, switches: Bool) {
        routineIsVisible = visible
        guard let offer = fasterRoute else { return }
        guard visible else { return deferOffer() }
        guard !offerIsPresented else { return }
        offerIsPresented = true
        let presentation = UUID()
        offerPresentation = presentation
        let wait = switches ? AppModel.fasterSwitchDelay : AppModel.fasterOfferLifetime
        offerTimer?.cancel()
        offerTimer = timers.schedule(after: wait) { [weak self] in self?.onOfferUnanswered?() }
        let tolls = offer.option.hasTolls
        let english = "There's a faster route. It saves about \(offer.minutes) minutes." + (tolls ? " It has tolls." : "")
        let spanish = "Hay una ruta más rápida. Ahorra unos \(offer.minutes) minutos." + (tolls ? " Tiene peajes." : "")
        voice.announce(SpokenLine(english + (switches ? " Switching soon, unless you cancel." : ""),
                                  spanish + (switches ? " Cambiaremos pronto, a menos que canceles." : "")),
                       aboutRoute: true, importance: switches ? .essential : .routine,
                       whileRelevant: { [weak self] in self?.offerPresentation == presentation && self?.routineIsVisible == true })
    }

    func setRoutineVisibility(_ visible: Bool) { routineIsVisible = visible }

    func withdrawOffer() {
        offerTimer?.cancel()
        offerIsPresented = false
        offerPresentation = nil
        guard let offer = fasterRoute else { return }
        fasterRoute = nil
        onDiscard?(offer.handle)
    }

    func declineOffer() {
        pausedUntil = clock.now + AppModel.fasterPause
        withdrawOffer()
    }

    func deferOffer() {
        guard fasterRoute != nil else { return }
        offerTimer?.cancel()
        offerTimer = nil
        offerIsPresented = false
        offerPresentation = nil
    }

    /// It is the route being ridden now, so there is nothing to discard.
    func offerTaken() {
        offerTimer?.cancel()
        offerIsPresented = false
        offerPresentation = nil
        fasterRoute = nil
        acceptedSeconds = 0
    }

    // MARK: Bends

    func showBend(_ next: SharpBend?) {
        if next != bend { bend = next }
        guard let next, next.isHeavy, next.along != bendSpoken?.along,
              bendSpoken.map({ clock.now.duration(since: $0.at) >= AppModel.bendVoicePause }) ?? true else { return }
        bendSpoken = (next.along, clock.now)
        voice.announce(SpokenLine("\(next.isHairpin ? "Hairpin" : "Sharp bend") \(next.isLeft ? "left" : "right").",
                                  "Curva \(next.isHairpin ? "muy cerrada" : "cerrada") a la \(next.isLeft ? "izquierda" : "derecha")."),
                       aboutRoute: true, whileRelevant: { [weak self] in self?.bend?.along == next.along })
    }

    func hideBend() { bend = nil }
}
