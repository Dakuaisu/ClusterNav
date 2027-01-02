import Foundation
import Observation
import RideCore

struct RoadWarning: Equatable {
    let id: Int64
    let kind: HazardKind
    let text: String
    let token: UUID
}

@MainActor
@Observable
final class RoadAlerts {
    typealias Query = @Sendable (Coordinate, HazardBounds) async throws -> [HazardRecord]

    private static let breakersKey = "roadAlertBreakers"
    private static let camerasKey = "roadAlertCameras"
    private static let queryDistance = 2_000.0
    private static let refreshDistance = 1_000.0
    private static let speechGap: Duration = .seconds(8)

    var speedBreakers: Bool {
        didSet { defaults.set(speedBreakers, forKey: Self.breakersKey); clearDisabledWarning() }
    }
    var speedCameras: Bool {
        didSet { defaults.set(speedCameras, forKey: Self.camerasKey); clearDisabledWarning() }
    }
    private(set) var current: RoadWarning?
    private(set) var hapticCount = 0

    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let clock: RideClock
    @ObservationIgnored private let timers: RideTimers
    @ObservationIgnored private let voice: VoiceGuide
    @ObservationIgnored private let now: () -> ContinuousClock.Instant
    @ObservationIgnored private let query: Query
    @ObservationIgnored private var planner = RoadAlertPlanner<Int64>(leastLead: 150)
    @ObservationIgnored private var candidates: [HazardRecord] = []
    @ObservationIgnored private var pending: [HazardRecord] = []
    @ObservationIgnored private var currentRecords: [HazardRecord] = []
    @ObservationIgnored private var centre: Coordinate?
    @ObservationIgnored private var retryAfter: MonotonicInstant?
    @ObservationIgnored private var latest: (sample: LocationSample, route: (line: RouteLine, along: Double)?)?
    @ObservationIgnored private var loading: Task<Void, Never>?
    @ObservationIgnored private var generation = 0
    @ObservationIgnored private var expiry: TimerToken?
    @ObservationIgnored private var lastSpoken: MonotonicInstant?

    init(store: HazardPackStore, defaults: UserDefaults, clock: RideClock, timers: RideTimers, voice: VoiceGuide,
         now: @escaping () -> ContinuousClock.Instant, query: Query?) {
        self.defaults = defaults
        self.clock = clock
        self.timers = timers
        self.voice = voice
        self.now = now
        self.query = query ?? { point, bounds in try await store.hazards(near: point, in: bounds) }
        speedBreakers = defaults.object(forKey: Self.breakersKey) as? Bool ?? true
        speedCameras = defaults.object(forKey: Self.camerasKey) as? Bool ?? false
    }

    func moved(to sample: LocationSample, route: (line: RouteLine, along: Double)?) {
        guard isCurrent(sample) else { latest = nil; dismiss(); return }
        latest = (sample, route)
        let braking = (sample.speed ?? 0) < 3
        if current != nil && !braking && !currentRecords.contains(where: { record in
            candidates.contains { $0.id == record.id } && isAhead(record, from: sample, route: route)
        }) {
            dismiss()
        }
        evaluate(sample, route: route)
        guard loading == nil, retryAfter.map({ clock.now >= $0 }) ?? true,
              centre.map({ $0.distance(to: sample.coordinate) >= Self.refreshDistance }) ?? true else { return }
        load(around: sample.coordinate)
    }

    func invalidate() {
        generation += 1
        loading?.cancel()
        loading = nil
        centre = nil
        retryAfter = nil
        candidates = []
        pending = []
        planner = RoadAlertPlanner<Int64>(leastLead: 150)
        dismiss()
        if let latest { moved(to: latest.sample, route: latest.route) }
    }

    func stop() {
        generation += 1
        loading?.cancel()
        loading = nil
        centre = nil
        retryAfter = nil
        candidates = []
        pending = []
        latest = nil
        planner = RoadAlertPlanner<Int64>(leastLead: 150)
        dismiss()
    }

    func settle() async {
        while let loading { await loading.value }
    }

    private func load(around point: Coordinate) {
        guard let bounds = Self.box(around: point) else { return }
        generation += 1
        let request = generation, query = query
        loading = Task { @MainActor [weak self] in
            let result = try? await query(point, bounds)
            guard let self, !Task.isCancelled, generation == request else { return }
            loading = nil
            guard let result else {
                retryAfter = clock.now + .seconds(5)
                return
            }
            retryAfter = nil
            centre = point
            candidates = result
            if let latest { moved(to: latest.sample, route: latest.route) }
        }
    }

    private func evaluate(_ sample: LocationSample, route: (line: RouteLine, along: Double)?) {
        var sample = sample
        sample.course = sample.travelCourse
        let enabled = candidates.filter { allows($0.kind) }
        let options = enabled.map { RoadAlertPlanner<Int64>.Candidate(id: $0.id, at: $0.at, bearing: $0.bearing, oneway: $0.oneway) }
        for alert in planner.check(options, from: sample, route: route) {
            if let record = enabled.first(where: { $0.id == alert.id }), !pending.contains(where: { $0.id == record.id }) {
                pending.append(record)
            }
        }
        let canJudgeDirection = (sample.speed ?? 0) >= 3 && sample.travelCourse != nil
        pending.removeAll { sample.coordinate.distance(to: $0.at) > 1_000 || (canJudgeDirection && !isAhead($0, from: sample, route: route)) }
        guard current == nil else { return }
        var check = RoadAlertPlanner<Int64>(leastLead: 150)
        let waiting = pending.filter { allows($0.kind) }.map { RoadAlertPlanner<Int64>.Candidate(id: $0.id, at: $0.at, bearing: $0.bearing, oneway: $0.oneway) }
        let found = check.check(waiting, from: sample, route: route).sorted { $0.metres < $1.metres }
        guard let first = found.first, let record = pending.first(where: { $0.id == first.id }) else { return }
        let breakerIDs = Set(found.prefix { alert in
            pending.contains { $0.id == alert.id && ($0.kind == .bump || $0.kind == .hump) }
        }.map(\.id))
        let breakers = breakerIDs.count
        let grouped = record.kind == .bump || record.kind == .hump
        let selected = grouped ? pending.filter { breakerIDs.contains($0.id) } : [record]
        let selectedIDs = Set(selected.map(\.id))
        let distance = found.filter { selectedIDs.contains($0.id) }.map(\.metres).max() ?? first.metres
        if grouped {
            pending.removeAll { breakerIDs.contains($0.id) }
        } else {
            pending.removeAll { $0.id == record.id }
        }
        let line = Self.line(for: record.kind, metres: first.metres, plural: breakers > 1)
        let token = UUID(), lifetime = Duration.seconds(min(10, max(2, Double(distance) / max(sample.speed ?? 3, 3))))
        currentRecords = selected
        current = RoadWarning(id: record.id, kind: record.kind, text: line.english, token: token)
        hapticCount += 1
        expiry?.cancel()
        expiry = timers.schedule(after: lifetime) { [weak self] in
            guard let self, current?.token == token else { return }
            dismiss()
            if let latest, isCurrent(latest.sample) { evaluate(latest.sample, route: latest.route) }
        }
        guard maySpeak else { return }
        voice.announce(line, validUntil: now().advanced(by: lifetime), whileRelevant: { [weak self] in
            guard let self, current?.token == token, allows(record.kind), let latest else { return false }
            return isCurrent(latest.sample)
                && currentRecords.contains(where: { isAhead($0, from: latest.sample, route: latest.route) }) && maySpeak
        }, didStart: { [weak self] in
            guard let self else { return }
            lastSpoken = clock.now
        })
    }

    private var maySpeak: Bool { lastSpoken.map { clock.now.duration(since: $0) >= Self.speechGap } ?? true }

    private func isCurrent(_ sample: LocationSample) -> Bool {
        let age = clock.wallNow.timeIntervalSince(sample.timestamp)
        return sample.horizontalAccuracy.isFinite && (0...50).contains(sample.horizontalAccuracy)
            && age >= 0 && age < LocationAdmission.maxAge.seconds
    }

    private func allows(_ kind: HazardKind) -> Bool { kind == .speedCamera ? speedCameras : speedBreakers }

    /// The great-circle direction stays meaningful when the road crosses the date line.
    private func isAhead(_ record: HazardRecord, from sample: LocationSample,
                         route: (line: RouteLine, along: Double)?) -> Bool {
        guard let speed = sample.speed, speed >= 3, let course = sample.travelCourse else { return false }
        if let route, let along = route.line.along(record.at, near: route.along, within: 40) { return along > route.along }
        let distance = sample.coordinate.distance(to: record.at)
        let latitude = sample.coordinate.latitude * .pi / 180, targetLatitude = record.at.latitude * .pi / 180
        let longitudeDelta = (record.at.longitude - sample.coordinate.longitude) * .pi / 180
        let east = sin(longitudeDelta) * cos(targetLatitude)
        let north = cos(latitude) * sin(targetLatitude) - sin(latitude) * cos(targetLatitude) * cos(longitudeDelta)
        let heading = course * .pi / 180
        return distance > 1 && east * sin(heading) + north * cos(heading) > 0
    }

    private func clearDisabledWarning() {
        if let current, !allows(current.kind) { dismiss() }
    }

    private func dismiss() {
        expiry?.cancel()
        expiry = nil
        current = nil
        currentRecords = []
    }

    private static func line(for kind: HazardKind, metres: Int, plural: Bool) -> SpokenLine {
        switch kind {
        case .speedCamera:
            SpokenLine("Speed camera in \(VoicePromptPlanner.spoken(metres)).",
                       "Radar de velocidad en \(VoicePromptPlanner.spoken(metres, in: .spanish)).")
        case .bump, .hump:
            plural ? SpokenLine("Speed bumps ahead.", "Reductores de velocidad adelante.")
                : SpokenLine("Speed bump ahead.", "Reductor de velocidad adelante.")
        case .rumbleStrip:
            SpokenLine("Rumble strips ahead.", "Bandas sonoras adelante.")
        }
    }

    private static func box(around point: Coordinate) -> HazardBounds? {
        let latitude = queryDistance / 111_200
        let longitude = min(180, latitude / max(abs(cos(point.latitude * .pi / 180)), 0.000_001))
        let south = max(-90, point.latitude - latitude), north = min(90, point.latitude + latitude)
        if longitude >= 180 { return HazardBounds(south: south, west: -180, north: north, east: 180) }
        let west = point.longitude - longitude, east = point.longitude + longitude
        return HazardBounds(south: south, west: west < -180 ? west + 360 : west,
                            north: north, east: east > 180 ? east - 360 : east)
    }
}
