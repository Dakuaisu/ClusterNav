import Foundation
import Observation
import RideCore

@MainActor
enum CarPlaySceneBootstrap {
    static func connect(surface: any CarPlaySurface, model: () -> AppModel = { AppModel.shared }) -> CarPlayCoordinator {
        let coordinator = CarPlayCoordinator(model: model(), surface: surface)
        coordinator.connect()
        return coordinator
    }
}

@MainActor
final class CarPlayCoordinator: CarPlaySurfaceDelegate {
    private let model: AppModel
    private let surface: any CarPlaySurface
    private var connected = false
    private var ready = false
    private var connectionID: UUID?
    private var eventObserver: UUID?
    private var stateObserver: UUID?
    private var preview: CarPlayTrip?
    private var activeTrip: CarPlayTrip?
    private var activeSession: SessionID?
    private var arrivedSession: SessionID?
    private var lastTraffic: Int?
    private var lastError: String?
    private var lastCrash: CompanionCrashAlert?
    private var fixTimer: TimerToken?
    private var fixExpiresAt: MonotonicInstant?

    init(model: AppModel, surface: any CarPlaySurface) {
        self.model = model
        self.surface = surface
    }

    func connect() {
        guard !connected else { return }
        connected = true
        let id = UUID()
        connectionID = id
        surface.delegate = self
        surface.installRoot { [weak self] success in
            guard let self, connected, !ready, connectionID == id else { return }
            guard success else { disconnect(); return }
            ready = true
            model.foregroundSafetyCheck()
            stateObserver = model.companion.observeState { [weak self] _ in
                guard let self, connected, ready else { return }
                surface.revalidateNavigationAlerts()
            }
            eventObserver = model.companion.observeEvents { [weak self] in self?.receive($0) }
            showExistingAlerts()
            observe(id)
        }
    }

    func disconnect() {
        guard connected else { return }
        connected = false
        ready = false
        connectionID = nil
        surface.revalidateNavigationAlerts()
        if let eventObserver { model.companion.removeEventObserver(eventObserver) }
        if let stateObserver { model.companion.removeStateObserver(stateObserver) }
        eventObserver = nil
        stateObserver = nil
        fixTimer?.cancel()
        fixTimer = nil
        fixExpiresAt = nil
        if preview != nil { surface.hidePreview(); preview = nil }
        if activeTrip != nil { surface.endGuidance(arrived: false); activeTrip = nil }
        surface.updateCrashAlert(nil)
        lastCrash = nil
        surface.delegate = nil
    }

    func showDestinations() {
        guard connected, ready else { return }
        var sections: [CarPlayPlaceSection] = []
        let shortcuts = [("Home", model.places.home), ("Work", model.places.work)].compactMap { title, place in
            place.map { CarPlayPlace(title: title, destination: .place($0)) }
        }
        if !shortcuts.isEmpty { sections.append(.init(title: "Shortcuts", places: shortcuts)) }
        let favourites = model.favourites.items.map { CarPlayPlace(title: $0.label, destination: .place($0)) }
        if !favourites.isEmpty { sections.append(.init(title: "Favourites", places: favourites)) }
        let recents = model.places.recents.map { CarPlayPlace(title: $0.label, destination: .place($0)) }
        if !recents.isEmpty { sections.append(.init(title: "Recent", places: recents)) }
        let routes = model.routes.routes.map { CarPlayPlace(title: $0.name, destination: .route(SavedRouteRef(id: $0.id))) }
        if !routes.isEmpty { sections.append(.init(title: "Saved routes", places: routes)) }
        surface.showPlaces(sections)
    }

    func selectDestination(_ destination: CarPlayDestination) {
        guard connected, ready else { return }
        switch destination {
        case .place(let place): model.navigate(to: place)
        case .route(let route): model.rideRoute(route)
        }
    }

    func previewRoute(_ id: RouteOption.ID) {
        guard connected, ready else { return }
        model.selectRoute(id)
    }

    func startRoute(_ id: RouteOption.ID) {
        guard connected, ready, case .preview = model.stage else { return }
        model.selectRoute(id)
        guard model.selectedRouteID == id else { return }
        model.startNavigation()
    }

    func cancelRoute() {
        guard connected else { return }
        switch model.stage {
        case .choosing, .failed: return
        default: break
        }
        if activeTrip != nil { surface.endGuidance(arrived: false); activeTrip = nil }
        if preview != nil { surface.hidePreview(); preview = nil }
        model.stopNavigation()
        if ready { refresh() }
    }

    func acknowledgeCrash(_ id: UUID) {
        guard connected, ready, model.companion.state.crash?.id == id,
              let incident = model.crashWatch.incident, incident.id == id, !incident.rehearsal else { return }
        model.crashWatch.okay(id)
    }

    private func observe(_ id: UUID) {
        guard connected, ready, connectionID == id else { return }
        withObservationTracking {
            refresh()
        } onChange: { [weak self] in
            Task { @MainActor [weak self] in self?.observe(id) }
        }
    }

    private func refresh() {
        guard connected else { return }
        let stage = model.stage
        let state = model.companion.state
        let traffic = model.trafficDelay
        updateCrash(state.crash)
        _ = model.lastFixTime
        let line = routeLine()
        let fix = currentFix()
        let markers = model.group.markers
        let meeting = model.group.meetingPoint?.at
        let isPreview: Bool = if case .preview = stage { true } else { false }
        surface.renderMap(.init(line: line, fix: fix, metresToTurn: state.navigation?.step.map { Double($0.distanceMetres) },
                                markers: markers, meeting: meeting, isPreview: isPreview))

        switch stage {
        case .choosing, .failed:
            surface.setControls(placesEnabled: true, cancelEnabled: false)
        default:
            surface.setControls(placesEnabled: false, cancelEnabled: true)
        }
        switch stage {
        case .preview(let pending):
            if let trip = trip(to: pending, line: line, fix: fix), preview != trip {
                preview = trip
                surface.showPreview(trip)
            }
        case .navigating(let pending):
            if preview != nil { surface.hidePreview(); preview = nil }
            if activeTrip != nil, activeSession != state.session {
                surface.endGuidance(arrived: false)
                activeTrip = nil
            }
            if activeTrip == nil, arrivedSession != state.session,
               let trip = trip(to: pending, line: line, fix: fix) {
                activeSession = state.session
                activeTrip = trip
                surface.beginGuidance(trip)
            }
            if state.navigation?.state == .arrived { finishArrival(session: state.session) }
            if activeTrip != nil {
                surface.updateGuidance(state.navigation, symbolName: model.companion.symbolName)
            }
        default:
            if preview != nil { surface.hidePreview(); preview = nil }
            if activeTrip != nil { surface.endGuidance(arrived: false); activeTrip = nil }
            if state.session == nil { arrivedSession = nil }
        }
        if let traffic, traffic != lastTraffic, activeTrip != nil {
            surface.showNavigationAlert(urgent: false) { [weak self] in
                guard let self, connected, activeTrip != nil, model.trafficDelay == traffic else { return nil }
                return "Traffic ahead. About \(traffic) minutes more."
            }
        }
        lastTraffic = traffic
        let error: String? = if case .failed(_, let message) = stage { message } else { nil }
        if let error, error != lastError {
            surface.showNavigationAlert(urgent: false) { [weak self] in
                guard let self, connected, case .failed(_, let current) = model.stage, current == error else { return nil }
                return "Route unavailable. Try again when stopped."
            }
        }
        lastError = error
    }

    private func routeLine() -> [Coordinate] {
        if let line = model.provider?.riddenLine?.line.points, model.isRiding { return line }
        guard let preview = model.preparedPreview, let option = model.selectedRouteID else { return [] }
        return model.provider?.routeLine(preview.handle, option: option) ?? []
    }

    private func currentFix() -> LocationSample? {
        let now = model.clock.now
        guard let fix = model.provider?.lastFix, fix.measuredAt <= now,
              fix.sample.horizontalAccuracy.isFinite,
              (0...FixRequirement.current.maxAccuracy).contains(fix.sample.horizontalAccuracy) else {
            clearFixTimer()
            return nil
        }
        let expiry = min(fix.expiresAt, fix.measuredAt + RideHealthEvaluator.maxMeasurementAge)
        guard now < expiry else { clearFixTimer(); return nil }
        if fixExpiresAt != expiry {
            clearFixTimer()
            fixExpiresAt = expiry
            fixTimer = model.carPlayTimers.schedule(after: expiry.duration(since: now)) { [weak self] in
                guard let self else { return }
                fixTimer = nil
                fixExpiresAt = nil
                refresh()
            }
        }
        return fix.sample
    }

    private func clearFixTimer() {
        fixTimer?.cancel()
        fixTimer = nil
        fixExpiresAt = nil
    }

    private func trip(to pending: AppModel.PendingDestination, line: [Coordinate], fix: LocationSample?) -> CarPlayTrip? {
        guard let origin = line.first ?? fix?.coordinate, !model.routeOptions.isEmpty else { return nil }
        var choices = model.routeOptions
        if let index = choices.firstIndex(where: { $0.id == model.selectedRouteID }), index != 0 {
            let selected = choices.remove(at: index)
            choices.insert(selected, at: 0)
        }
        return CarPlayTrip(origin: origin, destination: pending.coordinate, title: RideView.title(pending),
                           choices: Array(choices.prefix(3)))
    }

    private func receive(_ events: [CompanionFeed.Event]) {
        guard connected else { return }
        for event in events {
            switch event {
            case .sharpBend(let bend):
                surface.showNavigationAlert(urgent: true, currentText: currentAlert { state in
                    guard let current = state.bend, current.along.isFinite, bend.along.isFinite,
                          current.along.rounded() == bend.along.rounded(), current.isLeft == bend.isLeft,
                          current.isHairpin == bend.isHairpin else { return nil }
                    return Self.bendText(current)
                })
            case .groupSOS(let call):
                let connection = connectionID, session = model.companion.state.session
                surface.showGroupSOS { [weak self] in
                    guard let self, connected, ready, connectionID == connection else { return nil }
                    let state = model.companion.state
                    guard state.session == nil || state.session == session else { return nil }
                    let calls = state.session == nil ? model.group.companionCalls : state.calls
                    return calls.first { $0.id == call.id }?.text
                }
            case .weather(let hazard):
                surface.showNavigationAlert(urgent: false, currentText: currentAlert { state in
                    state.weather.contains(hazard) ? Self.weatherText(hazard) : nil
                })
            case .crash(let alert):
                guard let current = model.companion.state.crash, current.id == alert.id else { continue }
                updateCrash(current)
            case .arrival:
                if model.companion.state.navigation?.state == .arrived { finishArrival(session: model.companion.state.session) }
            case .stopped:
                if model.companion.state.session == nil, activeTrip != nil { surface.endGuidance(arrived: false); activeTrip = nil }
            case .newStep, .approach, .distanceMilestone: break
            }
        }
    }

    private func updateCrash(_ current: CompanionCrashAlert?) {
        var alert = current
        if let current, let incident = model.crashWatch.incident, incident.id == current.id, incident.phase == .emergency {
            alert = CompanionCrashAlert(id: current.id, text: "Possible crash. Check the phone when safe for emergency options.")
        }
        guard alert != lastCrash else { return }
        lastCrash = alert
        surface.updateCrashAlert(alert)
    }

    private func showExistingAlerts() {
        let state = model.companion.state
        var events: [CompanionFeed.Event] = []
        if let crash = state.crash { events.append(.crash(crash)) }
        let calls = state.session == nil ? model.group.companionCalls : state.calls
        events += calls.map { .groupSOS($0) }
        if let bend = state.bend { events.append(.sharpBend(bend)) }
        events += state.weather.map { .weather($0) }
        receive(events)
    }

    private func finishArrival(session: SessionID?) {
        guard let session, arrivedSession != session, activeTrip != nil else { return }
        arrivedSession = session
        surface.endGuidance(arrived: true)
        activeTrip = nil
    }

    private func currentAlert(_ text: @escaping (CompanionFeed.State) -> String?) -> () -> String? {
        let session = model.companion.state.session
        let generation = model.companion.state.generation
        let connection = connectionID
        return { [weak self] in
            guard let self, connected, ready, connectionID == connection else { return nil }
            let state = model.companion.state
            guard state.session == session, state.generation == generation else { return nil }
            return text(state)
        }
    }

    private static func bendText(_ bend: SharpBend) -> String {
        let name = bend.isHairpin ? "Hairpin" : "Sharp bend"
        return "\(name) \(bend.isLeft ? "left" : "right") in \(Format.distance(Double(bend.distanceMetres)))."
    }

    private static func weatherText(_ hazard: WeatherHazard) -> String {
        switch hazard {
        case .thunderstorm: "Thunderstorms on the route ahead."
        case .gusts: "Strong wind gusts on the route ahead."
        case .rain: "Rain on the route ahead."
        case .colder: "Much colder weather on the route ahead."
        }
    }
}
