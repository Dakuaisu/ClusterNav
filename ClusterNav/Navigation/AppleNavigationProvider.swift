import MapKit
import OSLog
import RideCore
import UIKit

/// Guidance on Apple's map: one route per explicit request or throttled reroute, followed
/// by RideCore's `GuidanceEngine` on live locations. Apple has no motorcycle profile, so its
/// routes are car-profile and labelled as such; without signal the phone may find one itself
/// (`FallbackDirectionsClient`). Routes are kept only for the ride they belong to and deleted
/// when it ends (Apple Maps terms, Att. 6 §2.5 allows temporary, limited storage as necessary
/// for using the service).
///
/// A calculation is *prepared* without touching the active route; only
/// `commitPreparedRoute` replaces it.
@MainActor
final class AppleNavigationProvider: NSObject, LiveNavigationProvider {
    var onSnapshot: ((NavigationSnapshot) -> Void)?
    var onLongPress: ((Coordinate) -> Void)?
    var onRerouteNeeded: (() -> Void)?
    var onFix: ((AdmittedFix) -> Void)?
    var onFixHandled: ((AdmittedFix) -> Void)?
    var onPreviewRouteSelection: ((PreparedRouteHandle, RouteOption.ID) -> Void)?

    let name = "Apple Maps"
    let routingLabel = "Apple Maps car route. Apple has no motorcycle routing."
    let termsNotice = """
        YOUR USE OF THIS REAL TIME ROUTE GUIDANCE APPLICATION IS AT YOUR SOLE RISK. LOCATION DATA MAY NOT BE ACCURATE.

        Routes come from Apple Maps for cars; there is no motorcycle profile, so a route may use roads or turns \
        that are not ideal on a bike. Never handle the phone while riding.
        """
    let sdkVersion: String? = nil
    let supportsTransactionalReplacement = true
    var mapHostView: UIView { mapView }
    private(set) var termsAccepted: Bool
    private(set) var lastFix: AdmittedFix?

    private struct Prepared {
        let request: NavigationRouteRequest
        var candidates: [PlannedCandidate]
        var origin: Coordinate
        /// Where on the followed line this route joins it.
        let joinAlong: Double
        /// No directions to the line could be had: the rider finds their own way to it.
        let approaching: Bool
        /// When the route was last asked for.
        var askedAt: MonotonicInstant
    }

    private struct Active {
        let engine: GuidanceEngine
        let candidate: PlannedCandidate
        let follow: FollowedRoute?
        let joinAlong: Double
        let line: RouteLine?
        var approaching = false
    }

    /// How far a followed line has been ridden; `along` is nil until the rider reaches it.
    private struct LineProgress {
        let ref: SavedRouteRef
        /// Met wherever it is nearest: an interrupted ride, or one that isn't to begin at the beginning.
        let anywhere: Bool
        var along: Double?
    }

    private struct FixWaiter {
        let id: UUID
        let owner: LocationOwner
        let requirement: FixRequirement
        let completion: (LocationSample?) -> Void
        let timeout: TimerToken
    }

    private enum LocationOwner: Hashable {
        case acquisition(UUID), guidance, map, group
    }

    private let mapView = MKMapView()
    private lazy var groupLayer = GroupMapLayer(map: mapView)
    /// Keeps everyone in view as they move, until the rider moves the map or goes back.
    private var showsGroup = false {
        didSet { if showsGroup != oldValue { onGroupViewChange?(showsGroup) } }
    }
    var onGroupViewChange: ((Bool) -> Void)?
    private var shareHandler: ((LocationSample) -> Void)?
    private let location: LocationClient
    private let directions: DirectionsClient
    /// Later legs, so that they never cancel a route the rider is waiting for.
    private let legDirections: DirectionsClient
    private let checkDirections: DirectionsClient
    private let clock: RideClock
    private let timers: RideTimers
    private let defaults: UserDefaults
    private var admission = LocationAdmission()
    private var lastSample: LocationSample?
    private var active: Active?
    /// Outlives a leg, so a stop or a reroute never sends the rider back along the line.
    private var lineProgress: LineProgress?
    private(set) var approach: RouteApproach?
    var isOffline: () -> Bool = { false }
    /// Off the route, and the last attempt at a new one found no connection.
    private var stranded = false
    private var nextApproachRetry: MonotonicInstant?
    private var prepared: [PreparedRouteHandle: Prepared] = [:]
    private var previewing: (handle: PreparedRouteHandle, option: RouteOption.ID)? {
        didSet { if (previewing == nil) != (oldValue == nil) { updateLocationRunning() } }
    }
    private var pendingOperation: UUID?
    private var askedAt: MonotonicInstant?
    private var patience: TimerToken?
    private var waiters: [FixWaiter] = []
    private var owners: Set<LocationOwner> = []
    private var overlays: [MKPolyline] = []
    private var routeAnnotations: [RoutePreviewAnnotation] = []
    private var pins: [WaypointAnnotation] = []
    private var routeIdentities: [ObjectIdentifier: (PreparedRouteHandle, RouteOption.ID)] = [:]
    private var guiding = false
    private var roaming = false
    private var followAnimations = true
    /// The map stays on the rider until they move it.
    private var follows = false
    private var zoomsWithSpeed = true
    private var drivingSide = DrivingSide.left
    /// Set once the app holds the camera itself; until the rider moves off, MapKit does.
    private var camera: FollowCamera?
    /// The rider's own steps closer or further, for as long as the ride lasts.
    private var zoomBias = 0
    private var cameraCourse: Double?
    var onOfflineSceneChange: ((OfflineMapScene) -> Void)?
    private(set) var offlineScene = OfflineMapScene()
    private var offlineMapVisible = false
    /// The last course that meant something, for the arrow on the offline map.
    private var riderCourse: Double?
    private var pose: OfflineMapScene.Pose?
    private var cameraMovedAt: MonotonicInstant?
    private var metresToTurn: Double?
    /// The rider moved the map since it last framed the route; don't move it back.
    private var riderMovedMap = false
    private var centredOnce = false
    private var hiddenTrackingMode: MKUserTrackingMode?
    private(set) var locationCallbacks = 0

    /// Weak signal can leave a request hanging. With something to fall back on, don't wait longer for one.
    static let directionsPatience: Duration = .seconds(12)
    static let approachRetryInterval: Duration = .seconds(30)
    static let fixTimeout: Duration = .seconds(15)
    private static let termsKey = "appleRouteGuidanceNoticeAccepted"
    /// Counts and error codes only; never coordinates or place names.
    nonisolated private static let log = Logger(subsystem: "com.n250ride", category: "routing")

    init(clock: RideClock, timers: RideTimers, defaults: UserDefaults = .standard,
         location: LocationClient? = nil, directions: DirectionsClient? = nil,
         legDirections: DirectionsClient? = nil, checkDirections: DirectionsClient? = nil) {
        self.clock = clock
        self.timers = timers
        self.defaults = defaults
        self.location = location ?? CoreLocationClient()
        self.directions = directions ?? MapKitDirectionsClient()
        self.legDirections = legDirections ?? MapKitDirectionsClient()
        self.checkDirections = checkDirections ?? MapKitDirectionsClient()
        termsAccepted = defaults.bool(forKey: Self.termsKey)
        super.init()
        mapView.delegate = self
        let layoutObserver = RoutePreviewLayoutObserver(frame: mapView.bounds)
        layoutObserver.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        layoutObserver.backgroundColor = .clear
        layoutObserver.isOpaque = false
        layoutObserver.isUserInteractionEnabled = false
        layoutObserver.accessibilityElementsHidden = true
        layoutObserver.onSizeChange = { [weak self] in self?.layoutRouteAnnotations() }
        mapView.addSubview(layoutObserver)
        groupLayer.onSelect = { [weak self] in self?.focusOnRider($0) }
        mapView.showsUserLocation = false
        mapView.pointOfInterestFilter = .excludingAll
        mapView.addGestureRecognizer(UILongPressGestureRecognizer(target: self, action: #selector(longPressed(_:))))
        let routeTap = UITapGestureRecognizer(target: self, action: #selector(routeTapped(_:)))
        routeTap.cancelsTouchesInView = false
        routeTap.delegate = self
        mapView.addGestureRecognizer(routeTap)
        self.location.onSamples = { [weak self] in self?.received($0) }
        self.location.onAuthorizationDenied = { [weak self] in self?.permissionDenied() }
    }

    func requestTerms(completion: @escaping @MainActor (Bool) -> Void) {
        termsAccepted = true
        defaults.set(true, forKey: Self.termsKey)
        completion(true)
    }

    // MARK: Prepare / commit

    func prepareRoute(_ request: NavigationRouteRequest,
                      completion: @escaping @MainActor (Result<PreparedRoute, RouteRequestFailure>) -> Void) {
        if let pendingOperation { cancelPreparation(pendingOperation) }
        let operation = request.operationID
        pendingOperation = operation
        askedAt = clock.now
        acquire(.acquisition(operation))
        awaitFix(request.fix, owner: .acquisition(operation)) { [weak self] sample in
            guard let self, self.pendingOperation == operation else { return }
            guard let sample else {
                self.finishOperation(operation)
                completion(.failure(.locationUnavailable))
                return
            }
            var target = request.target
            var joinAlong = 0.0
            var completion = completion
            if let follow = request.follow {
                if let skips = Self.nearestSkips(request, from: sample.coordinate) {
                    let done = completion
                    completion = { result in
                        done(result.map { route in
                            var route = route
                            route.nearestSkips = skips
                            return route
                        })
                    }
                }
                let known = self.progress(on: follow, for: request.reason)
                // Past anything blocked that is still ahead on the line.
                let clear = request.avoiding.compactMap { $0.end(on: follow.line, after: known.along ?? 0) }.max()
                switch follow.line.join(from: sample.coordinate, progress: clear ?? known.along, resuming: known.anywhere) {
                case .onLine(let along):
                    self.finishOperation(operation)
                    completion(self.keep([self.candidate(following: follow, from: along, leadIn: nil)], for: request,
                                         origin: sample.coordinate, joinAlong: along))
                    return
                case .reach(let point, let along):
                    target = point
                    joinAlong = along
                }
            }
            let course = request.reason.keepsSession ? Self.course(of: sample) : nil
            let answered = completion
            let query = DirectionsQuery(origin: sample.coordinate, destination: target,
                                        avoidTolls: request.preferences.avoidTolls,
                                        avoidHighways: request.preferences.avoidHighways,
                                        alternatives: request.alternatives && request.follow == nil || course != nil || !request.avoiding.isEmpty,
                                        heading: course, avoiding: request.avoiding,
                                        curviness: request.preferences.curviness, prefersPaved: request.preferences.prefersPaved)
            let offline = self.offlineAnswer(request, from: sample.coordinate, followTarget: target, joinAlong: joinAlong)
            let canWait = offline == nil && !request.reason.keepsSession
            let answer: @MainActor (Result<[PlannedCandidate], RouteRequestFailure>) -> Void = { [weak self] result in
                guard let self, self.pendingOperation == operation else { return }
                self.finishOperation(operation)
                switch result {
                case .success(var candidates):
                    if let course, let best = ForwardRoute.best(candidates.map(\.route), course: course) {
                        candidates = [candidates[best]]
                    }
                    if let follow = request.follow {
                        candidates = candidates.prefix(1).map {
                            self.candidate(following: follow, from: joinAlong, leadIn: $0)
                        }
                    }
                    answered(self.keep(candidates, for: request, origin: sample.coordinate, joinAlong: joinAlong))
                case .failure(let failure):
                    // With nothing to answer but MapKit, its reason without a connection can be anything, "no route"
                    // included. Where the phone can find routes itself, the reason given is the real one.
                    let failure = self.isOffline() ? .network : failure
                    let isUnreachable = if case .unreachable = failure { true } else { false }
                    guard [.network, .noOfflineMap, .timedOut, .throttled].contains(failure) || isUnreachable else { return answered(.failure(failure)) }
                    if request.reason.keepsSession { self.stranded = true }
                    // Where Apple knows no way to a saved line, the rider may. A route calculated earlier
                    // could lead through a road that has been closed since.
                    let instead = isUnreachable && request.follow == nil ? nil : offline?()
                    answered(instead ?? .failure(failure))
                }
            }
            // Nobody can answer: not Apple, and not the phone either.
            if self.isOffline() { return answer(.failure(.network)) }
            Self.log.info("directions request started reason=\(request.reason.rawValue, privacy: .public)")
            self.calculate(query, avoiding: request.avoiding, canWait: canWait, completion: answer)
        }
    }

    private func progress(on follow: FollowedRoute, for reason: RouteReason) -> LineProgress {
        if reason != .initial, let lineProgress, lineProgress.ref == follow.ref {
            if reason == .nextLeg, lineProgress.along == nil { return LineProgress(ref: follow.ref, anywhere: true) }
            return lineProgress
        }
        return LineProgress(ref: follow.ref, anywhere: reason != .initial || follow.joinsNearest)
    }

    private func ask(_ query: DirectionsQuery, canWait: Bool,
                     completion: @escaping @MainActor (Result<[PlannedCandidate], RouteRequestFailure>) -> Void) {
        patience?.cancel()
        let fallback = directions as? FallbackDirectionsClient
        let extra = fallback?.mayFallBack(query) == true ? FallbackDirectionsClient.onlinePatience : .zero
        patience = canWait ? nil : timers.schedule(after: Self.directionsPatience + extra) { [weak self] in
            self?.directions.cancel()
            completion(.failure(.network))
        }
        directions.calculate(query) { [weak self] result in
            self?.patience?.cancel()
            completion(result)
        }
    }

    private func calculate(_ query: DirectionsQuery, avoiding blocked: [BlockedRoad], canWait: Bool,
                           completion: @escaping @MainActor (Result<[PlannedCandidate], RouteRequestFailure>) -> Void) {
        ask(query, canWait: canWait) { [weak self] result in
            guard let self, !blocked.isEmpty, case .success(let candidates) = result else { return completion(result) }
            let clear = Self.clear(candidates, of: blocked)
            if !clear.isEmpty { return completion(.success(clear)) }
            var detour = query
            detour.localOnly = (directions as? FallbackDirectionsClient)?.usedPhone == true
            findWayRound(blocked.last?.waysRound.flatMap { $0 }[...] ?? [], detour, avoiding: blocked, found: [], completion: completion)
        }
    }

    private static func clear(_ candidates: [PlannedCandidate], of blocked: [BlockedRoad]) -> [PlannedCandidate] {
        candidates.filter { candidate in !blocked.contains { $0.isUsed(by: candidate.line) } }
    }

    /// Goes through a place beside the newest blocked road, one side after the other.
    private func findWayRound(_ places: ArraySlice<Coordinate>, _ query: DirectionsQuery, avoiding blocked: [BlockedRoad],
                              found: [PlannedCandidate],
                              completion: @escaping @MainActor (Result<[PlannedCandidate], RouteRequestFailure>) -> Void) {
        let best = found.min { $0.option.expectedSeconds < $1.option.expectedSeconds }
        // Further away is tried only when neither side nearer by was any use.
        guard let place = places.first, found.isEmpty || !places.count.isMultiple(of: 2) else {
            return completion(best.map { .success([$0]) } ?? .failure(.blocked))
        }
        /// A lost connection, or the edge of the offline map, says nothing about the roads, so it ends the search.
        func isAnswer(_ result: Result<[PlannedCandidate], RouteRequestFailure>) -> Bool {
            guard case .failure(let failure) = result, [.network, .noOfflineMap, .throttled, .timedOut, .cancelled].contains(failure) else { return true }
            completion(best.map { .success([$0]) } ?? .failure(failure))
            return false
        }
        let next: @MainActor (PlannedCandidate?) -> Void = { [weak self] way in
            var nextQuery = query
            if (self?.directions as? FallbackDirectionsClient)?.usedPhone == true { nextQuery.localOnly = true }
            self?.findWayRound(places.dropFirst(), nextQuery, avoiding: blocked, found: found + [way].compactMap { $0 }, completion: completion)
        }
        var there = query, onward = query
        there.destination = place
        onward.origin = place
        // The way the rider is going now says nothing about how they come to that place.
        onward.heading = nil
        ask(there, canWait: false) { [weak self] result in
            guard isAnswer(result) else { return }
            guard let first = (try? result.get()).flatMap({ Self.clear($0, of: blocked).first }) else { return next(nil) }
            if (self?.directions as? FallbackDirectionsClient)?.usedPhone == true { onward.localOnly = true }
            self?.ask(onward, canWait: false) { result in
                guard isAnswer(result) else { return }
                guard let self, let second = (try? result.get()).flatMap({ Self.clear($0, of: blocked).first }) else { return next(nil) }
                let route = first.route.joined(to: second.route, drivingSide: self.drivingSide)
                next(PlannedCandidate(route: route, line: route.steps.flatMap(\.points), option: RouteOption(
                    id: 0, name: second.option.name, distanceMetres: RouteLine(route)?.length ?? first.option.distanceMetres + second.option.distanceMetres,
                    expectedSeconds: route.expectedTravelSeconds, hasTolls: first.option.hasTolls || second.option.hasTolls,
                    hasHighways: first.option.hasHighways || second.option.hasHighways,
                    source: first.option.source == second.option.source ? first.option.source : .apple)))
            }
        }
    }

    /// Which way the rider is going, when moving fast enough for turning round to be a nuisance.
    private static func course(of sample: LocationSample) -> Double? {
        guard let speed = sample.speed, speed >= ForwardRoute.leastSpeed, let course = sample.course, course >= 0,
              sample.courseAccuracy.map({ (0...45).contains($0) }) ?? true else { return nil }
        return course
    }

    private static func nearestSkips(_ request: NavigationRouteRequest, from here: Coordinate) -> Double? {
        guard request.reason == .initial, let follow = request.follow, !follow.joinsNearest,
              case .reach(_, 0) = follow.line.join(from: here, progress: nil),
              case let nearest = follow.line.join(from: here, progress: nil, resuming: true) else { return nil }
        let along = switch nearest {
        case .onLine(let along), .reach(_, let along): along
        }
        return along >= 500 && follow.line.length - along >= 500 ? along : nil
    }

    /// What can be ridden without directions from here: a saved line, or a route calculated
    /// earlier on this ride. Only the way to it is missing, and that is left to the rider.
    private func offlineAnswer(_ request: NavigationRouteRequest, from here: Coordinate, followTarget: Coordinate,
                               joinAlong: Double) -> (() -> Result<PreparedRoute, RouteRequestFailure>)? {
        guard !request.reason.keepsSession, request.reason != .replacement else { return nil }
        if let follow = request.follow {
            return { [unowned self] in
                keep([candidate(following: follow, from: joinAlong, leadIn: nil)], for: request, origin: here,
                     joinAlong: joinAlong, approaching: followTarget)
            }
        }
        guard let fallback = request.fallback, let line = RouteLine(fallback.route) else { return nil }
        return { [unowned self] in
            // A later leg starts where it starts; an interrupted one can be picked up anywhere.
            switch line.join(from: here, progress: request.reason == .nextLeg ? 0 : nil, resuming: true) {
            case .onLine(let along):
                return keep([Self.remainder(of: fallback, line, from: along)], for: request, origin: here, joinAlong: 0,
                            savedEarlier: true)
            case .reach(let place, let along):
                // The whole route is kept, because the rider may meet it anywhere.
                var whole = fallback
                whole.option = Self.remainder(of: fallback, line, from: along).option
                return keep([whole], for: request, origin: here, joinAlong: 0, approaching: place, savedEarlier: true)
            }
        }
    }

    private static func remainder(of candidate: PlannedCandidate, _ line: RouteLine, from along: Double) -> PlannedCandidate {
        let route = line.remainder(of: candidate.route, from: along)
        var option = candidate.option
        option.distanceMetres = max(line.length - along, 0)
        option.expectedSeconds = route.expectedTravelSeconds
        return PlannedCandidate(route: route, line: route.steps.flatMap(\.points), option: option)
    }

    var sharpBend: SharpBend? {
        guard guiding, let active, !active.approaching, let speed = lastFix?.sample.speed else { return nil }
        return active.engine.sharpBend(speed: speed)
    }

    var heldRoute: PlannedCandidate? { active.flatMap { $0.follow == nil ? $0.candidate : nil } }

    func calculateLeg(from: Coordinate, to: Coordinate, preferences: RoutePreferences,
                      completion: @escaping @MainActor (PlannedCandidate?) -> Void) {
        legDirections.calculate(DirectionsQuery(origin: from, destination: to, avoidTolls: preferences.avoidTolls,
                                                avoidHighways: preferences.avoidHighways, alternatives: false,
                                                curviness: preferences.curviness, prefersPaved: preferences.prefersPaved)) { result in
            completion((try? result.get())?.first)
        }
    }

    func cancelLegCalculation() { legDirections.cancel() }

    func findTwistierRoute(_ handle: PreparedRouteHandle, completion: @escaping @MainActor (RouteOption?) -> Void) {
        guard !guiding, let known = prepared[handle] else { return completion(nil) }
        // Main roads are the straight ones.
        checkDirections.calculate(DirectionsQuery(origin: known.origin, destination: known.request.target,
                                                  avoidTolls: known.request.preferences.avoidTolls, avoidHighways: true,
                                                  alternatives: true, avoiding: known.request.avoiding,
                                                  curviness: known.request.preferences.curviness,
                                                  prefersPaved: known.request.preferences.prefersPaved)) { [weak self] result in
            guard let self, let known = prepared[handle], let found = try? result.get(),
                  let best = Twistiness.better(found.map { ($0.option.twistiness ?? 0, $0.option.expectedSeconds) },
                                               than: known.candidates.map { ($0.option.twistiness ?? 0, $0.option.expectedSeconds) }),
                  GuidanceEngine(route: found[best].route, session: known.request.session, generation: known.request.generation) != nil
            else { return completion(nil) }
            var candidate = found[best]
            var option = RouteOption(id: (known.candidates.map(\.option.id).max() ?? 0) + 1, name: candidate.option.name,
                                     distanceMetres: candidate.option.distanceMetres, expectedSeconds: candidate.option.expectedSeconds,
                                     hasTolls: candidate.option.hasTolls, hasHighways: candidate.option.hasHighways)
            option.twistiness = candidate.option.twistiness
            option.source = candidate.option.source
            candidate.option = option
            prepared[handle]?.candidates.append(candidate)
            completion(option)
        }
    }

    func cancelTwistierSearch() { checkDirections.cancel() }

    func checkRoute(_ request: NavigationRouteRequest, secondsLeft: Double,
                    completion: @escaping @MainActor (RouteCheck) -> Void) {
        guard let (line, along) = riddenLine, let sample = lastFix?.sample else { return completion(RouteCheck()) }
        let query = DirectionsQuery(origin: sample.coordinate, destination: request.target,
                                    avoidTolls: request.preferences.avoidTolls,
                                    avoidHighways: request.preferences.avoidHighways, alternatives: true, avoiding: request.avoiding,
                                    curviness: request.preferences.curviness, prefersPaved: request.preferences.prefersPaved)
        let speed = sample.speed ?? 0
        checkDirections.calculate(query) { [weak self] result in
            guard let candidates = (try? result.get()).map({ Self.clear($0, of: request.avoiding) }) else { return completion(RouteCheck()) }
            // Comparing long lines point by point is too slow for the main thread.
            Task { [weak self] in
                let found = await Task.detached(priority: .utility) {
                    FasterRoute.check(candidates.map(\.route), riding: line, along: along, secondsLeft: secondsLeft, speed: speed)
                }.value
                guard let self, guiding, riddenLine?.line == line else { return completion(RouteCheck()) }
                var check = RouteCheck()
                if let seconds = found.secondsLeft {
                    active?.engine.setSecondsLeft(seconds, from: along)
                    check.left = .init(seconds: seconds, metres: line.length - along)
                }
                if let faster = found.faster,
                   case .success(let route) = keep([candidates[faster.index]], for: request, origin: sample.coordinate, joinAlong: 0),
                   let option = route.options.first {
                    check.offer = FasterRouteOffer(handle: route.handle, option: option, savedSeconds: faster.savedSeconds,
                                                   forkAlong: along + faster.forkMetres)
                }
                completion(check)
            }
        }
    }

    func commitFasterRoute(_ offer: FasterRouteOffer) -> Bool {
        guard guiding, let fix = lastFix, clock.now < fix.expiresAt, let candidate = prepared[offer.handle]?.candidates.first,
              let line = RouteLine(candidate.route),
              case .onLine(let along) = line.join(from: fix.sample.coordinate, progress: 0) else { return false }
        prepared[offer.handle]?.candidates = [Self.remainder(of: candidate, line, from: along)]
        prepared[offer.handle]?.origin = fix.sample.coordinate
        prepared[offer.handle]?.askedAt = fix.measuredAt
        return commitPreparedRoute(offer.handle, option: offer.option.id)
    }

    private func keep(_ candidates: [PlannedCandidate], for request: NavigationRouteRequest, origin: Coordinate,
                      joinAlong: Double, approaching target: Coordinate? = nil, savedEarlier: Bool = false) -> Result<PreparedRoute, RouteRequestFailure> {
        let usable = candidates.filter {
            GuidanceEngine(route: $0.route, session: request.session, generation: request.generation) != nil
        }
        guard let first = usable.first else { return .failure(.other("empty route")) }
        let handle = PreparedRouteHandle(id: UUID())
        prepared[handle] = Prepared(request: request, candidates: usable, origin: origin, joinAlong: joinAlong,
                                    approaching: target != nil, askedAt: askedAt ?? clock.now)
        if !guiding {
            previewing = (handle, first.option.id)
            drawRoutes()
            showWholeRoute()
        }
        return .success(PreparedRoute(handle: handle, options: usable.map(\.option), origin: origin,
                                      approach: target.map { Self.approach(from: origin, to: $0) }, savedEarlier: savedEarlier))
    }

    private static func approach(from here: Coordinate, to place: Coordinate) -> RouteApproach {
        RouteApproach(metres: here.distance(to: place), bearing: here.bearing(to: place))
    }

    private func candidate(following follow: FollowedRoute, from along: Double,
                           leadIn: PlannedCandidate?) -> PlannedCandidate {
        let route = follow.line.route(from: along, leadIn: leadIn?.route, drivingSide: drivingSide)
        let metres = follow.line.length - along + (leadIn?.option.distanceMetres ?? 0)
        return PlannedCandidate(route: route, line: route.steps.flatMap(\.points),
                                option: RouteOption(id: 0, name: follow.name, distanceMetres: metres,
                                                    expectedSeconds: route.expectedTravelSeconds,
                                                    hasTolls: leadIn?.option.hasTolls ?? false,
                                                    hasHighways: leadIn?.option.hasHighways ?? false,
                                                    source: leadIn.map { $0.option.source ?? .apple } ?? .ownLine))
    }

    func previewPrepared(_ handle: PreparedRouteHandle, option: RouteOption.ID) -> Bool {
        guard !guiding, let p = prepared[handle], p.candidates.contains(where: { $0.option.id == option }) else {
            return false
        }
        let drawn = overlays.count
        previewing = (handle, option)
        drawRoutes()
        // One found since the map was framed may lie outside it.
        if overlays.count != drawn, !riderMovedMap { showWholeRoute() }
        return true
    }

    func rehearsalSteps(_ handle: PreparedRouteHandle, option: RouteOption.ID) -> [GuidanceStep] {
        guard let candidate = prepared[handle]?.candidates.first(where: { $0.option.id == option }) else { return [] }
        return RouteRehearsal.steps(for: candidate.route, configuration: engineConfiguration)
    }

    func routeLine(_ handle: PreparedRouteHandle, option: RouteOption.ID) -> [Coordinate] {
        prepared[handle]?.candidates.first { $0.option.id == option }?.line ?? []
    }

    func checkStart(_ handle: PreparedRouteHandle, completion: @escaping @MainActor (StartCheck) -> Void) {
        guard let p = prepared[handle] else {
            completion(.noCurrentFix)
            return
        }
        let owner = LocationOwner.acquisition(handle.id)
        dropWaiters(of: owner)
        acquire(owner)
        awaitFix(.current, owner: owner) { [weak self] sample in
            self?.release(owner)
            guard let sample else { return completion(.noCurrentFix) }
            let moved = sample.coordinate.distance(to: p.origin)
            completion(moved <= StartCheck.maxDisplacementMetres ? .ready : .movedFromOrigin(metres: Int(moved.rounded())))
        }
    }

    func commitPreparedRoute(_ handle: PreparedRouteHandle, option: RouteOption.ID) -> Bool {
        guard let p = prepared[handle], let candidate = p.candidates.first(where: { $0.option.id == option }),
              let engine = GuidanceEngine(route: candidate.route, session: p.request.session,
                                          generation: p.request.generation, configuration: engineConfiguration) else { return false }
        if p.request.reason.keepsSession, let active { engine.takeOver(from: active.engine, at: p.origin, askedAt: p.askedAt) }
        active = Active(engine: engine, candidate: candidate, follow: p.request.follow, joinAlong: p.joinAlong,
                        line: RouteLine(points: candidate.route.steps.flatMap(\.points)), approaching: p.approaching)
        approach = nil
        stranded = false
        nextApproachRetry = clock.now + Self.approachRetryInterval
        if let follow = p.request.follow {
            lineProgress = progress(on: follow, for: p.request.reason)
        } else if p.request.reason == .initial {
            // A new ride by way of a stop: how far an earlier one got along the same line says nothing about this one.
            lineProgress = nil
        }
        prepared = [:]
        previewing = nil
        drawRoutes()
        return true
    }

    func cancelPreparation(_ operationID: UUID) {
        guard pendingOperation == operationID else { return }
        directions.cancel()
        dropWaiters(of: .acquisition(operationID))
        finishOperation(operationID)
    }

    func cancelStartCheck(_ handle: PreparedRouteHandle) {
        dropWaiters(of: .acquisition(handle.id))
        release(.acquisition(handle.id))
    }

    func discardPrepared(_ handle: PreparedRouteHandle) {
        cancelStartCheck(handle)
        prepared[handle] = nil
        if previewing?.handle == handle {
            previewing = nil
            drawRoutes()
        }
    }

    private func finishOperation(_ operation: UUID) {
        if pendingOperation == operation { pendingOperation = nil }
        patience?.cancel()
        release(.acquisition(operation))
    }

    // MARK: Guidance

    func startGuidance() {
        guiding = true
        showsGroup = false
        drawRoutes()
        acquire(.guidance)
        beginFollowing()
        // Last, because handling this fix may end guidance at once (already at the destination).
        if let lastFix, clock.now < lastFix.expiresAt { handle(lastFix) }
        publishScene()
    }

    func guideFromLastFix() {
        if guiding, let lastFix, clock.now < lastFix.expiresAt { guide(lastFix) }
    }

    func startRoaming() {
        roaming = true
        showsGroup = false
        acquire(.guidance)
        beginFollowing()
        if let lastFix, clock.now < lastFix.expiresAt { handle(lastFix) }
        publishScene()
    }

    func rest() { release(.guidance) }

    func stop() {
        if let pendingOperation { cancelPreparation(pendingOperation) }
        let pending = waiters
        waiters = []
        pending.forEach { $0.timeout.cancel() }
        guiding = false
        roaming = false
        owners = owners.filter { $0 == .map || $0 == .group }
        updateLocationRunning()
        if let active {
            onSnapshot?(NavigationSnapshot(session: active.engine.session, generation: active.engine.generation,
                                           observedAt: clock.now, state: .stopped))
        }
        active = nil
        approach = nil
        stranded = false
        legDirections.cancel()
        checkDirections.cancel()
        prepared = [:]
        previewing = nil
        drawRoutes()
        mapView.setUserTrackingMode(.none, animated: false)
        follows = false
        zoomBias = 0
        cameraCourse = nil
        metresToTurn = nil
        if camera != nil {
            camera = nil
            let flat = MKMapCamera(lookingAtCenter: mapView.centerCoordinate, fromDistance: mapView.camera.centerCoordinateDistance,
                                   pitch: 0, heading: 0)
            mapView.setCamera(flat, animated: false)
        }
        (riderCourse, pose) = (nil, nil)
        publishScene()
    }

    // MARK: Following the rider

    private func beginFollowing() {
        follows = true
        metresToTurn = nil
        guard camera != nil, let currentFix else { return trackHeading() }
        moveCamera(to: currentFix.sample, animated: followAnimations)
    }

    /// The last position, while it still says where the rider is.
    private var currentFix: AdmittedFix? { lastFix.flatMap { clock.now < $0.expiresAt ? $0 : nil } }

    /// MapKit turns the position on with it, which a map out of sight has to do without.
    private func trackHeading() {
        guard mapView.showsUserLocation else {
            hiddenTrackingMode = .followWithHeading
            return
        }
        mapView.setUserTrackingMode(.followWithHeading, animated: followAnimations)
    }

    func setZoomsWithSpeed(_ on: Bool) {
        guard on != zoomsWithSpeed else { return }
        zoomsWithSpeed = on
        if !on { zoomBias = 0 }
        guard !on, camera != nil else { return }
        (camera, pose) = (nil, nil)
        if follows, guiding || roaming { trackHeading() }
        publishScene()
    }

    /// Before the rider has moved off MapKit holds the map, and the step shows when they do.
    func zoomMap(by steps: Int) -> Bool {
        guard guiding || roaming, zoomsWithSpeed, isMapSeen || offlineMapVisible else { return false }
        var wanted = camera ?? FollowCamera(bias: zoomBias)
        wanted.nudge(by: steps)
        zoomBias = wanted.bias
        if camera != nil { camera = wanted }
        if follows {
            if let currentFix { moveCamera(to: currentFix.sample, animated: followAnimations) }
        } else {
            showsGroup = false
            beginFollowing()
        }
        if let currentFix { pose = cameraPose(over: currentFix.sample) }
        publishScene()
        return true
    }

    private func follow(_ sample: LocationSample) {
        guard follows, guiding || roaming, sample.horizontalAccuracy <= FixRequirement.current.maxAccuracy else { return }
        // MapKit stops following when the panels change size while the map is still on its way to the rider.
        if camera == nil, isMapSeen, mapView.userTrackingMode == .none { trackHeading() }
        guard zoomsWithSpeed else { return }
        let speed = max(sample.speed ?? 0, 0)
        // Standing still, the course means nothing: the last one is kept.
        if speed >= 2.5, let course = sample.course, course >= 0 { cameraCourse = course }
        guard cameraCourse != nil else { return }
        // Saving energy: fewer moves, and none of them drawn out.
        if !followAnimations, let cameraMovedAt, clock.now.duration(since: cameraMovedAt) < .seconds(2) { return }
        cameraMovedAt = clock.now
        if camera == nil { camera = FollowCamera(bias: zoomBias) }
        camera?.update(speed: speed, metresToTurn: metresToTurn)
        pose = cameraPose(over: sample)
        guard isMapSeen else { return }
        moveCamera(to: sample, animated: followAnimations)
    }

    /// The rider with the road ahead above them, for either map.
    private func cameraPose(over sample: LocationSample) -> OfflineMapScene.Pose? {
        guard let camera, let cameraCourse else { return nil }
        return .init(centre: sample.coordinate.moved(camera.aheadMetres, towards: cameraCourse) ?? sample.coordinate,
                     distance: camera.distance, pitch: camera.pitch, heading: cameraCourse)
    }

    private func moveCamera(to sample: LocationSample, animated: Bool) {
        guard let pose = cameraPose(over: sample) else { return }
        if mapView.userTrackingMode != .none { mapView.setUserTrackingMode(.none, animated: false) }
        let view = MKMapCamera(lookingAtCenter: CLLocationCoordinate2D(latitude: pose.centre.latitude, longitude: pose.centre.longitude),
                               fromDistance: pose.distance, pitch: pose.pitch, heading: pose.heading)
        guard animated else { return mapView.setCamera(view, animated: false) }
        // As long as the time between two positions, so the map glides.
        UIView.animate(withDuration: 1, delay: 0, options: [.curveLinear, .allowUserInteraction, .beginFromCurrentState]) { [mapView] in
            mapView.camera = view
        }
    }

    func recenter() {
        showsGroup = false
        if guiding || roaming {
            beginFollowing()
        } else if overlays.isEmpty {
            mapView.setUserTrackingMode(.follow, animated: followAnimations)
        } else {
            showWholeRoute()
        }
        publishScene()
    }

    // MARK: The offline map

    private func publishScene() {
        let selected = guiding ? active?.candidate : previewing.flatMap { preview in prepared[preview.handle]?.candidates.first { $0.option.id == preview.option } }
        let followed = guiding ? active?.follow : previewing.flatMap { prepared[$0.handle]?.request.follow }
        var scene = OfflineMapScene()
        (scene.line, scene.lineWithheld) = OfflineMapScene.line(of: selected, following: followed)
        scene.pins = (followed?.waypoints ?? []).map { .init(at: $0.at, title: $0.title, symbol: $0.symbol) }
        scene.rider = currentFix.map { .init(at: $0.sample.coordinate, course: riderCourse) }
        scene.place = lastFix?.sample.coordinate
        if guiding || roaming { scene.framing = follows ? .rider : .free } else { scene.framing = riderMovedMap ? .free : previewing == nil ? .rider : .route }
        scene.pose = follows ? pose : nil
        scene.animates = followAnimations
        let margins = mapView.layoutMargins
        scene.insets = .init(top: margins.top, left: margins.left, bottom: margins.bottom, right: margins.right)
        guard scene != offlineScene else { return }
        offlineScene = scene
        onOfflineSceneChange?(scene)
    }

    func setOfflineMapVisible(_ visible: Bool) {
        offlineMapVisible = visible
        // The position runs for whichever map is on screen.
        if visible { acquire(.map) } else if !mapView.showsUserLocation { release(.map) }
    }

    func mapMovedByRider() {
        (riderMovedMap, follows, showsGroup) = (true, false, false)
        publishScene()
    }

    /// Without a tracking mode: on the hidden map of Apple's that would switch its position dot on.
    func recenterOfflineMap() {
        (riderMovedMap, showsGroup) = (false, false)
        if guiding || roaming {
            follows = true
            metresToTurn = nil
            if let currentFix { follow(currentFix.sample) }
        }
        publishScene()
    }

    func setMapVisible(_ visible: Bool) {
        // Hiding the position ends following, so the mode is put back with the map.
        if !visible, mapView.showsUserLocation { hiddenTrackingMode = mapView.userTrackingMode }
        mapView.showsUserLocation = visible
        if visible, guiding || roaming, let hiddenTrackingMode, hiddenTrackingMode != .none {
            mapView.setUserTrackingMode(hiddenTrackingMode, animated: false)
        }
        if visible { hiddenTrackingMode = nil }
        if visible, follows, camera != nil, let currentFix { moveCamera(to: currentFix.sample, animated: false) }
        if visible, showsGroup { fitGroup(animated: false) }
        if visible { acquire(.map) } else if !offlineMapVisible { release(.map) }
        if visible, !centredOnce, !guiding, !roaming, overlays.isEmpty {
            centredOnce = true
            mapView.setUserTrackingMode(.follow, animated: false)
        }
    }

    func setMapInsets(_ insets: UIEdgeInsets) {
        guard mapView.layoutMargins != insets else { return }
        mapView.insetsLayoutMarginsFromSafeArea = false
        mapView.layoutMargins = insets
        // Under a tall panel the map keeps its place instead of zooming far out.
        if !guiding, previewing != nil, !riderMovedMap, uncoveredHeight >= Self.leastRouteHeight { showWholeRoute() }
        layoutRouteAnnotations()
        groupLayer.layoutEdges()
        publishScene()
    }

    func setFollowAnimations(_ enabled: Bool) {
        followAnimations = enabled
        publishScene()
    }

    func setDrivingSide(_ side: DrivingSide) {
        drivingSide = side
        active?.engine.setDrivingSide(side)
    }

    private var engineConfiguration: GuidanceEngineConfiguration { GuidanceEngineConfiguration(drivingSide: drivingSide) }

    // MARK: Group

    func sharePositions(with handler: ((LocationSample) -> Void)?) {
        shareHandler = handler
        if handler != nil { acquire(.group) } else { release(.group) }
        if let handler, let lastFix, clock.now < lastFix.expiresAt { handler(lastFix.sample) }
    }

    func showGroup(_ markers: [GroupMarker], meeting: Coordinate?) {
        groupLayer.show(markers, meeting: meeting, animated: followAnimations)
        guard !markers.isEmpty else { return showsGroup = false }
        // Every two seconds is a lot of work for a map nobody sees.
        if showsGroup, isMapSeen { fitGroup(animated: followAnimations) }
    }

    func showHazards(_ pins: [HazardPin]) { groupLayer.showHazards(pins) }

    func focusOnRider(_ id: UUID) {
        // Friends aren't drawn on the offline map, and framing them would only end the following.
        guard !offlineMapVisible, let place = groupLayer.coordinate(of: id) else { return }
        showsGroup = false
        frame([place], minimumMetres: 600, animated: followAnimations)
    }

    func showWholeGroup() {
        guard !offlineMapVisible else { return }
        showsGroup = true
        fitGroup(animated: followAnimations)
    }

    private var isMapSeen: Bool { mapView.showsUserLocation && UIApplication.shared.applicationState != .background }

    private func fitGroup(animated: Bool) {
        let me = currentFix.map { CLLocationCoordinate2D(latitude: $0.sample.coordinate.latitude,
                                                         longitude: $0.sample.coordinate.longitude) }
        frame(groupLayer.coordinates + [me].compactMap { $0 }, minimumMetres: 600, animated: animated)
    }

    /// Stops following the rider until the re-centre button is tapped.
    private func frame(_ places: [CLLocationCoordinate2D], minimumMetres: Double, animated: Bool) {
        guard let first = places.first else { return }
        var rect = MKMapRect(origin: MKMapPoint(first), size: MKMapSize(width: 0, height: 0))
        for place in places { rect = rect.union(MKMapRect(origin: MKMapPoint(place), size: MKMapSize(width: 0, height: 0))) }
        let least = minimumMetres * MKMapPointsPerMeterAtLatitude(first.latitude)
        rect = rect.insetBy(dx: min(0, (rect.width - least) / 2), dy: min(0, (rect.height - least) / 2))
        riderMovedMap = true
        follows = false
        hiddenTrackingMode = nil
        mapView.setUserTrackingMode(.none, animated: false)
        // At the bottom for the name under a friend. The layout margins, which MapKit adds, cover the panels.
        mapView.setVisibleMapRect(rect, edgePadding: UIEdgeInsets(top: 56, left: 40, bottom: 48, right: 40), animated: animated)
    }

    var riddenLine: (line: RouteLine, along: Double)? {
        guard guiding, let active, !active.approaching, let line = active.line else { return nil }
        return (line, active.engine.progressMetres)
    }

    // MARK: Location

    private func received(_ samples: [LocationSample]) {
        locationCallbacks += 1
        for sample in samples {
            guard case .success(let fix) = admission.admit(sample, receiptWall: clock.wallNow,
                                                           receiptMonotonic: clock.now) else { continue }
            lastSample = sample
            lastFix = fix
            // First: a Start that waited for this position uses it too, and would handle it a second time.
            handle(fix)
            serveWaiters(with: sample)
            shareHandler?(sample)
            if (sample.speed ?? 0) >= 2.5, let course = sample.course, course >= 0 { riderCourse = course }
        }
        publishScene()
    }

    private func handle(_ fix: AdmittedFix) {
        follow(fix.sample)
        guard roaming || guiding && active != nil else { return }
        onFix?(fix)
        if !roaming { guide(fix) }
        onFixHandled?(fix)
    }

    private func guide(_ fix: AdmittedFix) {
        if active?.approaching == true, !reachedLine(fix) { return }
        guard let active else { return }
        let update = active.engine.update(fix.fix)
        if let follow = active.follow {
            let along = follow.line.length - (active.engine.totalMetres - active.engine.progressMetres)
            if along >= active.joinAlong { lineProgress?.along = along }
        }
        switch update.snapshot.state {
        case .rerouting where stranded: approach = wayBack(from: fix.sample.coordinate, active)
        case .active, .arrived:
            stranded = false
            approach = nil
        default: approach = nil
        }
        metresToTurn = update.snapshot.state == .active ? update.snapshot.step.map { Double($0.distanceMetres) } : nil
        onSnapshot?(update.snapshot)
        if update.requestReroute { onRerouteNeeded?() }
    }

    /// To the route that was left, a little further on than where it was left.
    private func wayBack(from here: Coordinate, _ active: Active) -> RouteApproach? {
        guard case .reach(let place, _) = active.line?.join(from: here, progress: active.engine.progressMetres) else { return nil }
        return Self.approach(from: here, to: place)
    }

    /// Turns begin wherever the rider meets the line. Until then only the way to it is known.
    private func reachedLine(_ fix: AdmittedFix) -> Bool {
        guard let current = active, let line = current.follow?.line ?? current.line else { return true }
        let here = fix.sample.coordinate, engine = current.engine
        if fix.sample.horizontalAccuracy <= FixRequirement.current.maxAccuracy {
            let known = current.follow == nil ? nil : lineProgress
            switch line.join(from: here, progress: known?.along, resuming: known?.anywhere ?? true) {
            case .onLine(let along):
                let candidate = current.follow.map { self.candidate(following: $0, from: along, leadIn: nil) }
                    ?? Self.remainder(of: current.candidate, line, from: along)
                guard let joined = GuidanceEngine(route: candidate.route, session: engine.session, generation: engine.generation,
                                                  configuration: engineConfiguration) else { break }
                active = Active(engine: joined, candidate: candidate, follow: current.follow, joinAlong: along,
                                line: RouteLine(candidate.route))
                approach = nil
                drawRoutes()
                return true
            case .reach(let place, _):
                approach = Self.approach(from: here, to: place)
            }
        }
        onSnapshot?(NavigationSnapshot(session: engine.session, generation: engine.generation, observedAt: clock.now,
                                       state: .rerouting, measurementAt: fix.measuredAt))
        if let due = nextApproachRetry, clock.now >= due {
            nextApproachRetry = clock.now + Self.approachRetryInterval
            onRerouteNeeded?()
        }
        return false
    }

    /// Calls back with a sample meeting `requirement`, or nil after 15 s. Each wait
    /// has its own timeout, so an old timeout can never drain a newer wait.
    private func awaitFix(_ requirement: FixRequirement, owner: LocationOwner,
                          _ completion: @escaping (LocationSample?) -> Void) {
        if let lastSample, requirement.accepts(lastSample, now: clock.wallNow) {
            completion(lastSample)
            return
        }
        let id = UUID()
        let timeout = timers.schedule(after: Self.fixTimeout) { [weak self] in
            guard let self, let index = self.waiters.firstIndex(where: { $0.id == id }) else { return }
            let waiter = self.waiters.remove(at: index)
            self.updateLocationRunning()
            waiter.completion(nil)
        }
        waiters.append(FixWaiter(id: id, owner: owner, requirement: requirement, completion: completion, timeout: timeout))
        updateLocationRunning()
    }

    /// A cancelled acquisition: its waits end now (without answering) and stop holding GPS.
    private func dropWaiters(of owner: LocationOwner) {
        let dropped = waiters.filter { $0.owner == owner }
        guard !dropped.isEmpty else { return }
        waiters.removeAll { $0.owner == owner }
        dropped.forEach { $0.timeout.cancel() }
        updateLocationRunning()
    }

    var hasPendingFixWait: Bool { !waiters.isEmpty }

    private func serveWaiters(with sample: LocationSample) {
        let now = clock.wallNow
        let ready = waiters.filter { $0.requirement.accepts(sample, now: now) }
        guard !ready.isEmpty else { return }
        waiters.removeAll { waiter in ready.contains { $0.id == waiter.id } }
        for waiter in ready {
            waiter.timeout.cancel()
            waiter.completion(sample)
        }
        updateLocationRunning()
    }

    private func acquire(_ owner: LocationOwner) {
        owners.insert(owner)
        updateLocationRunning()
    }

    private func release(_ owner: LocationOwner) {
        owners.remove(owner)
        updateLocationRunning()
    }

    /// Location runs only while something owns it: an acquisition, guidance or the visible map.
    private func updateLocationRunning() {
        if owners.isEmpty && waiters.isEmpty {
            location.stop()
        } else {
            // The map alone needs no more than the street. With a route open, Start is only a tap away.
            let precise = owners != [.map] || !waiters.isEmpty || previewing != nil
            location.start(background: owners.contains(.guidance) || shareHandler != nil, precise: precise)
        }
    }

    private func permissionDenied() {
        lastFix = nil
        lastSample = nil
        publishScene()
        let waiting = waiters
        waiters = []
        for waiter in waiting {
            waiter.timeout.cancel()
            waiter.completion(nil)
        }
        guard guiding, let active else { return }
        onSnapshot?(NavigationSnapshot(session: active.engine.session, generation: active.engine.generation,
                                       observedAt: clock.now, state: .failed(.locationPermissionDenied)))
    }

    // MARK: Map

    /// Alternatives in grey under the selected route in blue; while guiding only the
    /// active route is drawn. Identity is associated with each actual overlay object.
    private func drawRoutes() {
        mapView.removeOverlays(overlays)
        mapView.removeAnnotations(routeAnnotations)
        overlays = []
        routeAnnotations = []
        routeIdentities = [:]
        var shown: [(candidate: PlannedCandidate, selected: Bool)] = []
        if guiding, let active {
            shown = [(active.candidate, true)]
        } else if let previewing, let p = prepared[previewing.handle] {
            shown = p.candidates.map { ($0, $0.option.id == previewing.option) }
        }
        for entry in shown.filter({ !$0.selected }) + shown.filter(\.selected) {
            let coordinates = entry.candidate.line.map { CLLocationCoordinate2D(latitude: $0.latitude, longitude: $0.longitude) }
            let overlay = MKPolyline(coordinates: coordinates, count: coordinates.count)
            overlay.title = entry.selected ? Self.selectedTitle : Self.alternativeTitle
            overlays.append(overlay)
            if let previewing, !guiding, let first = coordinates.first {
                routeIdentities[ObjectIdentifier(overlay)] = (previewing.handle, entry.candidate.option.id)
                routeAnnotations.append(RoutePreviewAnnotation(coordinate: first, overlay: overlay,
                                                               handle: previewing.handle,
                                                               option: entry.candidate.option,
                                                               selected: entry.selected))
            }
        }
        mapView.addOverlays(overlays, level: .aboveRoads)
        mapView.addAnnotations(routeAnnotations)
        layoutRouteAnnotations()
        drawPins()
        publishScene()
    }

    /// Pins of the saved route being previewed or ridden.
    private func drawPins() {
        let follow = guiding ? active?.follow : previewing.flatMap { prepared[$0.handle]?.request.follow }
        let wanted = follow?.waypoints ?? []
        guard wanted != pins.map(\.waypoint) else { return }
        mapView.removeAnnotations(pins)
        pins = wanted.map(WaypointAnnotation.init)
        mapView.addAnnotations(pins)
    }

    private func layoutRouteAnnotations() {
        RoutePreviewGeometry.place(routeAnnotations, on: mapView)
    }

    /// Shared sections are ambiguous: prefer the already selected line on a tie.
    /// Every alternative remains independently selectable through its callout.
    func selectPreviewRoute(at point: CGPoint) {
        guard !guiding, previewing != nil else { return }
        let candidates = overlays.compactMap { overlay -> (MKPolyline, CGFloat)? in
            guard routeIdentities[ObjectIdentifier(overlay)] != nil,
                  let distance = RoutePreviewGeometry.distance(from: point, to: overlay, on: mapView),
                  distance <= RoutePreviewGeometry.tapTolerance else { return nil }
            return (overlay, distance)
        }
        guard let nearest = candidates.min(by: { lhs, rhs in
            if abs(lhs.1 - rhs.1) < 0.5 {
                return lhs.0.title == Self.selectedTitle && rhs.0.title != Self.selectedTitle
            }
            return lhs.1 < rhs.1
        }), let identity = routeIdentities[ObjectIdentifier(nearest.0)] else { return }
        selectPreviewRoute(handle: identity.0, option: identity.1)
    }

    func selectPreviewRoute(handle: PreparedRouteHandle, option: RouteOption.ID) {
        guard !guiding, previewing?.handle == handle,
              prepared[handle]?.candidates.contains(where: { $0.option.id == option }) == true else { return }
        onPreviewRouteSelection?(handle, option)
    }

    private func showWholeRoute() {
        guard let first = overlays.first else { return }
        riderMovedMap = false
        let rect = overlays.dropFirst().reduce(first.boundingMapRect) { $0.union($1.boundingMapRect) }
        // MapKit adds this to the layout margins, which already cover the panels. The
        // extra room at the top is for the time label standing on the route.
        let bottom = 20 - max(0, Self.leastRouteHeight - uncoveredHeight)
        mapView.setVisibleMapRect(rect, edgePadding: UIEdgeInsets(top: 56, left: 28, bottom: bottom, right: 28), animated: followAnimations)
    }

    private static let leastRouteHeight: CGFloat = 180
    private var uncoveredHeight: CGFloat { mapView.bounds.height - mapView.layoutMargins.top - mapView.layoutMargins.bottom }

    nonisolated static let selectedTitle = "selected"
    nonisolated static let alternativeTitle = "alternative"

    @objc private func routeTapped(_ gesture: UITapGestureRecognizer) {
        guard gesture.state == .ended else { return }
        selectPreviewRoute(at: gesture.location(in: mapView))
    }

    @objc private func longPressed(_ gesture: UILongPressGestureRecognizer) {
        guard gesture.state == .began else { return }
        let point = mapView.convert(gesture.location(in: mapView), toCoordinateFrom: mapView)
        if let coordinate = Coordinate(latitude: point.latitude, longitude: point.longitude) {
            onLongPress?(coordinate)
        }
    }
}

extension AppleNavigationProvider: MKMapViewDelegate {
    nonisolated func mapView(_ mapView: MKMapView, rendererFor overlay: MKOverlay) -> MKOverlayRenderer {
        let renderer = MKPolylineRenderer(overlay: overlay)
        let selected = overlay.title == Self.selectedTitle
        renderer.strokeColor = selected ? .systemBlue : .systemGray
        renderer.alpha = selected ? 1 : 0.7
        renderer.lineWidth = selected ? 7 : 5
        return renderer
    }

    nonisolated func mapView(_ mapView: MKMapView, viewFor annotation: MKAnnotation) -> MKAnnotationView? {
        if let friend = annotation as? FriendAnnotation {
            return MainActor.assumeIsolated { groupLayer.view(for: friend) }
        }
        if let meeting = annotation as? MeetingPointAnnotation {
            return MainActor.assumeIsolated { groupLayer.view(for: meeting) }
        }
        if let hazard = annotation as? HazardAnnotation {
            return MainActor.assumeIsolated { groupLayer.view(for: hazard) }
        }
        if let pin = annotation as? WaypointAnnotation {
            return MainActor.assumeIsolated { WaypointAnnotationView(pin) }
        }
        guard let route = annotation as? RoutePreviewAnnotation else { return nil }
        return MainActor.assumeIsolated {
            let view = RoutePreviewAnnotationView(annotation: route)
            view.onSelect = { [weak self] in self?.selectPreviewRoute(handle: route.handle, option: route.option.id) }
            return view
        }
    }

    nonisolated func mapView(_ mapView: MKMapView, regionWillChangeAnimated animated: Bool) {
        MainActor.assumeIsolated {
            if Self.isMoving(mapView) { mapMovedByRider() }
        }
    }

    static func isMoving(_ view: UIView) -> Bool {
        if view.gestureRecognizers?.contains(where: { gesture in
            guard [.began, .changed, .ended].contains(gesture.state) else { return false }
            if let tap = gesture as? UITapGestureRecognizer { return tap.numberOfTapsRequired == 2 || tap.numberOfTouchesRequired == 2 }
            return gesture is UIPanGestureRecognizer || gesture is UIPinchGestureRecognizer || gesture is UIRotationGestureRecognizer
        }) == true { return true }
        return view.subviews.contains { isMoving($0) }
    }

    nonisolated func mapViewDidChangeVisibleRegion(_ mapView: MKMapView) {
        MainActor.assumeIsolated { groupLayer.cameraMoved() }
    }

    nonisolated func mapView(_ mapView: MKMapView, regionDidChangeAnimated animated: Bool) {
        MainActor.assumeIsolated { layoutRouteAnnotations() }
    }
}

extension AppleNavigationProvider: UIGestureRecognizerDelegate {
    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer,
                           shouldRecognizeSimultaneouslyWith otherGestureRecognizer: UIGestureRecognizer) -> Bool {
        true
    }

    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
        var view = touch.view
        while let current = view {
            if current is RoutePreviewAnnotationView || current is GroupMapLayer { return false }
            view = current.superview
        }
        return true
    }
}
