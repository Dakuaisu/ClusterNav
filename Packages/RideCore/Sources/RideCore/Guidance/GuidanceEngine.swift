import Foundation

/// One step of a provider route. Apple MapKit's instruction describes the maneuver
/// at the END of the step's line (the line is the approach to it): verified on real
/// Bengaluru routes 2026-11-12, where every turn angle matched the text this way.
public struct PlannedStep: Sendable, Equatable, Codable {
    public var points: [Coordinate]
    public var instructions: String
    /// Already known from the route's source, so there is nothing to classify.
    /// A roundabout's step ends where the route leaves the ring; which of the two roundabouts it is doesn't matter,
    /// because traffic goes round as it does where the rider is.
    public var maneuver: Maneuver?
    /// The road after the maneuver, and the exit to take. Only beside a known `maneuver`; otherwise the text has them.
    public var road: String?
    public var roundaboutExit: Int?

    public init(points: [Coordinate], instructions: String, maneuver: Maneuver? = nil, road: String? = nil, roundaboutExit: Int? = nil) {
        self.points = points
        self.instructions = instructions
        self.maneuver = maneuver
        self.road = road
        self.roundaboutExit = roundaboutExit
    }

    /// Where another stretch follows what was the end, what was to happen there no longer does.
    public mutating func forgetManeuver() {
        (instructions, maneuver, road, roundaboutExit) = ("", nil, nil, nil)
    }
}

public struct PlannedRoute: Sendable, Equatable, Codable {
    public var steps: [PlannedStep]
    public var expectedTravelSeconds: Double

    public init(steps: [PlannedStep], expectedTravelSeconds: Double) {
        self.steps = steps
        self.expectedTravelSeconds = expectedTravelSeconds
    }
}

public struct LocationFix: Sendable, Equatable {
    public var coordinate: Coordinate
    /// Metres; negative means invalid (Core Location convention).
    public var horizontalAccuracy: Double
    public var observedAt: MonotonicInstant
    /// Which way the rider is going, clockwise from north; nil when too slow to say.
    public var course: Double?
    /// Metres per second, which is known at walking pace too; nil when it wasn't measured.
    public var speed: Double?

    public init(coordinate: Coordinate, horizontalAccuracy: Double, observedAt: MonotonicInstant, course: Double? = nil,
                speed: Double? = nil) {
        self.coordinate = coordinate
        self.horizontalAccuracy = horizontalAccuracy
        self.observedAt = observedAt
        self.course = course
        self.speed = speed
    }
}

public struct GuidanceEngineConfiguration: Sendable, Equatable {
    public var drivingSide: DrivingSide
    /// Fixes with worse accuracy count as no location.
    public var maxAccuracyMetres: Double
    public var offRouteMetres: Double
    public var offRouteFixes: Int
    public var rerouteInterval: Duration
    public var arrivalMetres: Double
    /// Snapping window around the current progress; stops a fix jumping to a
    /// parallel or overlapping part of the route.
    public var searchBehindMetres: Double
    public var searchAheadMetres: Double
    /// The forward window also grows by this speed times the time since the last
    /// on-route fix, so a GPS gap (tunnel) does not look like leaving the route.
    public var maxSpeedMetresPerSecond: Double

    public init(
        drivingSide: DrivingSide = .left,
        maxAccuracyMetres: Double = 50,
        offRouteMetres: Double = 40,
        offRouteFixes: Int = 3,
        rerouteInterval: Duration = .seconds(15),
        arrivalMetres: Double = 25,
        searchBehindMetres: Double = 50,
        searchAheadMetres: Double = 400,
        maxSpeedMetresPerSecond: Double = 40
    ) {
        self.drivingSide = drivingSide
        self.maxAccuracyMetres = maxAccuracyMetres
        self.offRouteMetres = offRouteMetres
        self.offRouteFixes = offRouteFixes
        self.rerouteInterval = rerouteInterval
        self.arrivalMetres = arrivalMetres
        self.searchBehindMetres = searchBehindMetres
        self.searchAheadMetres = searchAheadMetres
        self.maxSpeedMetresPerSecond = maxSpeedMetresPerSecond
    }
}

public struct GuidanceUpdate: Sendable, Equatable {
    public var snapshot: NavigationSnapshot
    /// The rider has left the route; the owner should request a new route (already throttled).
    public var requestReroute: Bool
}

/// Turn-by-turn guidance over a static provider route: snaps fixes to the route,
/// tracks progress, picks the next maneuver, detects leaving the route and arrival,
/// and estimates time remaining. Pure logic driven by injected fixes and times.
public final class GuidanceEngine {
    struct PlannedManeuver: Equatable {
        /// Where the maneuver is complete (for a roundabout: where you leave the ring).
        var along: Double
        var maneuver: Maneuver
        var roundaboutDirection: RoundaboutDirection?
        var road: String?
        /// Where the countdown ends (for a roundabout: where you enter the ring).
        var countdownAlong: Double
        var exitNumber: Int?
        var roundaboutAngleDegrees: Double?

        init(along: Double, maneuver: Maneuver, roundaboutDirection: RoundaboutDirection? = nil, road: String? = nil,
             countdownAlong: Double? = nil, exitNumber: Int? = nil, roundaboutAngleDegrees: Double? = nil) {
            self.along = along
            self.maneuver = maneuver
            self.roundaboutDirection = roundaboutDirection
            self.road = road
            self.countdownAlong = countdownAlong ?? along
            self.exitNumber = exitNumber
            self.roundaboutAngleDegrees = roundaboutAngleDegrees
        }

        static func == (lhs: Self, rhs: Self) -> Bool {
            lhs.along == rhs.along
                && lhs.maneuver == rhs.maneuver
                && lhs.roundaboutDirection == rhs.roundaboutDirection
                && lhs.road == rhs.road
                && lhs.countdownAlong == rhs.countdownAlong
                && lhs.exitNumber == rhs.exitNumber
        }
    }

    public let session: SessionID
    public let generation: RouteGeneration
    public let totalMetres: Double
    private(set) var maneuvers: [PlannedManeuver] = []

    private let steps: [PlannedStep]
    /// Where each step ends.
    private let ends: [Double]
    private let polyline: RoutePolyline
    private let closesAtStart: Bool
    private var expectedTravelSeconds: Double
    private var configuration: GuidanceEngineConfiguration
    private(set) lazy var bends = classifiedBends()

    private func classifiedBends() -> [RoadBend] {
        RoadBend.all(on: polyline, junctions: maneuvers.map { min($0.countdownAlong, $0.along)...$0.along })
    }
    public private(set) var progressMetres = 0.0
    private var offRouteCount = 0
    private var rerouting = false
    private var arrived = false
    private var lastRerouteRequest: MonotonicInstant?
    private var lastOnRoute: MonotonicInstant?
    private var lastSnapshot: NavigationSnapshot?
    /// How much further the rider has ridden lately than the progress shows.
    private var missingMetres = 0.0
    private var lastFixAt: MonotonicInstant?

    public init?(route: PlannedRoute, session: SessionID, generation: RouteGeneration,
                 configuration: GuidanceEngineConfiguration = GuidanceEngineConfiguration()) {
        var points: [Coordinate] = []
        var stepStarts: [Int] = []
        steps = route.steps.filter { !$0.points.isEmpty }
        for step in steps {
            let skipJoint = points.last != nil && step.points.first == points.last
            stepStarts.append(skipJoint ? points.count - 1 : points.count)
            points.append(contentsOf: skipJoint ? Array(step.points.dropFirst()) : step.points)
        }
        guard let polyline = RoutePolyline(points), route.expectedTravelSeconds.isFinite,
              route.expectedTravelSeconds >= 0 else { return nil }
        self.polyline = polyline
        closesAtStart = points.first == points.last
        self.session = session
        self.generation = generation
        self.configuration = configuration
        totalMetres = polyline.length
        expectedTravelSeconds = route.expectedTravelSeconds

        ends = stepStarts.dropFirst().map { polyline.alongs[$0] } + [polyline.length]
        maneuvers = classified()
    }

    /// Also while riding: the turns stay where they are and only go the other way round.
    public func setDrivingSide(_ side: DrivingSide) {
        guard side != configuration.drivingSide else { return }
        configuration.drivingSide = side
        maneuvers = classified()
        bends = classifiedBends()
    }

    private func classified() -> [PlannedManeuver] {
        var maneuvers: [PlannedManeuver] = []
        for index in steps.indices {
            let instructions = steps[index].instructions
            let along = ends[index]
            guard along > 0 || !instructions.isEmpty else { continue }
            let next = index + 1 < ends.count ? ends[index + 1] : polyline.length
            if let known = steps[index].maneuver {
                maneuvers.append(planned(known, steps[index], along: along, stepAfter: next - along, floor: maneuvers.last?.along ?? 0))
                continue
            }
            let cues = ManeuverClassifier.cues(instructions)
            // Apple's roundabout step ends where the route leaves the ring; the ring is
            // the end of this step. Measure from the road in to the road out.
            let ring = Self.roundabout(polyline, exit: along, floor: maneuvers.last?.along ?? 0,
                                       stepAfter: next - along, drivingSide: configuration.drivingSide)
            // Wording the classifier can't read (another phone language) says nothing
            // about a roundabout, so a ring in the line itself has to be recognised:
            // otherwise every exit would be announced as the plain turn off the ring.
            let unreadable = cues.kind == nil && cues.side == nil
            let ringInLine = unreadable && (ring.map { $0.entry <= along - 10 } ?? false)
                && Self.leavesAgainstCirculation(polyline, exit: along, stepAfter: next - along,
                                                 drivingSide: configuration.drivingSide)
            if cues.kind == .roundabout || ringInLine {
                let (maneuver, direction) = ManeuverClassifier.roundabout(cues, angle: ring?.angle,
                                                                          drivingSide: configuration.drivingSide)
                maneuvers.append(PlannedManeuver(along: along, maneuver: maneuver, roundaboutDirection: direction,
                                                 road: Self.road(instructions), countdownAlong: ring?.entry,
                                                 exitNumber: cues.exit, roundaboutAngleDegrees: ring?.angle))
                continue
            }
            let geometry = Self.geometry(polyline, at: along, stepLength: next - along, roundabout: false)
            let (maneuver, direction) = ManeuverClassifier.classify(cues, geometry,
                                                                     drivingSide: configuration.drivingSide)
            // With no road past the destination, unreadable arrival text has no
            // geometry to classify. Let the arrival below own that position.
            if maneuver == .unsupported, along >= polyline.length { continue }
            maneuvers.append(PlannedManeuver(along: along, maneuver: maneuver, roundaboutDirection: direction,
                                             road: Self.road(instructions)))
        }
        if maneuvers.last?.maneuver != .arrival {
            maneuvers.append(PlannedManeuver(along: polyline.length, maneuver: .arrival))
        }
        return maneuvers
    }

    /// What the source knows is taken as it is. Only a roundabout's direction and where its ring begins come from the line.
    private func planned(_ known: Maneuver, _ step: PlannedStep, along: Double, stepAfter: Double, floor: Double) -> PlannedManeuver {
        guard known == .roundaboutClockwise || known == .roundaboutCounterClockwise else {
            return PlannedManeuver(along: along, maneuver: known, road: step.road)
        }
        let side = configuration.drivingSide
        let ring = Self.roundabout(polyline, exit: along, floor: floor, stepAfter: stepAfter, drivingSide: side)
        let (maneuver, direction) = ManeuverClassifier.roundabout(ManeuverClassifier.Cues(), angle: ring?.angle, drivingSide: side)
        return PlannedManeuver(along: along, maneuver: maneuver, roundaboutDirection: direction, road: step.road, countdownAlong: ring?.entry,
                               exitNumber: step.roundaboutExit, roundaboutAngleDegrees: ring?.angle)
    }

    /// The last fix on the route, unless the rider has since been seen off it or has arrived.
    var onRouteSince: MonotonicInstant? { arrived || rerouting || offRouteCount > 0 ? nil : lastOnRoute }

    /// The rest of the route, from `along`, is now known to take this long.
    public func setSecondsLeft(_ seconds: Double, from along: Double) {
        guard seconds.isFinite, seconds >= 0, along >= 0, totalMetres - along > 1 else { return }
        expectedTravelSeconds = seconds * totalMetres / (totalMetres - along)
    }

    /// For a route found after leaving another. One out of reach of `place`, where the rider was, leaves them off
    /// the route, and the next request waits for its turn after the one at `askedAt` that led to this one.
    public func takeOver(from old: GuidanceEngine, at place: Coordinate, askedAt: MonotonicInstant? = nil) {
        let near = polyline.project(place, within: 0, configuration.searchAheadMetres)
        guard near.map({ $0.offset > configuration.offRouteMetres }) ?? true else { return }
        rerouting = old.rerouting
        offRouteCount = old.offRouteCount
        lastRerouteRequest = askedAt ?? old.lastRerouteRequest
    }

    public func update(_ fix: LocationFix) -> GuidanceUpdate {
        var update = evaluate(fix)
        if update.snapshot.measurementAt == nil { update.snapshot.measurementAt = fix.observedAt }
        lastSnapshot = update.snapshot
        return update
    }

    /// The last result, re-stamped. For a rider standing still while Core Location is
    /// quiet: it is not a new measurement, so it never counts towards leaving the route.
    public func refresh(at instant: MonotonicInstant) -> NavigationSnapshot? {
        guard var snapshot = lastSnapshot else { return nil }
        snapshot.observedAt = instant
        lastSnapshot = snapshot
        return snapshot
    }

    private func evaluate(_ fix: LocationFix) -> GuidanceUpdate {
        if arrived { return GuidanceUpdate(snapshot: snapshot(.arrived, at: fix.observedAt), requestReroute: false) }
        guard fix.horizontalAccuracy >= 0, fix.horizontalAccuracy <= configuration.maxAccuracyMetres else {
            return GuidanceUpdate(snapshot: snapshot(.noLocation, at: fix.observedAt), requestReroute: false)
        }

        let tolerance = configuration.offRouteMetres + min(fix.horizontalAccuracy, 25)
        let gapSeconds = lastOnRoute.map { fix.observedAt.duration(since: $0).seconds } ?? 0
        let ridden = fix.speed.map { $0 * min(max(lastFixAt.map { fix.observedAt.duration(since: $0).seconds } ?? 0, 0), 5) } ?? 0
        lastFixAt = fix.observedAt
        let projected = snap(fix, tolerance: tolerance,
                             reach: max(gapSeconds, 0) * configuration.maxSpeedMetresPerSecond, missing: missingMetres + ridden)
        guard let projected, projected.offset <= tolerance else {
            offRouteCount += 1
            guard offRouteCount >= configuration.offRouteFixes else {
                // One stray fix is no reason to stop, but the turn still rests on the last fix that
                // fitted. After a tunnel that one is old, and so is this distance.
                var held = guidance(at: fix.observedAt)
                held.measurementAt = lastOnRoute
                // Nobody has been on the route yet, so its first turn isn't theirs either.
                if lastOnRoute == nil { (held.step, held.followingStep) = (nil, nil) }
                return GuidanceUpdate(snapshot: held, requestReroute: false)
            }
            rerouting = true
            let due = lastRerouteRequest.map { fix.observedAt.duration(since: $0) >= configuration.rerouteInterval } ?? true
            if due { lastRerouteRequest = fix.observedAt }
            return GuidanceUpdate(snapshot: snapshot(.rerouting, at: fix.observedAt), requestReroute: due)
        }

        // The new route fits, so leaving it is not a repetition.
        if lastOnRoute == nil { lastRerouteRequest = nil }
        offRouteCount = 0
        rerouting = false
        lastOnRoute = fix.observedAt
        let advanced = max(projected.along - progressMetres, 0)
        progressMetres += advanced
        // Forgotten little by little, because a map's line is always a bit shorter than the road.
        missingMetres = max(missingMetres * exp(-ridden / Self.forgetMetres) + ridden - advanced, 0)
        let arrivalWindow = closesAtStart ? min(configuration.arrivalMetres, totalMetres * 0.1) : configuration.arrivalMetres
        if totalMetres - progressMetres <= arrivalWindow {
            arrived = true
            return GuidanceUpdate(snapshot: snapshot(.arrived, at: fix.observedAt), requestReroute: false)
        }
        return GuidanceUpdate(snapshot: guidance(at: fix.observedAt), requestReroute: false)
    }

    /// The first fit ahead, so a way back beside the route (a U-turn) can't win by being a few
    /// metres nearer. Where that hangs before a bend the rider has already gone round, their
    /// direction shows it, or a point within `reach` nearer by more than the fix's accuracy.
    /// If nothing fits ahead, the nearest point in the window.
    private func snap(_ fix: LocationFix, tolerance: Double, reach: Double, missing: Double) -> (along: Double, offset: Double)? {
        /// On a ghat road the stretch below may be nearer, but it runs the other way.
        func nearest(_ lower: Double, _ upper: Double) -> (along: Double, offset: Double)? {
            if let course = fix.course, let onward = polyline.project(fix.coordinate, within: lower, upper, course: course),
               onward.offset <= tolerance {
                return onward
            }
            return polyline.project(fix.coordinate, within: lower, upper)
        }
        let ahead = progressMetres + configuration.searchAheadMetres + reach
        if var fit = polyline.projectForward(fix.coordinate, from: progressMetres, ahead) {
            if let course = fix.course, polyline.runs(against: course, at: fit.along),
               let round = polyline.project(fix.coordinate, within: progressMetres, progressMetres + Self.hairpinMetres, course: course),
               round.offset <= fix.horizontalAccuracy + 10 {
                return round
            }
            // Too slow for a direction, but the distance ridden shows that the bend is behind.
            if fix.course == nil, missing >= Self.missingMetresToAct,
               let onward = polyline.project(fix.coordinate, within: progressMetres + missing * 0.6, progressMetres + missing * 1.4 + 10),
               onward.offset <= fix.horizontalAccuracy + 5, onward.offset < fit.offset {
                return onward
            }
            let drifting = fix.course != nil && fit.offset > fix.horizontalAccuracy + 5
            if fit.along - progressMetres < 0.01 || drifting {
                // While the start still fits, a gap alone is not evidence of completing a loop.
                let nearStart = closesAtStart && progressMetres < configuration.searchAheadMetres && fit.offset <= tolerance
                let window = nearStart || fit.along - progressMetres >= 0.01 ? min(reach, configuration.searchAheadMetres) : reach
                if let reached = nearest(progressMetres, progressMetres + window), reached.offset + fix.horizontalAccuracy < fit.offset {
                    fit = reached
                }
            }
            if fit.offset <= tolerance { return fit }
        }
        return nearest(progressMetres - configuration.searchBehindMetres, ahead)
    }

    /// Far enough to be clear of the bend, but not to reach the one after it.
    private static let hairpinMetres = 100.0
    private static let missingMetresToAct = 25.0
    private static let forgetMetres = 150.0

    private func guidance(at instant: MonotonicInstant) -> NavigationSnapshot {
        if rerouting { return snapshot(.rerouting, at: instant) }
        let index = maneuvers.firstIndex {
            $0.countdownAlong < $0.along
                ? $0.along >= progressMetres - 0.5
                : $0.along > progressMetres + 1
        } ?? maneuvers.count - 1
        let next = maneuvers[index]
        let remaining = max(totalMetres - progressMetres, 0)
        var s = snapshot(.active, at: instant)
        // The entry is estimated in 5 m pieces. Keep zero around that estimate,
        // then count the remaining ring; a skipped entry needs no intermediate fix.
        let entryGap = next.countdownAlong - progressMetres
        let hasDistinctEntry = next.countdownAlong < next.along
        let distance: Double
        let phase: String?
        if hasDistinctEntry && entryGap < -5 {
            distance = next.along - progressMetres
            phase = "exit"
        } else {
            distance = hasDistinctEntry && entryGap <= 5 ? 0 : entryGap
            phase = hasDistinctEntry ? "entry" : nil
        }
        var step = GuidanceStep(maneuver: next.maneuver, roundaboutExit: next.exitNumber,
                                roundaboutDirection: next.roundaboutDirection,
                                distanceMetres: Int(max(distance, 0).rounded()),
                                roadText: next.road, sequence: index)
        step.roundaboutAngleDegrees = next.roundaboutAngleDegrees
        step.roundaboutPhase = phase
        s.step = step
        s.followingStep = following(index)
        s.remainingMetres = Int(remaining.rounded())
        s.remainingSeconds = totalMetres > 0 ? Int((expectedTravelSeconds * remaining / totalMetres).rounded()) : 0
        return s
    }

    static let chainedMetres = 150.0

    private func following(_ index: Int) -> GuidanceStep? {
        let current = maneuvers[index]
        guard current.maneuver != .arrival,
              let after = maneuvers[(index + 1)...].firstIndex(where: { $0.maneuver != .straight }) else { return nil }
        let next = maneuvers[after]
        let gap = next.countdownAlong - current.along
        guard next.maneuver != .unsupported, gap <= Self.chainedMetres else { return nil }
        return GuidanceStep(maneuver: next.maneuver, roundaboutExit: next.exitNumber,
                            roundaboutDirection: next.roundaboutDirection, distanceMetres: Int(max(gap, 0).rounded()),
                            roadText: next.road, sequence: after)
    }

    private func snapshot(_ state: NavigationState, at instant: MonotonicInstant) -> NavigationSnapshot {
        NavigationSnapshot(session: session, generation: generation, observedAt: instant, state: state)
    }

    static let nearMetres = 30.0
    static let farMetres = 80.0
    static let roundaboutFarMetres = 150.0

    static func geometry(_ line: RoutePolyline, at along: Double, stepLength: Double,
                         roundabout: Bool) -> ManeuverClassifier.Geometry {
        guard let incoming = line.bearing(from: along - nearMetres, to: along) else {
            return ManeuverClassifier.Geometry(near: nil, far: nil)
        }
        let near = line.bearing(from: along, to: along + min(nearMetres, stepLength))
            .map { RoutePolyline.turn(from: incoming, to: $0) }
        let reach = min(roundabout ? roundaboutFarMetres : farMetres, stepLength)
        let far = reach > nearMetres
            ? line.bearing(from: along, to: along + reach).map { RoutePolyline.turn(from: incoming, to: $0) }
            : nil
        return ManeuverClassifier.Geometry(near: near, far: far)
    }

    /// The ring of a roundabout whose exit is at `exit`, and the exit angle.
    ///
    /// Walking back from the exit in 5 m pieces, the ring is the stretch that keeps
    /// turning the way traffic circulates (right for clockwise, left-hand traffic); it
    /// ends at a turn the other way (the entry flare) or 25 m without turning. The
    /// angle is the total heading change from the road in (30 m ending 15 m before the
    /// entry) through the ring to the road out (from 5 m after the exit), summed in
    /// small steps so a U-turn and sharp turns can't be confused. With no ring in the
    /// line it is the plain angle between the road before and after the exit.
    static func roundabout(_ line: RoutePolyline, exit: Double, floor: Double, stepAfter: Double,
                           drivingSide: DrivingSide) -> (entry: Double, angle: Double)? {
        let piece = 5.0
        let circulation = drivingSide == .left ? 1.0 : -1.0
        let outEnd = exit + min(35, max(stepAfter, 0))
        guard let out = line.bearing(from: max(exit, min(exit + 5, outEnd - 5)), to: outEnd) else { return nil }
        var ring: [Double] = []
        var curved = 0.0, straight = 0.0, firstRingPiece = 0
        while ring.count < 100, exit - Double(ring.count + 1) * piece >= floor {
            let k = Double(ring.count)
            guard let bearing = line.bearing(from: exit - (k + 1) * piece, to: exit - k * piece) else { break }
            if let later = ring.last {
                let forward = circulation * RoutePolyline.turn(from: bearing, to: later)
                if forward < -8, curved >= 10 { break }
                if forward > 2 {
                    curved += forward
                    straight = 0
                    firstRingPiece = ring.count
                } else {
                    straight += piece
                }
                if curved >= 20, straight >= 25 { break }
            }
            ring.append(bearing)
        }
        guard curved >= 20 else {
            guard let before = line.bearing(from: max(exit - 40, 0), to: max(exit - 5, 1)) ?? line.bearing(from: 0, to: exit) else { return nil }
            return (exit, RoutePolyline.turn(from: before, to: out))
        }
        let entry = exit - Double(firstRingPiece + 1) * piece
        let approachEnd = entry >= 20 ? entry - 15 : entry
        // A route can begin on the ring; the rider then turns from where they are heading on it.
        let approach = line.bearing(from: max(approachEnd - 30, 0), to: approachEnd) ?? ring[firstRingPiece]
        let path = [approach] + ring[0...firstRingPiece].reversed() + [out]
        let angle = zip(path, path.dropFirst()).reduce(0.0) { $0 + RoutePolyline.turn(from: $1.0, to: $1.1) }
        return (entry, angle)
    }

    /// Whether the route turns off against the direction of circulation at `exit`, as
    /// it does when leaving a ring. A rounded corner keeps turning the same way.
    static func leavesAgainstCirculation(_ line: RoutePolyline, exit: Double, stepAfter: Double,
                                         drivingSide: DrivingSide) -> Bool {
        let circulation = drivingSide == .left ? 1.0 : -1.0
        let outEnd = exit + min(35, max(stepAfter, 0))
        guard let last = line.bearing(from: exit - 5, to: exit),
              let out = line.bearing(from: max(exit, min(exit + 5, outEnd - 5)), to: outEnd) else { return false }
        return circulation * RoutePolyline.turn(from: last, to: out) <= -20
    }

    /// Road name after "onto", "to stay on" or "por" in an instruction, if any.
    static func road(_ instructions: String) -> String? {
        for marker in [" onto ", " on to ", " to stay on "] {
            if let range = instructions.range(of: marker, options: .caseInsensitive) {
                let name = instructions[range.upperBound...].trimmingCharacters(in: .whitespaces)
                return name.isEmpty ? nil : name
            }
        }
        return SpanishInstruction.road(instructions)
    }
}
