import Foundation
import RideCore
@testable import ClusterNav

/// Replays a scripted ride through the production AppModel and the real
/// AppleNavigationProvider, with fake location and directions on virtual time.
/// Records safety-relevant effects as canonical text so runs can be compared.
@MainActor
final class AppReplayRunner {
    enum Event: Equatable {
        case confirm
        /// Sensor fix at metres east/north of the origin, measured `age` seconds ago.
        case fix(x: Double, y: Double, age: Double = 0, speed: Double? = nil)
        case routeOK
        /// A route from somewhere else than the origin: 500 m north, then left.
        case routeFrom(x: Double, y: Double)
        case routeFails
        /// The same route, found on the phone.
        case localRouteFrom(x: Double, y: Double)
        case start
        case reroute
        case automaticReroute
        case stop
        case advance(milliseconds: Int)
        /// Mobile data comes or goes, and with it the connection to the group.
        case signal(Bool)
        case joinGroup
        case say(GroupMessage.Note)
        /// Another rider's phone sends something.
        case friendSays(GroupMessage.Note)
    }

    let timers = ManualRideTimers(clock: ManualClock(wallNow: Date(timeIntervalSince1970: 1_800_000_000)))
    let location = FakeLocation()
    let directions = FakeDirections()
    let faster = FakeDirections()
    /// The phone's own routes, for a ride with offline maps.
    let local = FakeDirections()
    private let offlineMaps: Bool
    let connectivity = FakeConnectivity()
    let speech = FakeSpeech()
    let mine: FakeGroupTransport
    let friend: FakeGroupTransport
    /// What the other rider's phone received, opened with the group's key.
    private(set) var friendHeard: [GroupMessage] = []
    private let friendID = UUID()
    let provider: AppleNavigationProvider
    let model: AppModel
    let origin = Coordinate(latitude: 12.97, longitude: 77.59)!
    private(set) var log: [String] = []

    init(offlineMaps: Bool = false) {
        self.offlineMaps = offlineMaps
        let defaults = UserDefaults(suiteName: "AppReplay-\(UUID())")!
        let relay = FakeRelay()
        mine = FakeGroupTransport(relay: relay)
        friend = FakeGroupTransport(relay: relay)
        let client: DirectionsClient = offlineMaps
            ? FallbackDirectionsClient(online: directions, onDevice: local, mode: .onFailure, timers: timers, isOnline: { [connectivity] in connectivity.isOnline },
                                       canAnswer: { true }, covers: { _ in true })
            : directions
        provider = AppleNavigationProvider(clock: timers.clock, timers: timers, defaults: defaults,
                                           location: location, directions: client, legDirections: FakeDirections(),
                                           checkDirections: faster)
        model = AppModel(configuration: AppConfiguration(navigationProvider: .apple, googleAPIKey: nil,
                                                         liveNavigationAuthorized: false, provenStatusProfile: nil,
                                                         groupRelayHost: "relay.test"),
                         defaults: defaults, provider: provider,
                         dependencies: .virtual(timers, speech: speech, groupTransport: mine, connectivity: connectivity))
        // As the app sets it when the phone can find routes.
        if offlineMaps { provider.isOffline = { false } }
        model.locationAuthorization = { .authorizedWhenInUse }
        model.acceptTerms()
    }

    func run(_ events: [Event]) -> [String] {
        for event in events {
            apply(event)
            let extra = (model.estimate.map { " estimate=\($0.isNear ? "near" : "\($0.step.distanceMetres)m")" } ?? "")
                + (model.routeApproach.map { " back=\($0.compass)" } ?? "")
                + (model.group.isActive ? " group=\(model.group.connection)" : "")
                + (offlineMaps ? " local=\(local.queries.count)" : "")
            log.append("\(event): \(stageName) health=\(model.health.directionEligible ? "go" : "paused") "
                       + "intent=\(intentName) queries=\(directions.queries.count) gen=\(model.guidance?.generation.value ?? -1)\(extra)")
        }
        return log
    }

    private func apply(_ event: Event) {
        switch event {
        case .confirm:
            model.propose(FakeDirections.point(origin, x: -400, y: 500), label: "Office")
            model.confirmDestination(label: "Office", saveAsFavourite: false)
        case .fix(let x, let y, let age, let speed):
            location.deliver(FakeDirections.point(origin, x: x, y: y), age: age, speed: speed, clock: timers.clock)
        case .routeOK:
            directions.answer(.success([FakeDirections.route(from: origin)]))
        case .routeFrom(let x, let y):
            directions.answer(.success([FakeDirections.route(from: FakeDirections.point(origin, x: x, y: y))]))
        case .routeFails:
            directions.answer(.failure(.network))
        case .localRouteFrom(let x, let y):
            var route = FakeDirections.route(from: FakeDirections.point(origin, x: x, y: y))
            route.option.source = .onDevice
            local.answer(.success([route]))
        case .start:
            model.startNavigation()
        case .reroute:
            model.requestReroute(.manual)
        case .automaticReroute:
            provider.onRerouteNeeded?()
        case .stop:
            model.stopNavigation()
        case .advance(let ms):
            timers.advance(by: .milliseconds(ms))
        case .signal(let on):
            mine.reachable = on
            if !on {
                mine.drop()
                mine.onClose?(nil)
            }
            connectivity.set(on)
        case .joinGroup:
            model.group.name = "Asha"
            model.startGroup()
            guard let invite = model.group.membership?.invite, let room = mine.room else { return }
            friend.onText = { [weak self] frame in
                guard let self, let heard = GroupMessage.open(frame: frame, invite: invite, now: timers.clock.wallNow) else { return }
                friendHeard.append(heard.message)
            }
            friend.connect(to: room)
        case .say(let note):
            model.group.say(note)
        case .friendSays(let note):
            guard let invite = model.group.membership?.invite else { return }
            let sent = Int64(timers.clock.wallNow.timeIntervalSince1970 * 1_000)
            let message = GroupMessage(rider: friendID, sent: sent, name: "Ravi", note: .init(kind: note))
            if let sealed = try? message.sealed(for: invite) { friend.send(sealed) }
        }
    }

    private var stageName: String {
        switch model.stage {
        case .choosing: "choosing"
        case .confirming: "confirming"
        case .requesting: "requesting"
        case .preview: "preview"
        case .navigating: "navigating"
        case .freeRide: "freeRide"
        case .atStop: "atStop"
        case .failed: "failed"
        }
    }

    private var intentName: String {
        switch model.intent {
        case .guidance(let fields, _): "icon\(fields.icon)/\(fields.stepMetres)m"
        case .display(let display): display.name
        case .clear(let reason): "clear(\(reason))"
        }
    }
}
