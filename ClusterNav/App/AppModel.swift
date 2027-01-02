import AVFoundation
import CoreLocation
import Foundation
import UIKit
import Observation
import RideCore

/// Composition root and persistent session owner. Lives for the whole process so
/// view recreation can never restart navigation or re-request a route.
///
/// Route changes follow one transaction: authorise one gate ticket, *prepare* a
/// route without touching the active one, then *commit* it on the main actor before
/// any of its snapshots can arrive. Preparation failures change nothing that is active.
@MainActor
@Observable
final class AppModel {
    enum Mode: Equatable {
        /// Synthetic route replay: no Apple or Google route requests.
        case simulation
        /// The build's live provider (Apple Maps now; Google when enabled and authorised).
        case live
    }

    struct PendingDestination: Equatable {
        var coordinate: Coordinate
        var label: String
        var provenance: DestinationProvenance = .manual
        /// Stops on the way, in riding order.
        var stops: [RideDestination] = []
        /// Followed instead of a calculated route to the destination.
        var savedRoute: SavedRouteRef?
        /// The inbox item this destination came from, consumed once its ride starts.
        var inboxItem: UUID?
        /// Set when an interrupted ride is being resumed: with the change of plan that hadn't started yet, or without it.
        var resumesWithChange: Bool?

        var stop: RideDestination? { stops.first }
    }

    struct DroppedPin: Equatable {
        let coordinate: Coordinate
        var label = ""
    }

    /// Looking for fuel or a rest stop along the previewed route.
    enum StopSearch: Equatable {
        case idle
        case searching(StopKind)
        case results(StopKind, [StopSuggestion])
        case failed(String)
    }

    enum TwistySearch: Equatable {
        case idle, searching, nothing
    }

    enum StopOrder: Equatable {
        case better([RideDestination], saved: LegTravel)
        case alreadyBest
        case unknown(String)
    }

    enum Tab: Hashable {
        case ride, bike, history
    }

    enum RideStage: Equatable {
        case choosing
        case confirming(PendingDestination)
        case requesting(PendingDestination)
        case preview(PendingDestination)
        case navigating(PendingDestination)
        /// Leg one ended at the stop; nothing is guided until the rider continues.
        case atStop(PendingDestination)
        case failed(PendingDestination, String)
        /// Out for a ride with no destination.
        case freeRide
    }

    struct FreeRide: Equatable {
        let id: RideID
        let startedAt: Date
        var metres = 0.0
        var hasUsableFix = false
    }

    /// A rider-visible route calculation during a ride (reroute or replacement).
    enum RouteOperationStatus: Equatable {
        case idle
        case preparing(RouteReason)
        case failed(RouteReason, String)
    }

    enum StartStatus: Equatable {
        case idle
        case checking
        case blocked(String)
    }

    /// Persisted switch for the synthetic replay (and UI tests via `-simulationMode YES`).
    private(set) var simulationMode: Bool
    private(set) var stage: RideStage = .choosing {
        didSet {
            if case .failed(let old, _) = oldValue, let item = old.inboxItem {
                switch stage {
                case .failed(let next, _) where next.inboxItem == item: break
                case .confirming(let next) where next.inboxItem == item: break
                default: if inbox.item(item)?.status == .accepted { inbox.setStatus(item, .pending) }
                }
            }
            if stage != .choosing { loop.cancel() }
            if isRiding || freeRide != nil {
                if mode == .live, customStatusEnabled {
                    customStatusEnabled = false
                    coordinator.phoneStatus = currentPhoneStatus()
                }
                autoRide.rideStarted()
            } else if stage == .choosing {
                autoRide.rideEnded()
                autoRide.resume()
            }
            switch stage {
            case .navigating, .freeRide: break
            default: roadAlerts.stop()
            }
            switch stage {
            case .confirming, .requesting, .preview: break
            default: startsWhenReady = false
            }
            if Self.showsDestinations(oldValue), !showsDestinations, linkMessage != nil { linkMessage = nil }
            if case .preview = stage { return }
            routeStyle.cancel()
            // Its question was about a route that is no longer open.
            heldPlace = nil
            if droppedPin != nil { droppedPin = nil }
        }
    }
    /// The list of places to go to is open, also behind the question about one of them.
    var showsDestinations: Bool { Self.showsDestinations(stage) }

    private static func showsDestinations(_ stage: RideStage) -> Bool {
        switch stage {
        case .choosing, .confirming: true
        default: false
        }
    }

    private(set) var intent: DashboardIntent = .clear(.noSession)
    private(set) var navigationState: NavigationState = .idle
    private(set) var recentFrames: [SentFrame] = []
    private(set) var diagnostics = DiagnosticsLog()
    private(set) var termsAccepted: Bool
    private(set) var favourites: FavouritesList
    /// What the rider picked: a layout's name or "off". Nil until they do.
    private var statusChoice: String?
    @ObservationIgnored private let provenStatusProfile: GeneralStatusProfile?
    /// Layout of the phone status packets; nil sends none. The default is known to suit only
    /// Bajaj's one-colour dashboards.
    var statusProfile: GeneralStatusProfile? {
        if let statusChoice { return GeneralStatusProfile(rawValue: statusChoice) }
        return bike.profile.id == .bajajOTC && !bike.hasColourScreen ? provenStatusProfile : nil
    }
    var selectedTab: Tab = .ride
    /// When the newest admitted position was measured; observable, unlike the provider's fix.
    private(set) var lastFixTime: Date?
    private(set) var routeOptions: [RouteOption] = []
    private(set) var selectedRouteID: RouteOption.ID?
    /// Latest accepted guidance, for the on-phone turn card.
    private(set) var guidance: NavigationSnapshot?
    /// The journey being ridden: itinerary, leg and preferences.
    private(set) var ride: RideContext?
    private(set) var freeRide: FreeRide?
    /// Why Just ride couldn't start.
    private(set) var freeRideMessage: String?
    @ObservationIgnored private var freeRideTotals = RideAccumulator()
    private(set) var routeOperation: RouteOperationStatus = .idle
    private(set) var startStatus: StartStatus = .idle
    private(set) var previewExpired = false
    private(set) var health = RideHealthEvaluator.evaluate(AppModel.idleHealthInput)
    private(set) var recoveryOffer: RecoveryOffer?
    let search = PlaceSearch()
    private(set) var places: SavedPlaces
    private(set) var plans: RidePlanList
    var stopSearch: StopSearch { stopSearcher.state }
    /// The saved route being previewed is joined at its nearest point.
    private(set) var joinsNearest = false
    /// Metres left out that way; nil when it makes no difference.
    private(set) var nearestSkips: Double?
    var twistySearch: TwistySearch { routeStyle.state }
    @ObservationIgnored let stopSearcher = StopSearchCoordinator()
    var linkMessage: String? {
        get { links.message }
        set { links.message = newValue }
    }
    @ObservationIgnored let links: IncomingLinkRouter
    var voiceEnabled: Bool {
        didSet {
            defaults.set(voiceEnabled, forKey: Self.voiceKey)
            voice.setEnabled(voiceEnabled)
            updateHealth()
        }
    }
    /// Off keeps the group's banners and map, without the voice.
    var speaksGroupNews: Bool {
        didSet { defaults.set(speaksGroupNews, forKey: Self.groupVoiceKey) }
    }
    var voiceStyle: VoiceStyle {
        didSet {
            defaults.set(voiceStyle.rawValue, forKey: Self.voiceStyleKey)
            voice.style = voiceStyle
        }
    }
    var headsetWake: HeadsetWake {
        didSet {
            defaults.set(headsetWake.rawValue, forKey: Self.headsetWakeKey)
            voice.wake = headsetWake
        }
    }
    var wakeLead: Duration {
        didSet {
            defaults.set(Int((wakeLead.seconds * 1_000).rounded()), forKey: Self.wakeLeadKey)
            voice.wakeLead = wakeLead
        }
    }
    /// The voice for spoken directions; nil for the best one installed.
    var voiceIdentifier: String? {
        didSet {
            defaults.set(voiceIdentifier, forKey: Self.voiceIdentifierKey)
            voice.voiceIdentifier = voiceIdentifier
        }
    }
    /// Applies to the next calculation of any kind, including reroutes of the current ride.
    var routePreferences: RoutePreferences {
        didSet {
            defaults.store(routePreferences, forKey: Self.routePreferencesKey)
            guard routePreferences != oldValue else { return }
            routeStyle.cancel()
            // A faster route on offer, and later legs already calculated, were for the old choices.
            monitor.dropCheck()
            monitor.withdrawOffer()
            if journeyStarted { fetchNextLeg() }
            // The route on screen is planned again once the rider has stopped tapping.
            if mode == .live, case .preview = stage { recalculate(after: max(.seconds(1), routeGate.cooldown)) }
        }
    }
    var looksForFasterRoutes: Bool {
        didSet {
            defaults.set(looksForFasterRoutes, forKey: Self.fasterKey)
            if !looksForFasterRoutes { monitor.withdrawOffer() }
            scheduleRouteCheck()
        }
    }
    var warnsOfBends: Bool {
        didSet {
            defaults.set(warnsOfBends, forKey: Self.bendsKey)
            if !warnsOfBends { monitor.hideBend(); updateCompanion() }
        }
    }
    /// Says when the way ahead has become slower, whether or not there is a way around it.
    var warnsOfTraffic: Bool {
        didSet {
            defaults.set(warnsOfTraffic, forKey: Self.trafficKey)
            if !warnsOfTraffic { dismissTrafficDelay() }
            scheduleRouteCheck()
        }
    }
    var weatherAlongRoute: Bool {
        didSet {
            defaults.set(weatherAlongRoute, forKey: Self.weatherKey)
            refreshWeather()
        }
    }
    /// An offer that isn't answered is taken. Off, it goes away instead.
    var switchesToFasterRoutes: Bool {
        didSet { defaults.set(switchesToFasterRoutes, forKey: Self.fasterSwitchKey) }
    }
    var zoomsWithSpeed: Bool {
        didSet {
            defaults.set(zoomsWithSpeed, forKey: Self.zoomKey)
            provider?.setZoomsWithSpeed(zoomsWithSpeed)
        }
    }
    var drivingSidePreference: DrivingSidePreference {
        didSet {
            defaults.set(drivingSidePreference.rawValue, forKey: Self.drivingSideKey)
            if oldValue.resolved() != activeDrivingSide { drivingSideChanged() }
        }
    }
    var activeDrivingSide: DrivingSide { drivingSidePreference.resolved() }
    /// History shows where each ride went to. Turning it off also forgets the names already kept.
    var keepsDestinations: Bool {
        didSet {
            defaults.set(keepsDestinations, forKey: Self.destinationsKey)
            if !keepsDestinations { forgetDestinations() }
        }
    }
    /// Fewer Live Activity updates and no map animations. Never changes GPS quality,
    /// freshness, rerouting or dashboard deadlines.
    var energySaving: Bool {
        didSet {
            defaults.set(energySaving, forKey: Self.energyKey)
            applyEnergyMode()
        }
    }
    /// Works like energy saving until the phone has cooled down, without touching the
    /// rider's own setting. The screen stays awake: turning it off would hide the turns.
    private(set) var isHot = false

    func thermalStateChanged(_ state: ProcessInfo.ThermalState) {
        let hot = state == .serious || state == .critical
        guard hot != isHot else { return }
        isHot = hot
        record(.heat(hot: hot))
        applyEnergyMode()
        updateHealth()
    }

    /// Bench testing: replace the phone's real values in the status packet.
    var customStatusEnabled = false
    var customVolume = 5
    var customBatteryBars = 3
    var customSignal = 4
    var customRawBytes = ""
    var customRawBytesError: String? {
        GeneralStatusEncoder.parseOverrides(customRawBytes) == nil
            ? "Use offset=value pairs, e.g. 13=2, 17=0x01" : nil
    }

    let bike: BikeConnection
    let console: BluetoothConsole
    let checklist: ManualChecklist
    let routeGate: RouteRequestGate
    let provider: LiveNavigationProvider?
    let voice: VoiceGuide
    let recovery: RecoveryStore
    let inbox: IncomingInbox
    let history: RideHistoryStore
    let garage: GarageStore
    let garageReminders: GarageReminders
    let vault: DocumentVault
    var viewingVaultDocument = false
    let tracks: RideTrackStore
    let setup: BikeSetupModel
    let routes: RouteLibrary
    let parked: ParkedBikeStore
    let group: GroupRide
    let hazardPacks: HazardPackStore
    let roadAlerts: RoadAlerts
    @ObservationIgnored var loopDirections: ((Coordinate) -> (any DirectionsClient)?)?
    let crashWatch: CrashWatch
    let crashEmergency: CrashEmergencyStore
    @ObservationIgnored private let connectivity: Connectivity
    @ObservationIgnored private let networkBars: @MainActor () -> Int
    @ObservationIgnored private var heatChanged: NotificationToken?
    @ObservationIgnored private var memoryLow: NotificationToken?
    @ObservationIgnored private var protectedDataAvailable: NotificationToken?
    @ObservationIgnored private let publishWidgets: @MainActor (WidgetSnapshot) -> Bool
    @ObservationIgnored private var published: WidgetSnapshot?
    /// A widget asked for a ride without a destination; the rider still has to say yes.
    var asksAboutFreeRide = false
    var asksForFreeRideLocation = false
    @ObservationIgnored let heldRoutes: HeldRoutes
    /// Nil in a build without the routing library.
    let onDeviceRouter: OnDeviceRouter?
    /// Offline maps, and the routing tiles that come with them.
    let packs: OfflinePackStore
    let offlineMap: OfflineMapController
    @ObservationIgnored private var legRequest: UUID?
    @ObservationIgnored private var legTimer: TimerToken?
    @ObservationIgnored private var signalRetry: TimerToken?
    @ObservationIgnored private var offlineReplan: TimerToken?
    var fasterRoute: FasterRouteOffer? { monitor.fasterRoute }
    var bend: SharpBend? { monitor.bend }
    var trafficDelay: Int? { monitor.trafficDelay }
    let weather: RouteWeather
    let loop: LoopCoordinator
    let routeStyle: RouteStyleCoordinator
    let companion: CompanionCoordinator
    @ObservationIgnored private let watchCoordinator: WatchCoordinator?
    @ObservationIgnored private let monitor: RouteMonitor
    /// Buttons on the handlebar: a remote's, or a dashboard's that passes them on.
    let handlebar: HandlebarCoordinator
    /// The last route failure was only a missing connection, Apple's limit, or no road from there, so it may be tried again.
    @ObservationIgnored private var failedForNow = false
    /// Nothing got round a blocked road; from somewhere else something may.
    @ObservationIgnored private var failedForBlock = false
    /// Roads the rider said can't be ridden, until the ride ends.
    private(set) var blocked: [BlockedRoad] = []
    @ObservationIgnored private var blockedFromLockScreenAt: MonotonicInstant?
    /// A place held on the map while a route is open; the rider says what to do with it.
    var droppedPin: DroppedPin?
    /// Asked for by voice: ride as soon as the route is there.
    @ObservationIgnored var startsWhenReady = false
    @ObservationIgnored private var heldPlace: Coordinate?
    @ObservationIgnored private var heldPlaceTimer: TimerToken?
    var showingGroup = false
    private(set) var showingHazardPicker = false
    @ObservationIgnored private var hazardPickerTimer: TimerToken?
    /// The map is keeping everyone in the group in view.
    private(set) var mapShowsGroup = false
    /// What happened to the last GPX file opened.
    private(set) var routeMessage: String?
    /// The way to a saved route when there are no directions to it: previewed or being ridden.
    private(set) var routeApproach: RouteApproach?
    @ObservationIgnored private var lastRideFix: MonotonicInstant?
    /// Runs once the group sheet has closed; two sheets can't be up at once.
    @ObservationIgnored private var afterGroupSheet: (() -> Void)?
    @ObservationIgnored private var approachAnnounced = false
    /// The previewed route is about to be replaced, so it can't be started any more.
    private(set) var recalculation: TimerToken?
    var locatingParkedBike: Bool { parker.isLocating }

    @ObservationIgnored let clock: RideClock
    @ObservationIgnored private let timers: RideTimers
    @ObservationIgnored let coordinator: SessionCoordinator
    @ObservationIgnored private var positionLostAt: MonotonicInstant?
    @ObservationIgnored private var saidPositionLost = false
    private static let lostPositionNotice: Duration = .seconds(10)
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let locationManager = CLLocationManager()
    /// Injectable for tests; reads the app's Core Location authorisation.
    @ObservationIgnored lazy var locationAuthorization: () -> CLAuthorizationStatus = { [locationManager] in locationManager.authorizationStatus }
    var locationServicesEnabled: Bool?
    @ObservationIgnored var locationServicesRefreshID = UUID()
    @ObservationIgnored var locationServicesAreEnabled: @Sendable () -> Bool = { CLLocationManager.locationServicesEnabled() }
    @ObservationIgnored lazy var locationAccuracyAuthorization: () -> CLAccuracyAuthorization = { [locationManager] in
        locationManager.accuracyAuthorization
    }
    /// Injectable for tests.
    @ObservationIgnored var isInBackground: () -> Bool = { UIApplication.shared.applicationState == .background }
    @ObservationIgnored lazy var askForAlwaysLocation: () -> Void = { [locationManager] in locationManager.requestAlwaysAuthorization() }
    @ObservationIgnored lazy var askForLocation: () -> Void = { [weak self, locationManager, locationAnswer] in
        locationAnswer.onAnswer = { self?.locationAnswered() }
        locationManager.delegate = locationAnswer
        locationManager.requestWhenInUseAuthorization()
    }
    @ObservationIgnored private let locationAnswer = LocationAnswer()
    /// What the rider asked for before iOS asked about location, while it is still wanted.
    @ObservationIgnored private var waitingForLocation: (isWanted: () -> Bool, resume: () -> Void)?
    /// Injectable for tests; the first place Apple Maps finds by this name.
    @ObservationIgnored var lookUpPlace: (String) async -> Favourite? = { await PlaceSearch.first($0) }
    /// Injectable for tests; asks Apple what is at a point.
    @ObservationIgnored var namePlace: (Coordinate) async -> String? = { await PlaceNamer.name($0) }
    @ObservationIgnored private var fixture: FixtureNavigationSource?
    @ObservationIgnored private var lastLinkSummary: DiagnosticsLog.LinkSummary?
    @ObservationIgnored let liveActivity: RideLiveActivity
    @ObservationIgnored private let calls: CallStateSource
    @ObservationIgnored private let parker: ParkedBikeCoordinator
    let autoRide: AutoRide
    @ObservationIgnored private var bikeWasReady = false
    @ObservationIgnored private var callInProgress = false
    @ObservationIgnored private var consoleHoldsStatus = false
    /// The call stays on the dashboard at least this long after it starts ringing.
    static let callHoldMinimum: Duration = .seconds(15)
    @ObservationIgnored private var callHoldUntil: MonotonicInstant?
    @ObservationIgnored private var callHoldTimer: TimerToken?
    @ObservationIgnored private var wake: TimerToken?
    @ObservationIgnored private var wakeAt: MonotonicInstant?
    @ObservationIgnored private var rideStartedAt: Date?
    @ObservationIgnored private var arrivalFinalized = false
    @ObservationIgnored private var arrivalTimer: TimerToken?
    private struct PendingTrackFix {
        let measuredAt: MonotonicInstant
        let expiresAt: MonotonicInstant
        let timestamp: Date
        let session: SessionID
        let generation: RouteGeneration
    }
    @ObservationIgnored private var pendingTrackFix: PendingTrackFix?
    /// A journey was started (or restored at its stop) and hasn't been finished yet, even
    /// while the screen shows the next leg's calculation or preview.
    @ObservationIgnored private var journeyStarted = false

    private struct Refusal: Error { let message: String }

    /// The one calculation in flight. Its gate ticket is released exactly once,
    /// whichever comes first: the answer, the 30-second deadline, Cancel or Stop.
    private struct Operation {
        let id: UUID
        /// Nil while it waits for its turn, which comes with `turn`.
        var ticket: RouteTicket?
        var turn: TimerToken?
        let reason: RouteReason
        let context: RideContext
        let session: SessionID
        let sourceSession: SessionID?
        let generation: RouteGeneration
        let pending: PendingDestination
        let deadline: TimerToken
        /// Nobody asked for it, so if it fails nothing is said and the ride goes on as it was.
        var quiet = false
    }

    /// A calculated route awaiting Start (initial, recovery or next leg). No authority until committed.
    private struct Proposal {
        let handle: PreparedRouteHandle
        let reason: RouteReason
        let context: RideContext
        let session: SessionID
        let expiry: TimerToken
        let savedEarlier: Bool
    }

    @ObservationIgnored private var operation: Operation?
    @ObservationIgnored private var proposal: Proposal?
    var routingIsOnline: Bool { connectivity.isOnline }
    var hasArrived: Bool { arrivalFinalized }
    var companionScope: (session: SessionID?, generation: RouteGeneration) { (coordinator.session, coordinator.generation) }
    var carPlayTimers: RideTimers { timers }
    var preparedPreview: (handle: PreparedRouteHandle, context: RideContext)? {
        proposal.map { ($0.handle, $0.context) }
    }

    /// Counted for the energy measurements in Diagnostics.
    private(set) var counters = EnergyCounters()

    struct EnergyCounters: Equatable {
        var wakes = 0
        var snapshots = 0
        var startedAt = Date()
    }

    struct SentFrame: Identifiable {
        let id = UUID()
        let summary: TbtFrameSummary
    }

    static let operationDeadline: Duration = .seconds(30)
    static let previewLifetime: Duration = .seconds(120)
    /// Long enough to find somewhere to park.
    static let guidanceAfterArrival: Duration = .seconds(600)
    static let routeCheckInterval: Duration = .seconds(300)
    /// After an offer that wasn't taken.
    static let fasterPause: Duration = .seconds(900)
    /// A ghat road has a bend every few seconds; the screen shows them all.
    static let bendVoicePause: Duration = .seconds(20)
    static let trafficDelayLifetime: Duration = .seconds(60)
    static let fasterOfferLifetime: Duration = .seconds(60)
    /// Time to cancel before an unanswered offer is taken.
    static let fasterSwitchDelay: Duration = .seconds(30)
    /// Anything shorter was started by mistake and isn't kept.
    static let shortestKeptRide: TimeInterval = 60
    /// Smallest gap between wakes, so an overdue deadline can never spin.
    static let minimumWake: Duration = .milliseconds(20)
    static let fixtureTick: Duration = .milliseconds(200)

    private static let favouritesKey = "favourites"
    private static let statusProfileKey = "statusProfile"
    private static let simulationKey = "simulationMode"
    private static let placesKey = "savedPlaces"
    private static let plansKey = "ridePlans"
    private static let voiceKey = "voiceGuidance"
    private static let groupVoiceKey = "speaksGroupNews"
    private static let voiceStyleKey = "voiceStyle"
    private static let chimeKey = "chimesBeforeDirections"
    private static let headsetWakeKey = "headsetWake"
    private static let wakeLeadKey = "headsetWakeLeadMilliseconds"
    private static let voiceIdentifierKey = "voiceIdentifier"
    private static let routePreferencesKey = "routePreferences"
    private static let energyKey = "energySaving"
    private static let onboardingKey = "hasCompletedOnboarding"
    private static let destinationsKey = "keepsDestinations"
    private static let zoomKey = "zoomsWithSpeed"
    private static let drivingSideKey = "drivingSide"
    private static let fasterKey = "looksForFasterRoutes"
    private static let bendsKey = "warnsOfBends"
    private static let trafficKey = "warnsOfTraffic"
    private static let weatherKey = "weatherAlongRoute"
    private static let fasterSwitchKey = "switchesToFasterRoutes"

    init(configuration: AppConfiguration = .load(), defaults: UserDefaults = .standard,
         provider injected: LiveNavigationProvider? = nil, dependencies: AppDependencies? = nil) {
        let deps = dependencies ?? .live()
        let clock = deps.clock
        let coordinator = SessionCoordinator(clock: clock)
        self.clock = clock
        let companion = CompanionCoordinator()
        self.companion = companion
        timers = deps.timers
        self.coordinator = coordinator
        self.defaults = defaults
        calls = deps.calls
        liveActivity = RideLiveActivity(enabled: deps.liveActivities, sink: deps.activitySink, timers: deps.timers,
                                        now: { clock.wallNow })
        bike = BikeConnection(coordinator: coordinator, clock: clock, timers: deps.timers, defaults: defaults,
                              startRadio: deps.startBluetooth, waitsForRider: deps.bluetoothWaits, radio: deps.radio)
        console = BluetoothConsole(bike: bike, timers: deps.timers)
        checklist = ManualChecklist(defaults: defaults)
        routeGate = RouteRequestGate(
            policy: configuration.liveRoutePolicy,
            store: UserDefaultsUsageCounterStore(defaults: defaults),
            clock: clock
        )
        let now = clock.wallNow
        recovery = RecoveryStore(directory: deps.storage, defaults: defaults)
        inbox = IncomingInbox(directory: deps.storage, now: now)
        links = IncomingLinkRouter(inbox: inbox, clock: clock, timers: deps.timers)
        history = RideHistoryStore(directory: deps.storage, now: now, defaults: defaults)
        garage = GarageStore(directory: deps.storage, now: now, defaults: defaults)
        garageReminders = GarageReminders(store: garage, scheduler: deps.reminderScheduler, defaults: defaults)
        let expiryReminders = VaultExpiryReminders(scheduler: deps.reminderScheduler, defaults: defaults, now: { clock.wallNow })
        vault = DocumentVault(directory: deps.storage, keys: deps.vaultKeys, timers: deps.timers, reminders: expiryReminders)
        tracks = RideTrackStore(directory: deps.storage, defaults: defaults)
        routes = RouteLibrary(directory: deps.storage)
        parked = ParkedBikeStore(directory: deps.storage, defaults: defaults)
        parker = ParkedBikeCoordinator(store: parked, locator: deps.parking, clock: clock)
        autoRide = AutoRide(defaults: defaults, clock: clock, timers: deps.timers, notices: deps.autoRideNotices)
        hazardPacks = HazardPackStore(directory: deps.storage)
        connectivity = deps.connectivity
        onDeviceRouter = deps.onDeviceRouter
        packs = deps.packs ?? OfflinePackStore(directory: deps.storage, defaults: defaults)
        offlineMap = OfflineMapController(packs: deps.mapPacks ?? packs, timers: deps.timers, isOnline: { deps.connectivity.isOnline },
                                          forced: Self.offlineMapFixture(defaults, storage: deps.storage), makeSurface: deps.makeMapSurface ?? OfflineMapController.mapLibre)
        networkBars = deps.networkBars
        publishWidgets = deps.publishWidgets
        heldRoutes = HeldRoutes(directory: deps.storage, clock: clock)
        let rideGroup = GroupRide(relayHost: configuration.groupRelayHost, transport: deps.groupTransport(), clock: clock,
                                  timers: deps.timers, storage: deps.storage, defaults: defaults)
        group = rideGroup
        let crash = CrashWatch(clock: clock, timers: deps.timers, motion: deps.crashMotion ?? NoCrashMotion(),
                               notifications: deps.crashNotifications ?? NoCrashNotifications(), alarm: deps.crashAlarm ?? NoCrashAlarm(),
                               defaults: defaults, sendHelp: { [weak rideGroup] in
                                   guard let rideGroup, let rider = rideGroup.membership?.rider else { return nil }
                                   return rideGroup.say(.help, for: rider) ? rider : nil
                               }, sendAllGood: { [weak rideGroup] rider in _ = rideGroup?.say(.allGood, for: rider) })
        crashWatch = crash
        watchCoordinator = deps.watchLink.map { WatchCoordinator(companion: companion, clock: clock, crash: crash, link: $0) }
        crashEmergency = CrashEmergencyStore(directory: deps.storage)
        let info = Bundle.main.infoDictionary ?? [:]
        setup = BikeSetupModel(directory: deps.storage,
                               appVersion: "\(info["CFBundleShortVersionString"] as? String ?? "?") (\(info["CFBundleVersion"] as? String ?? "?"))")
        favourites = defaults.data(forKey: Self.favouritesKey)
            .flatMap { try? JSONDecoder().decode(FavouritesList.self, from: $0) } ?? FavouritesList()
        statusChoice = defaults.string(forKey: Self.statusProfileKey)
        provenStatusProfile = configuration.provenStatusProfile
        places = defaults.data(forKey: Self.placesKey)
            .flatMap { try? JSONDecoder().decode(SavedPlaces.self, from: $0) } ?? SavedPlaces()
        plans = defaults.data(forKey: Self.plansKey)
            .flatMap { try? JSONDecoder().decode(RidePlanList.self, from: $0) } ?? RidePlanList()
        voiceEnabled = defaults.object(forKey: Self.voiceKey) as? Bool ?? true
        speaksGroupNews = defaults.object(forKey: Self.groupVoiceKey) as? Bool ?? true
        let style = defaults.string(forKey: Self.voiceStyleKey).flatMap(VoiceStyle.init(rawValue:)) ?? .detailed
        voiceStyle = style
        voice = VoiceGuide(speech: deps.speech, audio: deps.audio, style: style)
        roadAlerts = RoadAlerts(store: hazardPacks, defaults: defaults, clock: clock, timers: deps.timers,
                                voice: voice, now: { .now }, query: deps.roadAlertQuery)
        monitor = RouteMonitor(clock: clock, timers: deps.timers, voice: voice)
        handlebar = HandlebarCoordinator(clock: clock, timers: deps.timers, defaults: defaults)
        loop = LoopCoordinator(timers: deps.timers)
        loopDirections = { [onDeviceRouter] in onDeviceRouter?.covers($0, $0) == true ? onDeviceRouter.map(OnDeviceDirectionsClient.init) : nil }
        routeStyle = RouteStyleCoordinator(timers: deps.timers)
        weather = RouteWeather(host: configuration.weatherHost, client: deps.weatherClient, clock: clock,
                               timers: deps.timers, voice: voice)
        let chosenVoice = defaults.string(forKey: Self.voiceIdentifierKey)
        voiceIdentifier = chosenVoice
        voice.voiceIdentifier = chosenVoice
        let wake = defaults.string(forKey: Self.headsetWakeKey).flatMap(HeadsetWake.init(rawValue:))
            ?? ((defaults.object(forKey: Self.chimeKey) as? Bool ?? true) ? .chime : .off)
        headsetWake = wake
        voice.wake = wake
        let savedLead = defaults.integer(forKey: Self.wakeLeadKey)
        let lead: Duration = .milliseconds([200, 300, 600].contains(savedLead) ? savedLead : 600)
        wakeLead = lead
        voice.wakeLead = lead
        routePreferences = defaults.data(forKey: Self.routePreferencesKey)
            .flatMap { try? JSONDecoder().decode(RoutePreferences.self, from: $0) } ?? RoutePreferences()
        energySaving = defaults.bool(forKey: Self.energyKey)
        keepsDestinations = defaults.object(forKey: Self.destinationsKey) as? Bool ?? true
        zoomsWithSpeed = defaults.object(forKey: Self.zoomKey) as? Bool ?? true
        drivingSidePreference = defaults.string(forKey: Self.drivingSideKey).flatMap(DrivingSidePreference.init(rawValue:)) ?? .automatic
        looksForFasterRoutes = defaults.object(forKey: Self.fasterKey) as? Bool ?? true
        warnsOfBends = defaults.object(forKey: Self.bendsKey) as? Bool ?? true
        warnsOfTraffic = defaults.object(forKey: Self.trafficKey) as? Bool ?? true
        weatherAlongRoute = defaults.bool(forKey: Self.weatherKey)
        switchesToFasterRoutes = defaults.object(forKey: Self.fasterSwitchKey) as? Bool ?? true
        UIDevice.current.isBatteryMonitoringEnabled = true

        provider = injected ?? Self.makeProvider(configuration, clock: clock, timers: deps.timers, connectivity: deps.connectivity, router: deps.onDeviceRouter)
        simulationMode = provider == nil || defaults.bool(forKey: Self.simulationKey)
        termsAccepted = provider?.termsAccepted ?? true

        coordinator.onIntentChange = { [weak self] intent in
            guard let self else { return }
            self.intent = intent
            record(.dashboard(.init(intent)))
            if case .guidance(_, let frame) = intent, let summary = TbtFrameSummary(frame: frame) {
                recentFrames.insert(SentFrame(summary: summary), at: 0)
                if recentFrames.count > 20 { recentFrames.removeLast() }
            }
        }
        coordinator.onActivity = { [weak self] in self?.scheduleWake() }
        coordinator.statusProfile = statusProfile
        provider?.setZoomsWithSpeed(zoomsWithSpeed)
        provider?.setDrivingSide(activeDrivingSide)
        provider?.onSnapshot = { [weak self] in self?.receive($0) }
        provider?.onPreviewRouteSelection = { [weak self] handle, option in
            self?.selectPreviewRoute(handle, option: option)
        }
        provider?.onGroupViewChange = { [weak self] in self?.mapShowsGroup = $0 }
        provider?.onLongPress = { [weak self] coordinate in
            self?.pickOnMap(coordinate)
        }
        provider?.onRerouteNeeded = { [weak self] in self?.requestReroute(.offRoute) }
        provider?.onFix = { [weak self] fix in
            guard let self else { return }
            crashWatch.receive(fix)
            pendingTrackFix = nil
            noteGap(before: fix)
            lastFixTime = fix.sample.timestamp
            parker.moved(to: fix.sample)
            autoRide.rode(fix.sample)
            history.add(fix.fix, now: clock.wallNow)
            let now = clock.wallNow
            if mayBeMoving {
                garageReminders.beginRide()
                garage.add(fix.fix, now: now, connectedBikeID: bike.state.isReady ? bike.rememberedBikeID : nil)
            }
            if freeRide != nil {
                freeRideTotals.add(fix.fix)
                freeRide?.metres = freeRideTotals.estimatedMetres
                if let startedAt = freeRide?.startedAt, fix.sample.timestamp >= startedAt,
                   (0...RideHealthEvaluator.maxGuidanceAccuracy).contains(fix.sample.horizontalAccuracy),
                   clock.now >= fix.measuredAt, clock.now < fix.expiresAt {
                    freeRide?.hasUsableFix = true
                }
                tracks.add(fix.sample, now: now)
                liveActivity.updateFree(metres: freeRideTotals.estimatedMetres, recording: isRecording)
            }
            if mode == .live, journeyStarted, isRiding, !arrivalFinalized,
               let session = coordinator.session,
               tracks.add(fix.sample, now: now, awaitingNavigation: true) {
                pendingTrackFix = PendingTrackFix(measuredAt: fix.measuredAt, expiresAt: fix.expiresAt,
                                                  timestamp: fix.sample.timestamp,
                                                  session: session, generation: coordinator.generation)
            }
            if mode == .live, isRiding, var current = guidance, current.state == .active,
               current.session == coordinator.session, current.generation == coordinator.generation,
               !guidancePositionIsEligible(fix, measured: fix.measuredAt) {
                current.observedAt = clock.now
                current.measurementAt = fix.measuredAt
                current.step = nil
                current.followingStep = nil
                current.remainingMetres = nil
                current.remainingSeconds = nil
                current.destinationETA = nil
                receive(current)
            }
            updateHealth()
            updateCompanion()
            scheduleWake()
        }
        // After the directions, which would cut a warning that has just begun.
        provider?.onFixHandled = { [weak self] fix in
            guard let self, mode == .live, (isRiding && !arrivalFinalized) || freeRide != nil else { return }
            roadAlerts.moved(to: fix.sample, route: progressOnRoute)
            refreshFasterOffer()
        }
        group.onSharingChange = { [weak self] on in
            guard let self else { return }
            if on { describeRide(inGroup: true) }
            if !on { closeHazardPicker() }
            provider?.sharePositions(with: on ? { [weak self] in self?.group.moved(to: $0) } : nil)
        }
        garage.onChange = { [weak self] in
            guard let self else { return }
            garageReminders.refreshSoon(now: clock.wallNow)
        }
        garageReminders.refreshSoon(now: clock.wallNow)
        group.onMapChange = { [weak self] in
            guard let self else { return }
            provider?.showGroup(group.markers, meeting: group.meetingPoint?.at)
            provider?.showHazards(group.roster.hazards)
        }
        group.progressOnRoute = { [weak self] in self?.progressOnRoute }
        group.onUrgentCallsChanged = { [weak self] in self?.updateCompanion(); self?.refreshFasterOffer() }
        crashWatch.onAlarmChange = { [weak self] in self?.voice.setCrashAlarmActive($0) }
        crashWatch.onChange = { [weak self] in self?.updateCrashPresentation(); self?.refreshFasterOffer() }
        group.routeProgress = { [weak self] in self?.provider?.riddenLine }
        group.savesEnergy = { [weak self] in self.map { $0.energySaving || $0.isHot } ?? false }
        group.arrivalPlaces = { [weak self] in
            guard let ride = self?.ride else { return [] }
            let stops = ride.phase == .atStop ? Array(ride.itinerary.stops.dropFirst()) : ride.itinerary.stops
            return stops.map { .init(at: $0.coordinate, label: FavouritesList.normalised($0.label, fallback: $0.coordinate)) }
        }
        group.speak = { [weak self] line, importance, relevant in
            guard let self, speaksGroupNews else { return }
            voice.announce(line, importance: importance, whileRelevant: relevant)
        }
        weather.isOnRoute = { [weak self] in self?.guidance.map { $0.state == .active } ?? true }
        weather.canSpeak = { [weak self] in
            guard let self else { return false }
            return voiceEnabled && voiceStyle != .essential && voice.holds.isEmpty
        }
        if dependencies == nil {
            heatChanged = NotificationToken(ProcessInfo.thermalStateDidChangeNotification) { [weak self] _ in
                MainActor.assumeIsolated { self?.thermalStateChanged(ProcessInfo.processInfo.thermalState) }
            }
            protectedDataAvailable = NotificationToken(UIApplication.protectedDataDidBecomeAvailableNotification) { [weak self] _ in
                MainActor.assumeIsolated { self?.storageBecameAvailable() }
            }
            isHot = [.serious, .critical].contains(ProcessInfo.processInfo.thermalState)
        }
        if onDeviceRouter != nil {
            memoryLow = NotificationToken(UIApplication.didReceiveMemoryWarningNotification) { [weak self] _ in
                MainActor.assumeIsolated { self?.onDeviceRouter?.release() }
            }
        }
        if !keepsDestinations { forgetDestinations() }
        parked.onChange = { [weak self] in self?.updateWidgets() }
        updateWidgets()
        console.host = self
        setup.host = self
        bike.onWriteEvent = { [weak self] in
            self?.record(.write(.init($0)))
            self?.setup.linkSpoke()
        }
        bike.onWriteAnswered = { [weak self] milliseconds in
            guard let self else { return }
            diagnostics.recordWrite(milliseconds: milliseconds, at: self.clock.now)
        }
        handlebar.isOnRide = { [weak self] in self?.takesHandlebarPresses ?? false }
        handlebar.onAction = { [weak self] in self?.perform($0, isRepeat: $1) }
        bike.onButton = { [weak self] in self?.handlebar.dashboard($0) }
        group.onConnection = { [weak self] state, code in
            self?.record(.group(code.map { .closed(code: $0) } ?? {
                switch state {
                case .connecting: .connecting
                case .online: .online
                case .offline: .offline
                }
            }()))
        }
        bike.onStateChange = { [weak self] _ in self?.linkChanged() }
        bike.beforeOpening = { [weak self] in self?.matchStatusProfile() }
        calls.onChange = { [weak self] in self?.callChanged($0, anotherBegan: $1) }
        voice.setEnabled(voiceEnabled)
        voice.onHoldChange = { [weak self] in self?.updateHealth() }
        callChanged(calls.callInProgress, anotherBegan: false)
        applyEnergyMode()
        liveActivity.endOrphans()
        monitor.onCheckDue = { [weak self] in self?.checkRoute() }
        monitor.onOfferUnanswered = { [weak self] in self?.fasterOfferUnanswered() }
        monitor.onDiscard = { [weak self] in self?.provider?.discardPrepared($0) }
        weather.onRefresh = { [weak self] in self?.refreshWeather() }
        weather.onForecastsChanged = { [weak self] in self?.updateCompanion() }
        weather.namePlace = { [weak self] place in await self?.namePlace(place) }
        links.staysOnScreen = { [weak self] in self?.showsDestinations ?? true }
        links.canOpen = { [weak self] in self.map { $0.stage == .choosing || $0.isFailed } ?? false }
        links.isRiding = { [weak self] in self?.isRiding ?? false }
        links.opensGroup = { [weak self] in self?.openGroupLink($0) ?? false }
        links.onOpen = { [weak self] item, coordinate in
            self?.selectedTab = .ride
            self?.propose(coordinate, label: item.label, provenance: .shared, inboxItem: item.id)
        }
        parker.authorization = { [weak self] in self?.locationAuthorization() ?? .notDetermined }
        parker.isInBackground = { [weak self] in self?.isInBackground() ?? false }
        autoRide.mayLocate = { [weak self] in
            guard let self else { return false }
            return switch locationAuthorization() {
            case .authorizedAlways: true
            case .authorizedWhenInUse: !isInBackground()
            default: false
            }
        }
        autoRide.canStart = { [weak self] in
            guard let self else { return false }
            return stage == .choosing && mode == .live && recoveryOffer == nil && !recovery.isUnavailable
                && locationAccuracyAuthorization() == .fullAccuracy && locationAccessProblem() == nil
        }
        autoRide.isRiding = { [weak self] in self.map { $0.isRiding || $0.freeRide != nil } ?? false }
        autoRide.start = { [weak self] in
            self?.startFreeRide()
            return self?.freeRide != nil
        }
        // Ending also leaves the group, and a fallen bike loses its link and stands still too.
        autoRide.canEnd = { [weak self] in
            guard let self else { return false }
            return !group.isActive && crashWatch.incident == nil
        }
        autoRide.end = { [weak self] in if self?.freeRide != nil { self?.stopNavigation() } }
        recovery.onDiscard = { [weak self] in self?.heldRoutes.deleteFile() }
        connectivity.onChange = { [weak self] in self?.connectivityChanged(online: $0) }
        provider?.isOffline = { [connectivity, onDeviceRouter] in !connectivity.isOnline && !(onDeviceRouter?.canAnswer ?? false) }
        packs.catalogueAddress = AppConfiguration.packCatalogue(configured: configuration.packCatalogue, override: defaults.string(forKey: "packCatalogueURL"))
        packs.network = packNetwork
        offlineMap.isInBackground = { [weak self] in self?.isInBackground() ?? false }
        packs.isMapFileOpen = { [offlineMap] in offlineMap.hasOpened($0) }
        provider?.onOfflineSceneChange = { [offlineMap] in offlineMap.show($0) }
        offlineMap.onLongPress = { [weak self] in self?.pickOnMap($0) }
        offlineMap.onRiderMovedMap = { [weak self] in self?.provider?.mapMovedByRider() }
        offlineMap.onShownChange = { [weak self] in if $0 { self?.replanOnceAllowed() } }
        showsOfflineMap = { [offlineMap] in offlineMap.wouldShow }
        packs.start()
        lookForInterruptedRide()
        record(.appLaunched(live: mode == .live))
        if provider?.termsAccepted == true { acceptTerms() }
        updateHealth()
        scheduleWake()
    }

    private static func makeProvider(_ configuration: AppConfiguration, clock: RideClock,
                                     timers: RideTimers, connectivity: Connectivity, router: OnDeviceRouter?) -> LiveNavigationProvider? {
        switch configuration.navigationProvider {
        case .apple:
            guard let router else { return AppleNavigationProvider(clock: clock, timers: timers) }
            func client(_ mode: FallbackDirectionsClient.Mode) -> DirectionsClient {
                FallbackDirectionsClient(online: MapKitDirectionsClient(), onDevice: OnDeviceDirectionsClient(router: router), mode: mode, timers: timers,
                                         isOnline: { connectivity.isOnline }, canAnswer: { router.canAnswer }, covers: { router.covers($0.origin, $0.destination) })
            }
            // Later legs are fetched ahead from Apple only; without signal the phone works one out when it is needed. The
            // regular check of the route is about traffic, which the phone knows nothing of.
            return AppleNavigationProvider(clock: clock, timers: timers, directions: client(.onFailure), checkDirections: client(.offlineOnly))
        case .google:
            #if canImport(GoogleNavigation)
            if case .metered = configuration.liveRoutePolicy, let key = configuration.googleAPIKey,
               GoogleNavigationController.provideKeyOnce(key) {
                return GoogleNavigationController(clock: clock)
            }
            #endif
            return nil
        }
    }

    var mode: Mode { simulationMode ? .simulation : .live }

    /// Only between rides, so a running session never changes source.
    func setSimulationMode(_ on: Bool) {
        guard stage == .choosing, provider != nil || on, !group.isActive else { return }
        simulationMode = on
        defaults.set(on, forKey: Self.simulationKey)
        if on { weather.pause() }
    }

    /// Why test frames and the console are refused right now, in the rider's words.
    var diagnosticsLockReason: String? {
        switch stage {
        case .requesting: return "A route is being calculated on the Ride tab."
        case .preview: return "A route is open on the Ride tab (Choose a route)."
        case .navigating: return "A ride is in progress on the Ride tab."
        case .atStop: return "A ride is paused at its stop on the Ride tab."
        case .freeRide: return "A ride is in progress on the Ride tab."
        case .choosing, .confirming, .failed:
            return navigationState == .active || navigationState == .rerouting ? "Navigation is still active." : nil
        }
    }

    var diagnosticsLocked: Bool { diagnosticsLockReason != nil }

    /// A real ride is under way. Whether it stands still can't be told: an old or missing position proves nothing.
    var mayBeMoving: Bool { mode == .live && (isRiding && !arrivalFinalized || freeRide != nil) }

    #if DEBUG
    var diagnosticFrameIsShowing: Bool {
        _ = counters.wakes
        return coordinator.isShowingDiagnosticFrame
    }
    #endif

    var dashboardDelivery: DashboardDelivery { coordinator.delivery }

    /// Closes an open route or ends the ride so the bench tools can be used.
    func endRideForDiagnostics() {
        stopNavigation()
    }

    // MARK: First launch

    /// Not for someone who used the app before these screens existed.
    var needsOnboarding: Bool {
        !defaults.bool(forKey: Self.onboardingKey) && locationAuthorization() == .notDetermined && favourites.items.isEmpty
            && bike.rememberedBikeID == nil
    }

    func finishOnboarding() {
        defaults.set(true, forKey: Self.onboardingKey)
    }

    // MARK: Destination flow

    /// Long-press, favourite and pasted destinations all enter here and share the
    /// same confirmation and request gate.
    func propose(_ coordinate: Coordinate, label: String = "", provenance: DestinationProvenance = .manual,
                 inboxItem: UUID? = nil) {
        guard stage == .choosing || isFailed else { return }
        stage = .confirming(PendingDestination(coordinate: coordinate, label: label, provenance: provenance,
                                               inboxItem: inboxItem))
    }

    /// A long press: a destination while choosing one, a possible stop while a route is open.
    /// Ignored on a ride, where a glove resting on the screen would do it.
    private func pickOnMap(_ place: Coordinate) {
        switch stage {
        case .choosing:
            propose(place, provenance: .mapSelection)
        case .preview where mode == .simulation || proposal?.reason == .initial:
            // The question can't change its title once it is up, so the name gets a moment to arrive.
            heldPlace = place
            heldPlaceTimer?.cancel()
            heldPlaceTimer = timers.schedule(after: .seconds(1)) { [weak self] in self?.askAboutHeldPlace(place) }
        default:
            return
        }
        Task { [weak self] in
            guard let self, let name = await namePlace(place), !name.isEmpty else { return }
            if case .confirming(var pending) = stage, pending.coordinate == place, pending.label.isEmpty {
                pending.label = name
                stage = .confirming(pending)
            } else if droppedPin?.coordinate == place {
                droppedPin?.label = name
            } else {
                askAboutHeldPlace(place, name: name)
            }
        }
    }

    private func askAboutHeldPlace(_ place: Coordinate, name: String = "") {
        guard heldPlace == place else { return }
        heldPlace = nil
        droppedPin = DroppedPin(coordinate: place, label: name)
    }

    func rideToDroppedPin() {
        guard let pin = droppedPin, case .preview = stage else { return }
        droppedPin = nil
        cancelPreview()
        propose(pin.coordinate, label: pin.label, provenance: .mapSelection)
    }

    func addDroppedPinAsStop() {
        guard let pin = droppedPin, canSuggestStops, let proposal, let selectedRouteID else { return }
        droppedPin = nil
        var stops = proposal.context.itinerary.stops
        let end = proposal.context.itinerary.final.coordinate
        let start = provider?.routeLine(proposal.handle, option: selectedRouteID).first ?? stops.first?.coordinate ?? end
        let position = StopPlanner.bestPosition(for: pin.coordinate, among: stops.map(\.coordinate), from: start, to: end)
        stops.insert(RideDestination(coordinate: pin.coordinate, label: pin.label, provenance: .mapSelection), at: position)
        changeStops(stops)
    }

    func proposePasted(_ text: String) -> DestinationParseError? {
        switch DestinationInputParser.parse(text) {
        case .success(let coordinate):
            propose(coordinate)
            return nil
        case .failure(let error):
            return error
        }
    }

    func cancelDestination() {
        switch stage {
        case .confirming(let pending), .failed(let pending, _):
            if let item = pending.inboxItem { inbox.setStatus(item, .pending) }
            stage = .choosing
        default:
            break
        }
    }

    enum Shortcut: Hashable {
        case home, work
    }

    /// `saveAsFavourite`: true saves the place, false removes it if it was saved, nil leaves it.
    func confirmDestination(label: String, saveAsFavourite: Bool?, shortcut: Shortcut? = nil,
                            stops: [RideDestination] = []) {
        guard case .confirming(var pending) = stage else { return }
        pending.label = label.trimmingCharacters(in: .whitespacesAndNewlines)
        pending.stops = Array(stops.prefix(Itinerary.maxStops))
        if let saveAsFavourite {
            if saveAsFavourite {
                favourites.add(label: pending.label, coordinate: pending.coordinate)
            } else {
                favourites.delete(at: pending.coordinate)
            }
            persistFavourites()
        }
        if let shortcut { setShortcut(shortcut, label: pending.label, coordinate: pending.coordinate) }
        places.recordRecent(label: pending.label, coordinate: pending.coordinate)
        persistPlaces()
        if let item = pending.inboxItem, !inbox.setStatus(item, .accepted) {
            // Acceptance must be stored before anything is requested for a saved destination.
            stage = .failed(pending, "Couldn't save this destination's status on the phone, so no route was requested.")
            return
        }
        let final = RideDestination(coordinate: pending.coordinate, label: pending.label, provenance: pending.provenance)
        guard let context = RideContext(itinerary: Itinerary(final: final, stops: pending.stops),
                                        preferences: routePreferences) else { return }
        switch mode {
        case .simulation: beginSimulatedRoute(pending, context: context)
        case .live: requestRoute(.initial, context: context, pending: pending)
        }
    }

    /// Retrying is always an explicit rider action; nothing retries automatically.
    func retry() {
        guard case .failed(let pending, _) = stage else { return }
        if let change = pending.resumesWithChange {
            stage = .choosing
            return resumeRecovery(usePending: change)
        }
        if let ref = pending.savedRoute { return rideRoute(ref) }
        stage = .confirming(pending)
    }

    /// One tap: Home, Work, a recent or favourite goes straight to route options.
    func navigate(to place: Favourite) {
        guard stage == .choosing || isFailed else { return }
        stage = .confirming(PendingDestination(coordinate: place.coordinate, label: place.label, provenance: .saved))
        confirmDestination(label: place.label, saveAsFavourite: nil)
    }

    func setShortcut(_ shortcut: Shortcut, label: String, coordinate: Coordinate) {
        let name = label.isEmpty ? (shortcut == .home ? "Home" : "Work") : label
        switch shortcut {
        // A shortcut the rider made knows it by its number.
        case .home: places.home = Favourite(id: places.home?.id ?? UUID(), label: name, coordinate: coordinate)
        case .work: places.work = Favourite(id: places.work?.id ?? UUID(), label: name, coordinate: coordinate)
        }
        persistPlaces()
    }

    func clearShortcut(_ shortcut: Shortcut) {
        switch shortcut {
        case .home: places.home = nil
        case .work: places.work = nil
        }
        persistPlaces()
    }

    func renameFavourite(_ id: UUID, to label: String) {
        favourites.rename(id, to: label)
        persistFavourites()
    }

    func deleteFavourite(_ id: UUID) {
        favourites.delete(id)
        persistFavourites()
    }

    func clearRecents() {
        places.clearRecents()
        persistPlaces()
    }

    /// Places that can be picked as the stop on the way.
    var stopCandidates: [Favourite] {
        var seen = Set<Coordinate>()
        return ([places.home, places.work].compactMap { $0 } + favourites.items + places.recents)
            .filter { seen.insert($0.coordinate).inserted }
    }

    // MARK: Stops along the route

    /// Whether the previewed ride's stops can be changed: a live first preview of a
    /// calculated route.
    var canEditStops: Bool {
        guard mode == .live, case .preview = stage, let proposal else { return false }
        return proposal.reason == .initial && proposal.context.savedRoute == nil
    }

    /// Where the ride ends, when the open preview leads only to a stop before that.
    var laterDestination: RideDestination? {
        guard case .preview(let pending) = stage, let final = (proposal?.context ?? ride)?.itinerary.final,
              final.coordinate != pending.coordinate else { return nil }
        return final
    }

    var canSuggestStops: Bool {
        if isRiding {
            return mode == .live && !arrivalFinalized && routeApproach == nil && ride?.itinerary.isFull == false
        }
        return canEditStops && proposal?.context.itinerary.isFull == false
    }

    /// Far enough ahead to plan for, near enough that the search stays detailed.
    static let stopSearchAheadMetres = 30_000.0

    private func stopSearchBasis() -> StopSearchCoordinator.Basis? {
        guard canSuggestStops else { return nil }
        if isRiding {
            guard let ride, let session = coordinator.session, let ridden = provider?.riddenLine else { return nil }
            return StopSearchCoordinator.Basis(line: ridden.line.ahead(from: ridden.along, metres: Self.stopSearchAheadMetres),
                                   legEnd: ride.activeTarget.coordinate, followsLine: ride.savedRoute != nil && ride.isFinalLeg,
                                   preferences: ride.preferences, ridden: ridden) { [weak self] in
                self?.isRiding == true && self?.coordinator.session == session
            }
        }
        guard let proposal, let selectedRouteID, let line = provider?.routeLine(proposal.handle, option: selectedRouteID) else { return nil }
        return StopSearchCoordinator.Basis(line: line, legEnd: proposal.context.activeTarget.coordinate, followsLine: false,
                               preferences: proposal.context.preferences, ridden: nil) { [weak self] in
            self?.proposal?.handle == proposal.handle
        }
    }

    /// Explicit rider action only.
    func findStops(_ kind: StopKind) { stopSearcher.find(kind, along: stopSearchBasis()) }

    func cancelStopSearch() { stopSearcher.cancel() }

    /// What was asked for goes on along the new route.
    private func followStopSearch() {
        if case .searching(let kind) = stopSearch, isRiding { findStops(kind) }
        else if stopSearch != .idle { cancelStopSearch() }
    }

    /// Adds the suggested stop to the ride. It lies on the leg being shown, so it comes first.
    func chooseStop(_ suggestion: StopSuggestion) {
        guard canSuggestStops else { return }
        let stop = RideDestination(coordinate: suggestion.coordinate, label: suggestion.name, provenance: .searchResult)
        if isRiding { return addStop(stop) }
        guard let proposal else { return }
        changeStops([stop] + proposal.context.itinerary.stops)
    }

    /// Plans the previewed ride again with these stops. The usual preview follows;
    /// nothing starts by itself.
    func changeStops(_ stops: [RideDestination]) {
        guard canEditStops, case .preview(var pending) = stage, let old = proposal,
              stops != old.context.itinerary.stops,
              let context = RideContext(id: old.context.id,
                                        itinerary: Itinerary(final: old.context.itinerary.final, stops: stops),
                                        preferences: old.context.preferences) else { return }
        cancelStopSearch()
        provider?.discardPrepared(old.handle)
        old.expiry.cancel()
        proposal = nil
        startStatus = .idle
        pending.stops = context.itinerary.stops
        requestRoute(.initial, context: context, pending: pending)
    }

    /// A shorter order for these stops, with the saving measured on real roads. The rider applies it.
    func shorterOrder(of stops: [RideDestination], to destination: Coordinate) async -> StopOrder {
        await stopSearcher.shorterOrder(of: stops, from: provider?.lastFix?.sample.coordinate, to: destination, routePreferences)
    }

    // MARK: Saved routes

    /// What the file picker came back with.
    func importRoute(from picked: Result<URL, any Error>) async {
        switch picked {
        case .success(let url): await importRoute(from: url)
        case .failure: routeMessage = "That file couldn't be opened."
        }
    }

    /// Reads a GPX file into the library. Nothing is ridden until the rider picks it.
    func importRoute(from url: URL) async {
        routeMessage = "Reading \(url.lastPathComponent)…"
        switch await RouteLibrary.read(url) {
        case .success(.plan(let plan)):
            guard let name = plans.add(plan) else {
                routeMessage = "You already have \(RidePlanList.maxPlans) ride plans. Delete one first."
                return
            }
            persistPlans()
            routeMessage = "Saved \(name) in your ride plans."
        case .success(.route(let file)):
            let name = url.deletingPathExtension().lastPathComponent
            routeMessage = routes.add(file, fallbackName: name, now: clock.wallNow)
                ?? "Saved \(file.name ?? name). Tap it to see it on the map."
        case .failure(let problem):
            routeMessage = switch problem {
            case .tooLarge: "That file is too large to import."
            case .unreadable: "That file couldn't be read as GPX."
            case .noLine: "That file has no track or route to follow."
            case .tooSparse: "That file only has points far apart, so it doesn't show which roads to take. Export it as a track instead."
            }
        }
    }

    /// To hand to somebody else. Nil, with a message below the routes, when it can't be made.
    func routeFile(_ id: UUID, withoutEnds: Bool) -> String? {
        let text = routes.gpx(id, withoutEnds: withoutEnds)
        if text == nil {
            routeMessage = withoutEnds ? "Too little is left of this route without its ends." : "This route can't be read right now."
        }
        return text
    }

    func deleteRoute(_ id: UUID) {
        guard ride?.savedRoute?.id != id else { return }
        routes.delete(id)
        routeMessage = nil
    }

    /// Previews riding along a saved route, with directions to it if it starts elsewhere.
    func rideRoute(_ ref: SavedRouteRef) {
        guard stage == .choosing || isFailed else { return }
        guard mode == .live else {
            routeMessage = "Turn off Simulation mode to ride a saved route."
            return
        }
        guard let followed = routes.followed(ref), let end = followed.line.points.last,
              let context = RideContext(itinerary: Itinerary(final: RideDestination(
                coordinate: end, label: followed.name, provenance: .saved)),
                                        preferences: routePreferences, savedRoute: ref) else {
            routeMessage = "That route couldn't be opened."
            return
        }
        routeMessage = nil
        joinsNearest = false
        requestRoute(.initial, context: context, pending: Self.pending(for: context))
    }

    /// Previews the saved route again, picked up at its nearest point or from its beginning.
    func joinRoute(atNearest nearest: Bool) {
        guard case .preview = stage, let proposal, proposal.reason == .initial, proposal.context.savedRoute != nil,
              nearest != joinsNearest else { return }
        joinsNearest = nearest
        recalculate(after: routeGate.cooldown)
    }

    private func recalculate(after delay: Duration) {
        dropRecalculation()
        // A Start still waiting for a position would begin the ride on the old route.
        if startStatus == .checking, let proposal {
            provider?.cancelStartCheck(proposal.handle)
            startStatus = .idle
        }
        guard delay > .zero else { return recalculatePreview() }
        recalculation = timers.schedule(after: delay) { [weak self] in self?.recalculatePreview() }
    }

    private func dropRecalculation() {
        recalculation?.cancel()
        recalculation = nil
    }

    /// The turns of a saved line were worked out for the other side, so they are worked out again.
    private func drivingSideChanged() {
        provider?.setDrivingSide(activeDrivingSide)
        if case .preview = stage, proposal?.context.savedRoute != nil {
            recalculate(after: routeGate.cooldown)
        } else if canReportBlockedRoad, let ride, ride.savedRoute != nil, ride.isFinalLeg {
            rerouteAfresh()
        }
    }

    // MARK: Group ride

    /// Why a group ride can't be started or joined right now.
    var groupBlocker: String? {
        if group.relayHost == nil { return "This build has no relay for group rides yet. relay/README.md explains how to set one up." }
        if mode == .simulation { return "Turn off Simulation mode to ride with a group." }
        return locationAccessProblem(requirePrecise: false)
    }

    func startGroup() { whenLocationIsAllowed { group.start() } }
    func joinGroup(_ invite: GroupInvite) { whenLocationIsAllowed { group.join(invite) } }
    func rejoinGroup() { whenLocationIsAllowed { group.rejoin() } }

    func openHazardPicker() {
        guard group.isActive else { return }
        hazardPickerTimer?.cancel()
        showingHazardPicker = true
        hazardPickerTimer = timers.schedule(after: .seconds(6)) { [weak self] in self?.closeHazardPicker() }
    }

    func closeHazardPicker() {
        hazardPickerTimer?.cancel()
        hazardPickerTimer = nil
        showingHazardPicker = false
    }

    @discardableResult
    func markHazard(_ kind: GroupMessage.HazardKind) -> Bool {
        defer { closeHazardPicker() }
        return group.mark(kind)
    }

    private func whenLocationIsAllowed(_ join: () -> Void) {
        guard groupBlocker == nil else { return }
        // Joining doesn't wait for the answer: friends show up either way.
        if locationAuthorization() == .notDetermined { askForLocation() }
        join()
    }

    /// Offers the group a link belongs to; joining is a separate tap.
    func openGroupLink(_ text: String) -> Bool {
        guard let link = GroupLink(message: text, ownRelay: group.relayHost) else { return false }
        selectedTab = .ride
        group.open(link)
        showingGroup = true
        return true
    }

    /// During a ride the meeting point becomes the next stop.
    func rideToMeetingPoint(_ place: Coordinate) {
        if isRiding {
            showingGroup = false
            addStop(RideDestination(coordinate: place, label: "Meeting point", provenance: .shared))
        } else {
            proposeFromGroup(PendingDestination(coordinate: place, label: "Meeting point", provenance: .shared))
        }
    }

    /// Whether a place from the group can be opened now without upsetting anything.
    var canOpenGroupPlace: Bool {
        switch stage {
        case .choosing, .failed, .navigating: !arrivalFinalized || !isRiding
        case .preview: proposal?.reason == .initial
        case .confirming, .requesting, .atStop, .freeRide: false
        }
    }

    private func proposeFromGroup(_ pending: PendingDestination) {
        // Gloves tap twice, and the sheet takes a moment to close.
        guard canOpenGroupPlace, afterGroupSheet == nil else { return }
        let open = { [weak self] in
            guard let self else { return }
            if case .preview = stage { cancelPreview() }
            guard stage == .choosing || isFailed else { return }
            selectedTab = .ride
            stage = .confirming(pending)
        }
        if showingGroup {
            afterGroupSheet = open
            showingGroup = false
        } else {
            open()
        }
    }

    func groupSheetClosed() {
        let next = afterGroupSheet
        afterGroupSheet = nil
        next?()
    }

    /// The destination and stops that can be offered to the group, nil when there are none.
    /// A saved route can't be: its line is far too long for one message.
    var shareableItinerary: Itinerary? {
        guard let context = proposal?.context ?? ride, context.savedRoute == nil else { return nil }
        guard context.phase == .atStop else { return context.itinerary }
        return Itinerary(final: context.itinerary.final, stops: Array(context.itinerary.stops.dropFirst()))
    }

    func sharePlanWithGroup() {
        guard let itinerary = shareableItinerary else { return }
        group.offer((itinerary.stops + [itinerary.final]).map {
            GroupMessage.Plan.Place(at: $0.coordinate, label: FavouritesList.normalised($0.label, fallback: $0.coordinate))
        })
    }

    /// Opens the plan a friend offered. During a ride it replaces the rest of the ride once
    /// its route is ready; otherwise the usual confirmation comes first.
    func followGroupPlan() {
        guard canOpenGroupPlace, let plan = group.roster.plan else { return }
        let places = plan.places.map { RideDestination(coordinate: $0.at, label: $0.label, provenance: .shared) }
        guard let final = places.last else { return }
        let stops = Array(places.dropLast())
        guard isRiding else {
            return proposeFromGroup(PendingDestination(coordinate: final.coordinate, label: final.label,
                                                       provenance: .shared, stops: stops))
        }
        guard let context = RideContext(itinerary: Itinerary(final: final, stops: stops),
                                        preferences: routePreferences) else { return }
        showingGroup = false
        if mode == .simulation { return restartSimulation(context) }
        requestRoute(.replacement, context: context, pending: Self.pending(for: context))
    }

    // MARK: Parked bike

    func saveParkedBike() { parker.saveHere() }

    // MARK: Route rehearsal

    /// The previewed route's maneuvers in order, to step through while parked. Empty
    /// outside a preview. Reads what was already calculated; requests nothing.
    var rehearsalSteps: [GuidanceStep] {
        guard case .preview = stage else { return [] }
        if mode == .simulation { return fixture.map { RouteRehearsal.steps(for: $0.route) } ?? [] }
        guard let proposal, let selectedRouteID else { return [] }
        return provider?.rehearsalSteps(proposal.handle, option: selectedRouteID) ?? []
    }

    /// Speaks one step's cue on the audio output in use now. Only in a preview: never
    /// over a ride's own directions.
    func hearRehearsalCue(_ step: GuidanceStep) {
        guard case .preview = stage, let text = RouteRehearsal.cue(for: step, style: voiceStyle, language: voice.language) else { return }
        voice.speakSample(text)
    }

    /// On a ride it waits its turn behind the directions.
    func testVoice(_ line: SpokenLine) {
        if isRiding { voice.announce(line) } else { voice.speakSample(line.text(in: voice.language)) }
    }

    /// With the results of checking it, and the key it gave.
    func forgetBike() {
        if let id = bike.rememberedBikeID {
            garage.forgetDashboard(id)
            setup.forget(id)
        }
        bike.forgetBike()
    }


    /// False when iOS has asked before: it doesn't ask twice, and only its Settings can change the answer.
    func askForAlwaysParking() -> Bool {
        let access = locationAuthorization()
        guard access != .denied, access != .restricted else { return false }
        guard !defaults.bool(forKey: Self.askedAlwaysKey) else { return false }
        defaults.set(true, forKey: Self.askedAlwaysKey)
        askForAlwaysLocation()
        return true
    }

    private static let askedAlwaysKey = "askedForAlwaysLocation"

    // MARK: Ride plans

    /// Saves the previewed ride (destination, stop and the route choices it was planned
    /// with) for another day. Nil on success, otherwise why not.
    func savePlan(named name: String) -> String? {
        guard case .preview(let pending) = stage, let context = proposal?.context ?? ride else { return "Open a route preview first." }
        guard pending.savedRoute == nil else { return "This route is already saved." }
        func place(_ place: RideDestination) -> Favourite {
            Favourite(label: FavouritesList.normalised(place.label, fallback: place.coordinate), coordinate: place.coordinate)
        }
        // Not `pending`, which may only lead to the next stop.
        let plan = RidePlan(name: name, destination: place(context.itinerary.final), stops: context.itinerary.stops.map(place),
                            preferences: context.preferences)
        guard plans.save(plan) else { return "You already have \(RidePlanList.maxPlans) ride plans. Delete one first." }
        persistPlans()
        return nil
    }

    func deletePlan(_ id: UUID) {
        plans.remove(id)
        persistPlans()
    }

    /// Plans the ride again from where the rider is now: a fresh route with the plan's
    /// own stop and route choices, then the usual preview. Nothing starts by itself.
    func usePlan(_ plan: RidePlan) {
        guard stage == .choosing || isFailed else { return }
        let final = RideDestination(coordinate: plan.destination.coordinate, label: plan.destination.label,
                                    provenance: .saved)
        let stops = plan.stops.map { RideDestination(coordinate: $0.coordinate, label: $0.label, provenance: .saved) }
        guard let context = RideContext(itinerary: Itinerary(final: final, stops: stops),
                                        preferences: plan.preferences) else { return }
        var pending = PendingDestination(coordinate: plan.destination.coordinate, label: plan.destination.label,
                                         provenance: .saved)
        pending.stops = stops
        // Every calculation, reroutes included, follows the current route settings, so
        // the plan's choices become the current ones.
        routePreferences = plan.preferences
        stage = .confirming(pending)
        places.recordRecent(label: pending.label, coordinate: pending.coordinate)
        persistPlaces()
        switch mode {
        case .simulation: beginSimulatedRoute(pending, context: context)
        case .live: requestRoute(.initial, context: context, pending: pending)
        }
    }

    private func persistPlans() {
        defaults.store(plans, forKey: Self.plansKey)
    }

    private func persistPlaces() {
        defaults.store(places, forKey: Self.placesKey)
        updateWidgets()
    }

    private func updateWidgets() {
        let now = WidgetSnapshot(parkedAt: parked.spot?.savedAt, mayHaveMoved: parked.spot?.connectedSince ?? false,
                                 hasHome: places.home != nil, hasWork: places.work != nil)
        guard now != published else { return }
        if publishWidgets(now) { published = now }
    }

    /// From a widget. Any web page can open these too, so none of them starts or sends anything.
    private func openWidgetLink(_ host: String?) -> Bool {
        switch host {
        case "home": linkMessage = previewSavedPlace(.home)
        case "work": linkMessage = previewSavedPlace(.work)
        case "bike": selectedTab = .bike
        case "group":
            selectedTab = .ride
            showingGroup = true
        case "ride":
            selectedTab = .ride
            if stage == .choosing || isFailed { askAboutFreeRide() }
        default: return false
        }
        return true
    }

    // MARK: Shared and pasted links

    func handleIncoming(_ text: String) { links.receive(text) }

    func openInboxItem(_ id: UUID) { links.open(id) }

    func discardInboxItem(_ id: UUID) {
        inbox.discard(id)
    }

    /// n250ride://open?ll=12.97,77.59&name=Office or n250ride://open?link=<url>.
    /// Also a .gpx file opened from Files or another app.
    func handleOpenURL(_ url: URL) {
        if url.isFileURL {
            if stage == .choosing { selectedTab = .ride }
            Task { await importRoute(from: url) }
            return
        }
        guard url.scheme?.lowercased() == "n250ride" else { return }
        if openGroupLink(url.absoluteString) || openWidgetLink(url.host()?.lowercased()) { return }
        let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        let value = { (name: String) in items.first { $0.name == name }?.value }
        if let link = value("link") {
            handleIncoming(link)
        } else if let ll = value("ll"), let coordinate = MapLinkParser.coordinateText(ll) {
            links.receive(coordinate, label: value("name") ?? "")
        }
    }

    func checkShareInbox(_ handoff: ShareInbox = ShareInbox()) { links.collect(from: handoff) }

    // MARK: Ride lifecycle

    func acceptTerms() {
        provider?.requestTerms { [weak self] accepted in self?.termsAccepted = accepted }
    }

    private var isFailed: Bool {
        if case .failed = stage { return true }
        return false
    }

    var isRiding: Bool {
        if case .navigating = stage { return true }
        return false
    }

    var showsGarageDueOnRide: Bool {
        stage == .choosing && garage.dueCount(now: clock.wallNow) > 0
    }

    private func beginSimulatedRoute(_ pending: PendingDestination, context: RideContext) {
        let session = SessionID()
        coordinator.beginSession(session)
        ride = context
        blocked = []
        arrivalFinalized = false
        let route = FixtureRoute.demo(activeDrivingSide)
        let source = FixtureNavigationSource(route: route, clock: clock)
        source.onSnapshot = { [weak self] in self?.receive($0) }
        fixture = source
        source.preview(session: session, generation: coordinator.generation)
        showOptions([RouteOption(id: 0, name: "Synthetic demo route", distanceMetres: Double(route.totalMetres),
                                 expectedSeconds: Double(route.totalMetres) / route.metresPerSecond,
                                 hasTolls: false, hasHighways: false)], for: pending)
    }

    private func showOptions(_ options: [RouteOption], for pending: PendingDestination) {
        cancelStopSearch()
        routeStyle.cancel()
        routeOptions = options
        selectedRouteID = options.first?.id
        stage = .preview(pending)
        selectedTab = .ride
        let style = proposal?.context.preferences.curviness ?? .fast
        if mode == .live, style != .fast, proposal?.context.savedRoute == nil,
           let index = Twistiness.flowing(options.map { ($0.twistiness ?? 0, $0.expectedSeconds) }),
           options[index].id != selectedRouteID {
            selectRoute(options[index].id)
        } else {
            refreshWeather()
        }
        if mode == .live, let proposal, proposal.context.preferences != routePreferences {
            return recalculate(after: max(.seconds(1), routeGate.cooldown))
        }
        if !startsWhenReady, mode == .live, style == .twisty { searchTwistierRoute(automatically: true) }
        if startsWhenReady {
            startsWhenReady = false
            startNavigation()
        }
    }

    func acceptTwistierRoute(_ option: RouteOption, handle: PreparedRouteHandle, selected: RouteOption.ID?) {
        guard let proposal, proposal.handle == handle, case .preview = stage, !previewExpired,
              recalculation == nil, routePreferences == proposal.context.preferences,
              !routeOptions.contains(where: { $0.id == option.id }) else { return }
        routeOptions.append(option)
        if selectedRouteID == selected { selectRoute(option.id) }
    }

    /// Chooses between the candidates of the one request already made. No request.
    func selectRoute(_ id: RouteOption.ID) {
        guard case .preview = stage, startStatus != .checking, !previewExpired,
              routeOptions.contains(where: { $0.id == id }) else { return }
        if mode == .live {
            guard let proposal, provider?.previewPrepared(proposal.handle, option: id) == true else { return }
        }
        if selectedRouteID != id { cancelStopSearch() }
        selectedRouteID = id
        refreshWeather()
    }

    static let onDeviceRouteLabel = "Found on this phone for a motorcycle, from OpenStreetMap data. No live traffic, so the time is a rough guide."

    /// What the preview says about the selected route's source.
    var selectedRouteLabel: String? {
        guard mode == .live else { return nil }
        return routeOptions.first { $0.id == selectedRouteID }?.source == .onDevice ? Self.onDeviceRouteLabel : provider?.routingLabel
    }

    func selectPreviewRoute(_ handle: PreparedRouteHandle, option: RouteOption.ID) {
        guard mode == .live, proposal?.handle == handle else { return }
        selectRoute(option)
    }

    /// Authorises and prepares one route. Nothing active changes until commit.
    private func requestRoute(_ reason: RouteReason, context proposed: RideContext, pending: PendingDestination,
                              fix: FixRequirement? = nil, quiet: Bool = false) {
        // The rider's current avoid-tolls/highways choice applies to every calculation;
        // it becomes the ride's own only when this route is committed.
        var context = proposed
        context.preferences = routePreferences
        // The synthetic replay never contacts a route provider.
        guard let provider, mode == .live else { return }
        dropRecalculation()
        if reason == .initial { blocked = [] }
        var follow: FollowedRoute?
        if context.isFinalLeg, let ref = context.savedRoute {
            follow = routes.followed(ref)
            guard follow != nil else {
                refuseRoute(reason, pending: pending, message: "The saved route for this ride is no longer on this phone.")
                return
            }
            follow?.joinsNearest = reason == .initial && joinsNearest
        }
        let opensPreview = reason == .initial || reason == .recovery || reason == .nextLeg
        if opensPreview {
            guard termsAccepted else {
                refuseRoute(reason, pending: pending, message: "Accept the navigation notice first.")
                return
            }
            if let problem = locationAccessProblem() {
                record(.permission(.locationDenied))
                refuseRoute(reason, pending: pending, message: problem)
                return
            }
            if locationAuthorization() == .notDetermined {
                let message = "Location finds your position for this route. Allow it in the iOS request to continue."
                refuseRoute(reason, pending: pending, message: message)
                askForLocation(toResume: { [weak self] in self?.requestRoute(reason, context: proposed, pending: pending, fix: fix, quiet: quiet) },
                               while: { [weak self] in
                    self?.stage == .failed(pending, message) || self?.routeOperation == .failed(reason, message)
                })
                return
            }
        } else if reason == .replacement, !provider.supportsTransactionalReplacement {
            refuseRoute(reason, pending: pending, message: "This navigation provider can't change the route during a ride.")
            return
        }
        if let running = operation {
            // A reroute can join another reroute, and a change of plan makes one needless.
            guard reason == .replacement else { return }
            guard running.reason.keepsSession else {
                // Gloves tap twice, and the first tap is being dealt with.
                if running.reason == reason, Self.places(of: running.context) == Self.places(of: context) { return }
                refuseRoute(reason, pending: pending, message: "Another route calculation is in progress. Try your route change again after it finishes.")
                return
            }
            retireOperation()
        }

        // What the rider asks for waits for its turn. A reroute that nobody asked for comes round again by itself.
        let wait = reason == .offRoute ? .zero : routeGate.cooldown
        var ticket: RouteTicket?
        if wait == .zero {
            switch authorize(reason, pending) {
            case .success(let granted): ticket = granted
            case .failure(let refusal): return refuseRoute(reason, pending: pending, message: refusal.message)
            }
        }

        let id = UUID()
        let keeps = reason.keepsSession
        let session = keeps ? (coordinator.session ?? SessionID()) : SessionID()
        let generation = keeps ? coordinator.generation.next : RouteGeneration(0)
        let deadline = timers.schedule(after: wait + Self.operationDeadline) { [weak self] in self?.operationTimedOut(id) }
        operation = Operation(id: id, ticket: ticket, reason: reason, context: context, session: session,
                              sourceSession: coordinator.session,
                              generation: generation, pending: pending, deadline: deadline, quiet: quiet)
        monitor.withdrawOffer()
        monitor.dropCheck()
        if reason == .manual || reason == .offRoute, isRiding, coordinator.session == session {
            coordinator.beginReroute(id: id, session: session)
        }
        if opensPreview {
            weather.pause()
            stage = .requesting(pending)
        } else {
            routeOperation = .preparing(reason)
        }
        updateHealth()
        let target = context.activeTarget
        let request = NavigationRouteRequest(
            operationID: id, session: session, generation: generation, target: target.coordinate,
            title: target.label.isEmpty ? "Destination" : target.label, preferences: context.preferences,
            reason: reason, alternatives: opensPreview,
            fix: fix ?? (reason == .initial ? .initial : .current), follow: follow,
            fallback: follow == nil ? earlierRoute(for: context, reason: reason) : nil, avoiding: blocked)
        let send = { [weak self] in provider.prepareRoute(request) { self?.prepared(id, $0) } }
        guard wait > .zero else { return send() }
        operation?.turn = timers.schedule(after: wait) { [weak self] in
            guard let self, let op = operation, op.id == id else { return }
            switch authorize(reason, pending) {
            case .success(let granted):
                operation?.ticket = granted
                send()
            case .failure(let refusal):
                finishOperation(op)
                refuseRoute(reason, pending: pending, message: refusal.message)
            }
        }
    }

    private func authorize(_ reason: RouteReason, _ pending: PendingDestination) -> Result<RouteTicket, Refusal> {
        switch routeGate.authorize(destinationCount: 1) {
        case .success(let ticket):
            record(.routeRequest(.authorized))
            guard reason == .replacement, let item = pending.inboxItem, !inbox.setStatus(item, .accepted) else { return .success(ticket) }
            routeGate.finish(ticket)
            return .failure(Refusal(message: "Couldn't save the destination's status, so no route was requested."))
        case .failure(let denial):
            record(.routeRequest(.init(denial)))
            return .failure(Refusal(message: Self.message(for: denial)))
        }
    }

    // MARK: Without a connection

    /// The preview shows a route calculated earlier on this ride.
    var previewIsFromEarlier: Bool { proposal?.savedEarlier == true }

    private func earlierRoute(for context: RideContext, reason: RouteReason) -> PlannedCandidate? {
        switch reason {
        case .nextLeg:
            guard case .atStop = ride?.phase, let from = ride?.itinerary.stop else { return nil }
            return usable(heldRoutes.leg(from: from.coordinate, to: context.activeTarget.coordinate,
                                         preferences: context.preferences, ride: context.id))
        case .recovery:
            return usable(heldRoutes.active(to: context.activeTarget.coordinate, ride: context.id))
        case .initial, .manual, .offRoute, .replacement:
            return nil
        }
    }

    private func usable(_ route: PlannedCandidate?) -> PlannedCandidate? {
        route.flatMap { route in blocked.contains { $0.isUsed(by: route.line) } ? nil : route }
    }

    /// The route just committed, and the ones after it, for when the signal goes.
    private func holdRoutes() {
        guard mode == .live, let ride else { return }
        heldRoutes.setActive(provider?.heldRoute, to: ride.activeTarget.coordinate, ride: ride.id)
        heldRoutes.setBlocked(blocked, ride: ride.id)
        saveHeldRoutes()
        fetchNextLeg()
        monitor.routeChanged(to: provider?.heldRoute?.option)
        roadAlerts.stop()
        scheduleRouteCheck()
        followStopSearch()
        if provider?.riddenLine != nil { refreshWeather() }
    }

    // MARK: A blocked road

    var canReportBlockedRoad: Bool {
        mode == .live && isRiding && !arrivalFinalized && routeApproach == nil
    }

    /// Finds a way round the next stretch of the route. It stays blocked for every route of this ride.
    func reportBlockedRoad(metres: Double) {
        guard canReportBlockedRoad, let (line, along) = provider?.riddenLine,
              let road = BlockedRoad(on: line, from: along, metres: metres, speed: provider?.lastFix?.sample.speed ?? 0) else { return }
        blocked.append(road)
        rerouteAfresh()
    }

    /// In place of any calculation still running, which knows nothing of what has changed.
    private func rerouteAfresh() {
        retireOperation()
        requestReroute(.manual)
    }

    /// What the Lock Screen may offer right now.
    private var lockScreenActions: RideActivityAttributes.Actions? {
        if case .preparing = routeOperation { return nil }
        let stop = ride?.phase == .toStop && isRiding && !arrivalFinalized ? ride?.itinerary.stop?.id : nil
        return canReportBlockedRoad || stop != nil ? .init(blocksRoad: canReportBlockedRoad, skipsStop: stop) : nil
    }

    /// Gloves tap twice: a second one shortly after is the same tap.
    func blockRoadFromLockScreen() {
        guard blockedFromLockScreenAt.map({ clock.now.duration(since: $0) >= .seconds(5) }) ?? true else { return }
        blockedFromLockScreenAt = clock.now
        voice.announce(blockRoadByVoice())
    }

    /// Only the stop that was on the button, so that a second or late tap can't skip the one after it.
    func skipFromLockScreen(stop: String) {
        guard lockScreenActions?.skipsStop?.uuidString == stop else { return }
        voice.announce(skipStopByVoice())
    }

    func reopenRoads() {
        blocked = []
        if let ride { heldRoutes.setBlocked([], ride: ride.id) }
        saveHeldRoutes()
    }

    // MARK: Traffic and faster routes

    /// Only for a provider that neither charges for requests nor counts them.
    private func scheduleRouteCheck() {
        guard looksForFasterRoutes || warnsOfTraffic, mode == .live, case .unmetered = routeGate.policy, isRiding,
              !arrivalFinalized, let ride, ride.savedRoute == nil,
              // Apple's times know the traffic and the phone's don't: comparing them would find delays that aren't there.
              provider?.heldRoute?.option.source != .onDevice else { return monitor.schedule(false) }
        monitor.schedule(true)
    }

    private func checkRoute() {
        scheduleRouteCheck()
        guard connectivity.isOnline, operation == nil, health.directionEligible,
              let guidance, guidance.state == .active, let secondsLeft = guidance.remainingSeconds, secondsLeft >= 600,
              let ride, let session = coordinator.session else { return }
        let id = monitor.beginCheck(), generation = coordinator.generation.next
        let target = ride.activeTarget
        let request = NavigationRouteRequest(operationID: id, session: session, generation: generation,
                                             target: target.coordinate, title: target.label, preferences: routePreferences,
                                             reason: .manual, alternatives: true, fix: .current,
                                             avoiding: blocked)
        provider?.checkRoute(request, secondsLeft: Double(secondsLeft)) { [weak self] check in
            guard let self else { return }
            monitor.answered(id, check, isWanted: operation == nil && isRiding,
                             .init(fasterRoutes: looksForFasterRoutes, switches: switchesToFasterRoutes, traffic: warnsOfTraffic),
                             canPresentRoutine: RideAlertPriority.forRide(self).routine)
        }
    }

    func dismissTrafficDelay() { monitor.dismissTrafficDelay() }

    private func refreshFasterOffer() {
        guard isRiding else { return }
        monitor.setOfferVisible(RideAlertPriority.forRide(self).routine, switches: switchesToFasterRoutes)
    }

    private func fasterOfferUnanswered() {
        guard switchesToFasterRoutes else { return declineFasterRoute() }
        // Without a current position the turn-off may already be behind the rider.
        guard health.directionEligible else { return monitor.withdrawOffer() }
        guard RideAlertPriority.forRide(self).automaticSwitch else { return monitor.deferOffer() }
        if takeFasterRoute() { voice.announce(SpokenLine("Switched to the faster route.", "Ahora vas por la ruta más rápida.")) }
    }

    func declineFasterRoute() { monitor.declineOffer() }

    @discardableResult
    func takeFasterRoute() -> Bool {
        // Without a current position the turn-off may already be behind the rider. The next one tells.
        guard health.directionEligible else { return false }
        guard let offer = fasterRoute, operation == nil, isRiding, !arrivalFinalized, var context = ride,
              provider?.commitFasterRoute(offer) == true else {
            monitor.withdrawOffer()
            return false
        }
        monitor.offerTaken()
        coordinator.replaceRoute()
        voice.newRoute()
        context.preferences = routePreferences
        ride = context
        recovery.commit(context, startedAt: rideStartedAt ?? clock.wallNow, now: clock.wallNow)
        history.breakSegment()
        holdRoutes()
        guideOnNewRoute()
        return true
    }

    /// The turn on every screen still belongs to the route that was just replaced.
    private func guideOnNewRoute() {
        guidance = nil
        routeApproach = nil
        approachAnnounced = false
        updateNavigationState()
        updateHealth()
        liveActivity.routeChanged()
        updateCompanion()
        provider?.guideFromLastFix()
    }

    /// Ends the offer in time for the turn-off, or when it can no longer be taken.
    private func checkFasterRoute(_ snapshot: NavigationSnapshot) {
        guard let offer = fasterRoute else { return }
        let left = provider?.riddenLine.map { offer.forkAlong - $0.along } ?? .infinity
        if left < 100 || snapshot.state == .rerouting { return monitor.withdrawOffer() }
        // The new turn has to show early enough to be ridden calmly.
        let notice = max(200, (provider?.lastFix?.sample.speed ?? 0) * 15)
        if switchesToFasterRoutes, monitor.offerIsPresented, left < notice { fasterOfferUnanswered() }
    }

    /// On disk only for a rider who asked for interrupted rides to be resumed.
    private func saveHeldRoutes() {
        if let ride {
            let places = ride.itinerary.stops.map(\.coordinate) + [ride.itinerary.final.coordinate]
            heldRoutes.keepLegs(among: places, ride: ride.id)
        }
        if recovery.enabled { heldRoutes.save() }
    }

    /// Calculates later legs one at a time while there is a connection. Never for a provider
    /// that charges or counts requests.
    private func fetchNextLeg() {
        legTimer?.cancel()
        cancelLegRequest()
        guard mode == .live, case .unmetered = routeGate.policy, connectivity.isOnline, let ride,
              ride.phase != .toFinal else { return }
        let last = ride.savedRoute == nil ? [ride.itinerary.final.coordinate] : []
        let places = ride.itinerary.stops.map(\.coordinate) + last
        let preferences = routePreferences
        guard let (from, to) = zip(places, places.dropFirst()).first(where: {
            heldRoutes.leg(from: $0, to: $1, preferences: preferences, ride: ride.id) == nil
        }) else { return }
        let id = UUID()
        legRequest = id
        legTimer = timers.schedule(after: .seconds(60)) { [weak self] in self?.fetchNextLeg() }
        provider?.calculateLeg(from: from, to: to, preferences: preferences) { [weak self] route in
            guard let self, legRequest == id, self.ride?.id == ride.id, let route else { return }
            heldRoutes.add(.init(from: from, to: to, preferences: preferences, route: route), ride: ride.id)
            saveHeldRoutes()
            legTimer?.cancel()
            // Unhurried: Apple limits how fast routes may be asked for, and a reroute matters more.
            legTimer = timers.schedule(after: .seconds(3)) { [weak self] in self?.fetchNextLeg() }
        }
    }

    private func cancelLegRequest() {
        guard legRequest != nil else { return }
        legRequest = nil
        provider?.cancelLegCalculation()
    }

    private func dropHeldRoutes() {
        legTimer?.cancel()
        cancelLegRequest()
        heldRoutes.clear()
        blocked = []
    }

    /// Positions normally come every second or so while riding.
    private func noteGap(before fix: AdmittedFix) {
        defer { lastRideFix = fix.measuredAt }
        guard let lastRideFix else { return }
        let gap = fix.measuredAt.duration(since: lastRideFix)
        if gap >= RideHealthEvaluator.maxMeasurementAge { record(.gpsGap(seconds: Int(gap.seconds))) }
    }

    private func connectivityChanged(online: Bool) {
        record(.network(online: online))
        group.networkChanged(online: online)
        packs.network = packNetwork
        offlineMap.connectivityChanged()
        refreshWeather()
        guard online else { return replanOnDeviceIfNeeded() }
        fetchNextLeg()
        // Off the route, or on the way to one: don't wait for the next try to come round.
        rerouteOnceAllowed()
    }

    /// Set by the offline map: true while it is on screen, or would be when the Ride tab is opened.
    @ObservationIgnored var showsOfflineMap: () -> Bool = { false }

    /// The offline map may not draw Apple's route, so without signal the rest of the ride is planned again on the phone. The
    /// ride, its stops and its turn on the dashboard stay as they are until that route is there.
    func replanOnDeviceIfNeeded() {
        guard mode == .live, case .navigating(let pending) = stage, let ride, !arrivalFinalized, operation == nil, !connectivity.isOnline, showsOfflineMap(),
              routeApproach == nil, guidance?.state == .active, provider?.heldRoute?.isAppleDerived == true,
              let here = provider?.lastFix?.sample.coordinate, onDeviceRouter?.covers(here, ride.activeTarget.coordinate) == true else { return }
        requestRoute(.manual, context: ride, pending: pending, quiet: true)
    }

    private static let followingOwnRoute = SpokenLine("No signal. Following a route found on this phone.", "Sin señal. Sigues una ruta calculada en el teléfono.")

    /// The offline map is up and may not draw Apple's route. A request made a moment ago may still hold the next one back.
    private func replanOnceAllowed() {
        offlineReplan?.cancel()
        guard routeGate.cooldown > .zero else { return replanOnDeviceIfNeeded() }
        offlineReplan = timers.schedule(after: routeGate.cooldown) { [weak self] in self?.replanOnDeviceIfNeeded() }
    }

    /// On whichever map is up.
    func recenterMap() { offlineMap.isShown ? provider?.recenterOfflineMap() : provider?.recenter() }

    /// A pack on this Mac, for tests and for looking at the map. Only in the simulator, which can read files here.
    private static func offlineMapFixture(_ defaults: UserDefaults, storage: URL) -> OfflineMapPack? {
        #if targetEnvironment(simulator)
        guard let path = defaults.string(forKey: "offlineMapFixture"), FileManager.default.isReadableFile(atPath: path) else { return nil }
        let folder = storage.appending(path: "Fixtures"), copy = folder.appending(path: "fixture.pmtiles")
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        try? FileManager.default.removeItem(at: copy)
        guard (try? FileManager.default.copyItem(atPath: path, toPath: copy.path)) != nil else { return nil }
        return OfflineMapPack(id: "fixture", fileURL: copy)
        #else
        return nil
        #endif
    }

    private var packNetwork: PackNetwork {
        guard connectivity.isOnline else { return .offline }
        return connectivity.isConstrained ? .constrained : connectivity.isExpensive ? .expensive : .online
    }

    /// Off the route, or on the way to one, with signal again. An attempt that failed a moment
    /// ago may still hold the next one back; without this it would wait for the engine's turn.
    private func rerouteOnceAllowed() {
        signalRetry?.cancel()
        guard isRiding, routeApproach != nil || guidance?.state == .rerouting else { return }
        guard routeGate.cooldown == .zero else {
            signalRetry = timers.schedule(after: routeGate.cooldown) { [weak self] in self?.rerouteOnceAllowed() }
            return
        }
        requestReroute(.offRoute)
    }

    /// The rider's own saved routes that end, or begin, at the place no route could be found to.
    func savedRoutes(to pending: PendingDestination) -> [SavedRouteRef] {
        guard pending.savedRoute == nil, pending.stops.isEmpty else { return [] }
        return routes.leading(to: pending.coordinate)
    }

    /// Keeps a recorded ride as a route. It is the rider's own GPS track, so unlike Apple's
    /// routes it can be ridden again at any time without a connection.
    func saveAsRoute(_ track: RideTrack, hidingEnds: Bool = false) async -> (isSaved: Bool, message: String) {
        let name = "Ride on \(track.startedAt.formatted(date: .abbreviated, time: .omitted))"
        let parsed = await Task.detached(priority: .userInitiated) {
            try? GPXFile.parse(Data((hidingEnds ? track.hidingEnds() : track).gpx.utf8))
        }.value
        guard let parsed else { return (false, hidingEnds ? "Too little is left to follow without the start and end."
            : "This recording is too short or has too many gaps to follow.") }
        if let problem = routes.add(parsed, fallbackName: name, now: clock.wallNow) { return (false, problem) }
        return (true, "Saved. Find it under GPX routes on the Ride tab.")
    }

    private func refuseRoute(_ reason: RouteReason, pending: PendingDestination, message: String) {
        switch reason {
        case .nextLeg:
            routeOptions = []
            selectedRouteID = nil
            stage = .atStop(pending)
            routeOperation = .failed(.nextLeg, message)
        case .initial, .recovery:
            stage = .failed(pending, message)
        case .manual, .replacement:
            routeOperation = .failed(reason, message)
        case .offRoute: return
        }
        updateHealth()
    }

    /// Cancels and releases the calculation in flight, if any, and clears its status.
    private func retireOperation() {
        if let op = operation {
            finishOperation(op)
            restoreReplacementInbox(op)
            provider?.cancelPreparation(op.id)
            record(.routeRequest(.cancelled))
        }
        routeOperation = .idle
    }

    private func finishOperation(_ op: Operation) {
        op.deadline.cancel()
        op.turn?.cancel()
        if let ticket = op.ticket { routeGate.finish(ticket) }
        operation = nil
        coordinator.endReroute(id: op.id)
    }

    private func restoreReplacementInbox(_ op: Operation) {
        if op.reason == .replacement || op.reason == .initial, let item = op.pending.inboxItem {
            inbox.setStatus(item, .pending)
        }
    }

    private func operationTimedOut(_ id: UUID) {
        guard operation?.id == id else { return }
        prepared(id, .failure(.timedOut))
        provider?.cancelPreparation(id)
    }

    /// The answer to the calculation `id`. Answers for anything else are ignored.
    private func prepared(_ id: UUID, _ result: Result<PreparedRoute, RouteRequestFailure>) {
        guard let op = operation, op.id == id else {
            if case .success(let route) = result, proposal?.handle != route.handle {
                provider?.discardPrepared(route.handle)
            }
            return
        }
        let keepReplacementMessage: Bool = if op.reason.keepsSession, case .failed(.replacement, _) = routeOperation {
            true
        } else { false }
        finishOperation(op)
        switch result {
        case .failure(let failure) where op.quiet:
            record(.routeRequest(Self.summary(for: failure)))
            routeOperation = .idle
        case .failure(let failure):
            restoreReplacementInbox(op)
            record(.routeRequest(Self.summary(for: failure)))
            let isUnreachable = if case .unreachable = failure { true } else { false }
            failedForNow = [.network, .noOfflineMap, .timedOut, .throttled, .cancelled].contains(failure) || isUnreachable
            failedForBlock = failure == .blocked
            switch op.reason {
            case .initial, .recovery:
                stage = .failed(op.pending, failure.message)
            case .nextLeg:
                stage = .atStop(op.pending)
                routeOperation = .failed(.nextLeg, failure.message)
            case .offRoute where failedForNow && routeGate.policy == .unmetered:
                // Tried again by itself while off the route, and at once when signal returns.
                if !keepReplacementMessage { routeOperation = .idle }
            case .manual, .offRoute, .replacement:
                if !keepReplacementMessage { routeOperation = .failed(op.reason, failure.message) }
                if failure == .blocked, op.reason == .manual {
                    voice.announce(SpokenLine("No way round the blocked road was found.", "No se encontró un desvío para la vía cortada."))
                }
            }
        case .success(let route):
            record(.routeRequest(.succeeded))
            switch op.reason {
            case .initial, .recovery, .nextLeg:
                let expiry = timers.schedule(after: Self.previewLifetime) { [weak self] in
                    guard let self, self.proposal?.handle == route.handle else { return }
                    self.previewExpired = true
                    if self.startStatus == .checking {
                        // A Start still waiting for a position may no longer commit this route.
                        self.provider?.cancelStartCheck(route.handle)
                        self.startStatus = .blocked("This route is more than two minutes old. Recalculate before starting.")
                    }
                }
                proposal = Proposal(handle: route.handle, reason: op.reason, context: op.context, session: op.session,
                                    expiry: expiry, savedEarlier: route.savedEarlier)
                previewExpired = false
                startStatus = .idle
                routeOperation = .idle
                routeApproach = route.approach
                if !joinsNearest { nearestSkips = route.nearestSkips }
                showOptions(route.options, for: op.pending)
            case .manual, .offRoute:
                guard isRiding, !arrivalFinalized, coordinator.session == op.session,
                      let option = route.options.first,
                      provider?.commitPreparedRoute(route.handle, option: option.id) == true else {
                    provider?.discardPrepared(route.handle)
                    if !keepReplacementMessage { routeOperation = op.quiet ? .idle : .failed(op.reason, "The new route couldn't be used.") }
                    break
                }
                coordinator.replaceRoute()
                monitor.acceptedSeconds = 0
                ride = op.context
                recovery.commit(op.context, startedAt: rideStartedAt ?? clock.wallNow, now: clock.wallNow)
                history.breakSegment()
                holdRoutes()
                if !keepReplacementMessage { routeOperation = .idle }
                guideOnNewRoute()
                if op.quiet, option.source == .onDevice { voice.announce(Self.followingOwnRoute) }
            case .replacement:
                guard isRiding, !arrivalFinalized, let source = op.sourceSession, coordinator.session == source,
                      let option = route.options.first,
                      provider?.commitPreparedRoute(route.handle, option: option.id) == true else {
                    provider?.discardPrepared(route.handle)
                    restoreReplacementInbox(op)
                    routeOperation = .failed(.replacement, "The new route couldn't be used.")
                    break
                }
                commitReplacement(op)
            }
        }
        updateHealth()
    }

    /// Start: check the rider is still where the route begins, then commit.
    func startNavigation() {
        guard case .preview(let pending) = stage else { return }
        if mode == .simulation {
            let leg = ride.map(Self.pending) ?? pending
            stage = .navigating(leg)
            arrivalFinalized = false
            voice.reset()
            liveActivity.start(destination: RideView.title(leg))
            if let item = pending.inboxItem { inbox.consume(item) }
            fixture?.start()
            updateCompanion()
            scheduleWake()
            return
        }
        guard let proposal, let provider, recalculation == nil else { return }
        guard !previewExpired else {
            startStatus = .blocked("This route is more than two minutes old. Recalculate before starting.")
            return
        }
        if let problem = locationAccessProblem() {
            startStatus = .blocked(problem)
            return
        }
        if locationAuthorization() == .notDetermined {
            let waiting = StartStatus.blocked("Location finds your position for navigation. Allow it in the iOS request to continue.")
            startStatus = waiting
            askForLocation(toResume: { [weak self] in self?.startNavigation() }, while: { [weak self] in self?.startStatus == waiting })
            return
        }
        startStatus = .checking
        provider.checkStart(proposal.handle) { [weak self] check in
            guard let self, self.proposal?.handle == proposal.handle, case .preview = self.stage,
                  startStatus == .checking, !self.previewExpired else { return }
            switch check {
            case .ready:
                if let problem = locationAccessProblem() {
                    startStatus = .blocked(problem)
                    return
                }
                guard locationAuthorization() != .notDetermined else {
                    startStatus = .blocked("Location access is needed. Tap Start to request it again.")
                    return
                }
                commitStart(proposal, pending: pending)
            case .noCurrentFix:
                startStatus = .blocked("No current GPS fix. Move to open sky and tap Start again.")
            case .movedFromOrigin(let metres):
                startStatus = .blocked("You've moved \(metres) m from where this route starts. Recalculate before starting.")
            }
        }
    }

    private func commitStart(_ proposal: Proposal, pending: PendingDestination) {
        guard self.proposal?.handle == proposal.handle, !previewExpired else { return }
        let now = clock.wallNow
        recovery.recordPendingStart(proposal.context, reason: proposal.reason.rawValue, now: now)
        guard let selected = selectedRouteID,
              provider?.commitPreparedRoute(proposal.handle, option: selected) == true else {
            recovery.clearPendingStart()
            startStatus = .blocked("This route can't be started. Recalculate.")
            return
        }
        let chosen = routeOptions.first { $0.id == selected }?.expectedSeconds ?? 0
        monitor.acceptedSeconds = max(0, chosen - (routeOptions.map(\.expectedSeconds).min() ?? chosen))
        // No snapshot can have arrived yet: the provider emits only on later fixes.
        cancelStopSearch()
        coordinator.beginSession(proposal.session)
        proposal.expiry.cancel()
        self.proposal = nil
        let resumed = proposal.reason == .nextLeg || (proposal.reason == .recovery && rideStartedAt != nil)
        ride = proposal.context
        // Every figure from here on is about the way to the next stop, not to where the ride ends.
        let leg = Self.pending(for: proposal.context)
        stage = .navigating(leg)
        startStatus = .idle
        arrivalFinalized = false
        approachAnnounced = false
        recoveryOffer = nil
        voice.newRoute()
        voice.retry()
        liveActivity.start(destination: RideView.title(leg))
        // Everything the ride records is set up before guidance starts: the first fix
        // can arrive synchronously inside startGuidance() and may already be an arrival.
        if !resumed || rideStartedAt == nil { rideStartedAt = now }
        journeyStarted = true
        recovery.commit(proposal.context, startedAt: rideStartedAt ?? now, now: now)
        switch proposal.reason {
        case .nextLeg:
            history.continueRide(proposal.context.id)
            tracks.resume(proposal.context.id, at: now)
        case .recovery where resumed:
            history.resume(proposal.context.id, now: now)
            tracks.resume(proposal.context.id, at: now)
            describeResumedRide()
        default:
            history.begin(proposal.context.id, startedAt: rideStartedAt ?? now, now: now)
            tracks.begin(proposal.context.id, startedAt: now)
            describeRide(inGroup: group.isActive)
        }
        if let item = pending.inboxItem { inbox.consume(item) }
        holdRoutes()
        // Leaving the route without signal shouldn't have to wait for the engine to open.
        onDeviceRouter?.warmUp()
        bike.resumeIfGivenUp()
        lastRideFix = nil
        crashWatch.setRideActive(true)
        provider?.startGuidance()
        refreshWeather()
        updateCompanion()
        updateHealth()
        scheduleWake()
    }

    /// The route changed mid-ride (skip stop, add stop, new destination): new session, generation zero.
    private func commitReplacement(_ op: Operation) {
        let newJourney = op.context.id != ride?.id
        if newJourney { weather.end() } else { weather.pause() }
        let targetChanged = ride?.activeTarget != op.context.activeTarget
        coordinator.beginSession(op.session)
        let now = clock.wallNow
        if newJourney {
            if let old = ride {
                finishRecording(old.id, .endedByRider, startedAt: rideStartedAt)
                recovery.finish(old.id, now: now)
            }
            rideStartedAt = now
            history.begin(op.context.id, startedAt: now, now: now)
            tracks.begin(op.context.id, startedAt: now)
        } else {
            history.breakSegment()
        }
        monitor.acceptedSeconds = 0
        ride = op.context
        if newJourney { describeRide(inGroup: group.isActive) }
        stage = .navigating(op.pending)
        arrivalFinalized = false
        voice.newRoute()
        if newJourney || targetChanged { liveActivity.start(destination: RideView.title(op.pending)) }
        recovery.commit(op.context, startedAt: rideStartedAt ?? now, now: now)
        if let item = op.pending.inboxItem { inbox.consume(item) }
        holdRoutes()
        routeOperation = .idle
        guideOnNewRoute()
    }

    /// Calculates the current preview again (it expired or the rider moved).
    func recalculatePreview() {
        dropRecalculation()
        guard case .preview(let pending) = stage, let old = proposal else { return }
        cancelStopSearch()
        provider?.discardPrepared(old.handle)
        old.expiry.cancel()
        proposal = nil
        startStatus = .idle
        requestRoute(old.reason, context: old.context, pending: pending)
    }

    /// Cancel on the preview: back to where the rider came from, nothing requested.
    func cancelPreview() {
        guard case .preview(let pending) = stage else { return }
        weather.pause()
        if mode == .simulation { return stopNavigation() }
        guard let old = proposal else { return stopNavigation() }
        provider?.discardPrepared(old.handle)
        old.expiry.cancel()
        proposal = nil
        startStatus = .idle
        routeApproach = nil
        dropRecalculation()
        cancelStopSearch()
        routeOptions = []
        selectedRouteID = nil
        switch old.reason {
        case .nextLeg:
            stage = .atStop(pending)
        default:
            if let item = pending.inboxItem { inbox.setStatus(item, .pending) }
            if old.reason == .initial { ride = nil }
            stage = .choosing
        }
        updateHealth()
    }

    /// Recalculate from where the rider is now. Automatic triggers and repeated taps
    /// share the one in-flight calculation.
    func requestReroute(_ reason: RouteReason = .manual) {
        guard case .navigating(let pending) = stage, let ride, coordinator.session != nil, !arrivalFinalized else { return }
        if operation != nil { return }
        // Apple found no route from here; asking again by itself won't change that.
        if reason == .offRoute, case .failed(.offRoute, _) = routeOperation, !failedForNow, !failedForBlock { return }
        requestRoute(reason, context: ride, pending: pending)
    }

    func cancelRouteOperation() {
        guard let op = operation else { return }
        finishOperation(op)
        restoreReplacementInbox(op)
        provider?.cancelPreparation(op.id)
        record(.routeRequest(.cancelled))
        switch op.reason {
        case .initial, .recovery:
            stage = .choosing
        case .nextLeg:
            stage = .atStop(op.pending)
        default:
            break
        }
        routeOperation = .idle
        updateHealth()
    }

    func dismissRouteError() {
        if case .failed = routeOperation { routeOperation = .idle }
        updateHealth()
    }

    /// The end of a saved route has been reached, so it can be ridden the other way.
    var routeBack: SavedRouteRef? {
        guard isRiding, arrivalFinalized, let ref = ride?.savedRoute else { return nil }
        return SavedRouteRef(id: ref.id, reversed: !ref.reversed)
    }

    /// Ends this ride and previews the same route the other way. Friends stay connected.
    func rideBack() {
        guard let routeBack else { return }
        stopNavigation(keepingGroup: true)
        rideRoute(routeBack)
    }

    // MARK: Just ride

    /// Asks about recording, or says at once why a ride can't start.
    func askAboutFreeRide() {
        freeRideMessage = freeRideBlocker
        asksAboutFreeRide = freeRideMessage == nil
    }

    func continueFreeRideLocationRequest() {
        asksForFreeRideLocation = false
        let message = freeRideMessage
        askForLocation(toResume: { [weak self] in self?.askAboutFreeRide() },
                       while: { [weak self] in self?.stage == .choosing && self?.freeRideMessage == message })
    }

    func askForLocation(toResume resume: @escaping () -> Void, while isWanted: @escaping () -> Bool) {
        waitingForLocation = (isWanted, resume)
        askForLocation()
    }

    func locationAnswered() {
        guard locationAuthorization() != .notDetermined, let waiting = waitingForLocation else { return }
        waitingForLocation = nil
        if waiting.isWanted() { waiting.resume() }
    }

    func locationServicesRefreshed() {
        let problem = locationAccessProblem()
        let updated = problem ?? "Location access changed. Try again."
        func matches(_ message: String) -> Bool {
            [Self.checkingLocationServices, Self.servicesOff, Self.locationDenied, Self.locationRestricted, Self.precisionOff].contains(message)
        }
        if case .failed(let pending, let message) = stage, matches(message) { stage = .failed(pending, updated) }
        if let message = freeRideMessage, matches(message) { freeRideMessage = problem }
        if case .blocked(let message) = startStatus, matches(message) { startStatus = problem.map(StartStatus.blocked) ?? .idle }
        if let message = loop.message, matches(message) { loop.unavailable(updated) }
    }

    /// Out without a destination: recording, the map and the group, but no directions.
    /// `recording` turns GPS tracks on, for later rides too.
    func startFreeRide(recording: Bool = false) {
        guard stage == .choosing || isFailed else { return }
        freeRideMessage = freeRideBlocker
        guard freeRideMessage == nil, let provider else { return }
        if recording { tracks.setEnabled(true) }
        let now = clock.wallNow
        let ride = FreeRide(id: RideID(), startedAt: now)
        freeRide = ride
        freeRideTotals = RideAccumulator()
        stage = .freeRide
        selectedTab = .ride
        history.begin(ride.id, startedAt: now, now: now)
        tracks.begin(ride.id, startedAt: now)
        describeRide(inGroup: group.isActive)
        bike.resumeIfGivenUp()
        liveActivity.startFree(since: now, recording: isRecording)
        lastRideFix = nil
        crashWatch.setRideActive(true)
        provider.startRoaming()
        updateHealth()
        updateCompanion()
    }

    private var freeRideBlocker: String? {
        if mode == .simulation { return "Turn off Simulation mode first." }
        // Starting would close its recording for good.
        if recoveryOffer != nil { return "Resume or discard your unfinished ride first." }
        if let problem = locationAccessProblem() { return problem }
        if locationAuthorization() == .notDetermined {
            asksForFreeRideLocation = true
            return "Location is needed to show your position and speed on a ride."
        }
        return nil
    }

    var isRecording: Bool { tracks.isRecording || history.isRecording }
    var recordsRides: Bool { tracks.enabled || history.enabled }

    private func endFreeRide() {
        guard let ride = freeRide else { return }
        voice.reset()
        roadAlerts.stop()
        parker.rideEnds(at: provider?.lastFix?.sample)
        provider?.stop()
        finishRecording(ride.id, .completed, startedAt: ride.startedAt)
        freeRide = nil
        liveActivity.end()
        stage = .choosing
        group.leave()
        updateHealth()
    }

    /// Once ridden with a group it stays a group ride.
    private func describeResumedRide() {
        let known = history.recordedAbout ?? tracks.tracks.first { $0.id == ride?.id }?.about
        describeRide(inGroup: group.isActive || known?.inGroup == true)
    }

    /// Tells the recordings what kind of ride this is.
    private func describeRide(inGroup: Bool) {
        if let freeRide {
            let about = RideAbout(isFree: true, inGroup: inGroup)
            history.describe(freeRide.id, about)
            tracks.describe(freeRide.id, about)
        } else if let ride, journeyStarted, mode == .live {
            let about = RideAbout(title: keepsDestinations ? ride.itinerary.final.label : nil, inGroup: inGroup)
            history.describe(ride.id, about)
            tracks.describe(ride.id, about)
        }
    }

    private func finishRecording(_ id: RideID, _ outcome: RideSummary.Outcome, startedAt: Date?) {
        let now = clock.wallNow
        garage.flush()
        garageReminders.finishRide(now: now)
        if let startedAt, now.timeIntervalSince(startedAt) < Self.shortestKeptRide {
            if history.isRecording { history.delete(id) }
            if tracks.isRecording { tracks.delete(id) }
        }
        // Nothing is left to finish after a deletion.
        history.finish(outcome, now: now)
        tracks.finish(id, now: now)
    }

    func stopNavigation(keepingGroup: Bool = false) {
        crashWatch.setRideActive(false)
        if freeRide != nil { companion.end(); return endFreeRide() }
        roadAlerts.stop()
        weather.end()
        monitor.end()
        cancelStopSearch()
        signalRetry?.cancel()
        arrivalTimer?.cancel()
        offlineReplan?.cancel()
        if let op = operation {
            finishOperation(op)
            restoreReplacementInbox(op)
            provider?.cancelPreparation(op.id)
        }
        if let proposal {
            provider?.discardPrepared(proposal.handle)
            proposal.expiry.cancel()
            self.proposal = nil
        }
        let wasRiding: Bool = switch stage {
        case .navigating, .atStop: true
        default: false
        }
        if case .preview(let pending) = stage, let item = pending.inboxItem { inbox.setStatus(item, .pending) }
        coordinator.endSession()
        fixture?.stop()
        fixture = nil
        parker.rideEnds(at: provider?.lastFix?.sample)
        provider?.stop()
        updateNavigationState()
        voice.reset()
        liveActivity.end()
        if wasRiding || journeyStarted, !keepingGroup { group.leave() }
        if wasRiding || journeyStarted, let ride, mode == .live {
            finishRecording(ride.id, .endedByRider, startedAt: rideStartedAt)
            recovery.finish(ride.id, now: clock.wallNow)
            dropHeldRoutes()
        }
        ride = nil
        rideStartedAt = nil
        journeyStarted = false
        stage = .choosing
        routeOptions = []
        selectedRouteID = nil
        guidance = nil
        routeApproach = nil
        dropRecalculation()
        routeOperation = .idle
        startStatus = .idle
        previewExpired = false
        updateHealth()
        companion.end()
        scheduleWake()
    }

    // MARK: Stops

    /// Before the stop: go straight to whatever comes after it (new route, explicit).
    func skipStop() {
        guard case .navigating = stage, let ride, case .success(let next) = ItineraryPolicy.skipStop(ride) else { return }
        if mode == .simulation { return restartSimulation(next) }
        requestRoute(.replacement, context: next, pending: Self.pending(for: next))
    }

    /// At the stop: calculate the next leg; Start begins it.
    func continueJourney() {
        guard case .atStop = stage, let ride, case .success(let next) = ItineraryPolicy.continueJourney(ride) else { return }
        routeOperation = .idle
        if mode == .simulation {
            fixture = nil
            stage = .choosing
            beginSimulatedRoute(Self.pending(for: next), context: next)
            return
        }
        requestRoute(.nextLeg, context: next, pending: Self.pending(for: next), fix: .current)
    }

    /// The synthetic replay has no routes to prepare: the next leg starts at once.
    private func restartSimulation(_ next: RideContext) {
        fixture?.stop()
        coordinator.endSession()
        stage = .choosing
        beginSimulatedRoute(Self.pending(for: next), context: next)
        startNavigation()
    }

    /// Adds the next stop while riding (from the inbox or saved places).
    func addStop(_ stop: RideDestination, inboxItem: UUID? = nil) {
        guard case .navigating = stage, let ride else { return }
        guard !arrivalFinalized else {
            routeOperation = .failed(.replacement, "You've arrived. End this ride, then start a new one from there.")
            return
        }
        switch ItineraryPolicy.addStop(stop, to: ride) {
        case .success(let next):
            if mode == .simulation {
                if let inboxItem { inbox.consume(inboxItem) }
                return restartSimulation(next)
            }
            var pending = Self.pending(for: next)
            pending.inboxItem = inboxItem
            requestRoute(.replacement, context: next, pending: pending)
        case .failure(.tooManyStops):
            routeOperation = .failed(.replacement, "This ride already has \(Itinerary.maxStops) stops. Skip one first.")
        case .failure:
            routeOperation = .failed(.replacement, "A stop can't be added right now.")
        }
    }

    /// Replaces the final destination mid-ride. The old route stays until the new one is ready.
    func replaceDestination(with itemID: UUID) {
        guard case .navigating = stage else { return }
        guard !arrivalFinalized else {
            routeOperation = .failed(.replacement, "You've arrived. End this ride, then start a new one from there.")
            return
        }
        guard let item = inbox.item(itemID), let coordinate = item.coordinate,
              let context = RideContext(itinerary: Itinerary(final: RideDestination(
                coordinate: coordinate, label: item.label, provenance: .shared)), preferences: routePreferences)
        else { return }
        if mode == .simulation {
            inbox.consume(itemID)
            return restartSimulation(context)
        }
        var pending = Self.pending(for: context)
        pending.inboxItem = itemID
        requestRoute(.replacement, context: context, pending: pending)
    }

    private static func places(of context: RideContext) -> [Coordinate] {
        context.itinerary.stops.map(\.coordinate) + [context.itinerary.final.coordinate]
    }

    static func pending(for context: RideContext) -> PendingDestination {
        let target = context.activeTarget
        return PendingDestination(coordinate: target.coordinate, label: target.label, provenance: target.provenance,
                                  stops: context.itinerary.stops, savedRoute: context.savedRoute)
    }

    private func handleArrival() {
        guard !arrivalFinalized, let ride else { return }
        weather.pause()
        monitor.end()
        cancelStopSearch()
        switch ItineraryPolicy.arrival(ride) {
        case .reachedStop(let next):
            crashWatch.setRideActive(false)
            // End leg one completely: no calculation, no session, cleared dashboard,
            // nothing spoken for it. A reroute still running for leg one is retired
            // here so its gate ticket can't hold up Continue.
            retireOperation()
            self.ride = next
            stage = .atStop(Self.pending(for: next))
            liveActivity.end()
            coordinator.endSession()
            fixture?.stop()
            fixture = nil
            parker.rideEnds(at: provider?.lastFix?.sample, ridesOn: true)
            provider?.stop()
            voice.newRoute()
            history.breakSegment()
            history.checkpoint(now: clock.wallNow)
            garage.flush()
            tracks.pause()
            if mode == .live {
                recovery.commit(next, startedAt: rideStartedAt ?? clock.wallNow, now: clock.wallNow)
                // The leg behind is done with; the ones ahead may still be missing.
                heldRoutes.setActive(nil, to: next.activeTarget.coordinate, ride: next.id)
                saveHeldRoutes()
                fetchNextLeg()
            }
            guidance = nil
        case .completed:
            roadAlerts.stop()
            crashWatch.setRideActive(false)
            arrivalFinalized = true
            // Arrived: any recalculation still running is obsolete and must not commit afterwards.
            retireOperation()
            if mode == .live {
                finishRecording(ride.id, .completed, startedAt: rideStartedAt)
                recovery.finish(ride.id, now: clock.wallNow)
                dropHeldRoutes()
                restOnceParked()
            }
        case .ignored:
            break
        }
    }

    private func restOnceParked() {
        arrivalTimer = timers.schedule(after: Self.guidanceAfterArrival) { [weak self] in
            guard let self else { return }
            // Where the bike ends up can only be saved while positions still come.
            let isOnTheMove = bike.state.isReady || parker.isOnTheMove
            if parked.automatic, isOnTheMove { restOnceParked() } else { provider?.rest() }
        }
    }

    // MARK: Recovery

    /// Resume after an interruption: a fresh position measured after this tap, a new
    /// authorised route, a preview, then Start. Nothing old is restored as active.
    func resumeRecovery(usePending: Bool = true) {
        guard stage == .choosing, let offer = recoveryOffer else { return }
        let context: RideContext
        let startedAt: Date?
        switch offer {
        case .resume(let intent):
            context = intent.context
            startedAt = intent.startedAt
        case .unfinishedStart(let pending, let previous):
            if !usePending, let previous {
                context = previous.context
                startedAt = previous.startedAt
            } else {
                context = pending.context
                startedAt = previous?.context.id == context.id ? previous?.startedAt : nil
            }
        }
        guard mode == .live else { return }
        rideStartedAt = startedAt
        blocked = heldRoutes.blocked(ride: context.id)
        if context.phase == .atStop {
            recovery.clearPendingStart()
            ride = context
            // Leg two continues the recording only if leg one was being recorded under current consent.
            history.resume(context.id, now: clock.wallNow)
            tracks.resume(context.id, at: clock.wallNow)
            tracks.pause()
            journeyStarted = true
            describeResumedRide()
            recoveryOffer = nil
            stage = .atStop(Self.pending(for: context))
            fetchNextLeg()
            updateHealth()
            return
        }
        var pending = Self.pending(for: context)
        pending.resumesWithChange = usePending
        requestRoute(.recovery, context: context, pending: pending,
                     fix: FixRequirement(maxAge: 5, maxAccuracy: 50, measuredAfter: clock.wallNow))
    }

    private func lookForInterruptedRide() {
        recoveryOffer = recovery.offer(now: clock.wallNow).flatMap { history.isFinished($0.rideID) ? nil : $0 }
        if recoveryOffer == nil, !recovery.isUnavailable { heldRoutes.clear() }
    }

    func setRecoveryEnabled(_ on: Bool) {
        if !on, recoveryOffer != nil { discardRecovery() }
        recovery.setEnabled(on)
    }

    func discardRecovery() {
        recovery.discard()
        recoveryOffer = nil
        if let ride, journeyStarted, mode == .live, !arrivalFinalized {
            // What couldn't be read was left by an earlier ride. From now on this one can be kept.
            recovery.commit(ride, startedAt: rideStartedAt ?? clock.wallNow, now: clock.wallNow)
            saveHeldRoutes()
        } else {
            dropHeldRoutes()
        }
        tracks.closeAbandonedDrafts()
        updateHealth()
    }

    // MARK: Snapshots

    /// Only while the last position was on the route: off it, the progress stands still.
    var progressOnRoute: (line: RouteLine, along: Double)? {
        guard isRiding, guidance?.state == .active, let measured = guidance?.measurementAt, measured == provider?.lastFix?.measuredAt else { return nil }
        return provider?.riddenLine
    }

    private func guidancePositionIsEligible(_ fix: AdmittedFix?, measured: MonotonicInstant?) -> Bool {
        guard let fix, let measured, measured <= clock.now, fix.measuredAt <= clock.now,
              clock.now < measured + RideHealthEvaluator.maxMeasurementAge,
              clock.now < fix.measuredAt + RideHealthEvaluator.maxMeasurementAge,
              clock.now < fix.expiresAt, fix.sample.horizontalAccuracy.isFinite,
              (0...RideHealthEvaluator.maxGuidanceAccuracy).contains(fix.sample.horizontalAccuracy) else { return false }
        return true
    }

    private func receive(_ incoming: NavigationSnapshot) {
        var snapshot = incoming
        if mode == .live, snapshot.state == .active,
           !guidancePositionIsEligible(provider?.lastFix, measured: snapshot.measurementAt) {
            if snapshot.measurementAt == nil { snapshot.state = .noLocation }
            snapshot.step = nil
            snapshot.followingStep = nil
            snapshot.remainingMetres = nil
            snapshot.remainingSeconds = nil
            snapshot.destinationETA = nil
        }
        counters.snapshots += 1
        if case .success = coordinator.receive(snapshot) {
            guidance = snapshot
            if isRiding {
                routeApproach = provider?.approach
                if routeApproach == nil { approachAnnounced = false }
                // The rider found the way back, so the next time off the route is a new one.
                if snapshot.state == .active, case .failed(.offRoute, _) = routeOperation { routeOperation = .idle }
            }
            checkFasterRoute(snapshot)
            // It may have changed the route, and this turn belongs to the old one.
            guard coordinator.generation == snapshot.generation else { return updateNavigationState() }
            updateNavigationState()
            if let pending = pendingTrackFix, mode == .live, journeyStarted, isRiding, !arrivalFinalized,
               pending.session == snapshot.session, pending.generation == snapshot.generation,
               coordinator.session == pending.session, coordinator.generation == pending.generation,
               snapshot.measurementAt == pending.measuredAt, snapshot.observedAt == pending.measuredAt,
               clock.now >= pending.measuredAt, clock.now < pending.expiresAt,
               let navigation = TrackNavigation.capture(snapshot, intent: coordinator.intent,
                                                        delivery: coordinator.delivery, linkReady: bike.state.isReady) {
                pendingTrackFix = nil
                tracks.attachNavigation(navigation, timestamp: pending.timestamp)
            }
            if snapshot.state == .arrived, isRiding {
                updateHealth()
                updateCompanion()
                handleArrival()
            }
            updateHealth()
            if isRiding {
                if let routeApproach {
                    announceApproach(routeApproach)
                } else {
                    voice.handle(snapshot, eligible: health.directionEligible)
                }
                updateLiveActivity(snapshot)
            }
            // After the directions, which would cut it.
            updateBend(snapshot)
            refreshFasterOffer()
            updateCompanion()
            // This may be the last position for a while, and something has to notice when it is too old.
            scheduleWake()
        }
        updateNavigationState()
    }

    private func updateBend(_ snapshot: NavigationSnapshot) {
        var next = warnsOfBends && isRiding && !arrivalFinalized && health.directionEligible && snapshot.state == .active
            ? provider?.sharpBend : nil
        // The rider slows down for a turn that comes first.
        if let found = next, let turn = snapshot.step, turn.maneuver != .straight, turn.distanceMetres < found.distanceMetres { next = nil }
        monitor.showBend(next)
        tellDashboardWhatElseIsAhead()
    }

    /// For a display that has signs for a sharp bend and for somebody who needs help. The other dashboards have none.
    private func tellDashboardWhatElseIsAhead() {
        coordinator.bend = monitor.bend.map { .init(isLeft: $0.isLeft, isHairpin: $0.isHairpin) }
        coordinator.groupNeedsHelp = group.someoneNeedsHelp
    }

    private func announceApproach(_ approach: RouteApproach) {
        guard !approachAnnounced else { return }
        approachAnnounced = true
        let metres = Int(approach.metres)
        voice.announce(SpokenLine(
            "No directions from here. Your route is \(VoicePromptPlanner.spoken(metres)) to the \(approach.compass).",
            "Sin indicaciones desde aquí. Tu ruta está a \(VoicePromptPlanner.spoken(metres, in: .spanish)), hacia el \(approach.compass(in: .spanish))."),
            aboutRoute: true)
    }

    /// False when there is nothing current to say.
    @discardableResult
    func repeatInstruction() -> Bool {
        voice.repeatCurrent(eligible: health.directionEligible)
    }

    // MARK: Health

    private static let idleHealthInput = RideHealthInput(
        phase: .idle, position: .none, navigationState: .idle, intent: .clear(.noSession), route: .ok,
        link: .notPaired, delivery: .linkDown, voice: .off)

    /// When the position behind the direction on the Lock Screen stops being evidence, on the wall clock.
    /// "Arrived" or "No GPS" stay true, and iOS would put its own notice over them.
    private var staleDate: Date? {
        guard health.directionEligible || currentApproach != nil, let guidance, guidance.state != .arrived,
              let measured = guidance.measurementAt else { return nil }
        return clock.wallNow.addingTimeInterval((measured + RideHealthEvaluator.maxMeasurementAge).duration(since: clock.now).seconds)
    }

    /// The way to a route without directions to it; hidden like any direction when GPS isn't current.
    var currentApproach: RouteApproach? {
        health.items.contains { $0.kind == .position } ? nil : routeApproach
    }

    private func updateHealth() {
        let phase: RideHealthInput.Phase = switch stage {
        case .choosing: recoveryOffer == nil ? .idle : .recoveryOffered
        case .confirming, .failed, .freeRide: .idle
        case .requesting: .preparing
        case .preview: .preview
        case .navigating: .navigating
        case .atStop: .atStop
        }
        let position: RideHealthInput.Position
        if mode == .simulation {
            position = guidance?.measurementAt.map { .measured(age: clock.now.duration(since: $0), accuracy: 5) } ?? .none
        } else {
            switch locationAuthorization() {
            case .denied, .restricted:
                position = .permissionDenied
            default:
                if let fix = provider?.lastFix {
                    // Directions are only as fresh as the position they were worked out from.
                    let used = isRiding && guidance?.state == .active ? guidance?.measurementAt : nil
                    position = .measured(age: clock.now.duration(since: min(used ?? fix.measuredAt, fix.measuredAt)),
                                         accuracy: fix.sample.horizontalAccuracy)
                } else {
                    position = .none
                }
            }
        }
        let route: RideHealthInput.RouteStatus = switch routeOperation {
        case .idle: .ok
        case .preparing: .calculating
        case .failed(_, let message): .failed(message)
        }
        let link: RideHealthInput.Link = switch bike.state {
        case .ready: .ready
        case .connecting, .discovering, .needsCode, .checkingCode, .needsModel, .reconnecting, .scanning: .connecting
        default: bike.rememberedBikeID == nil ? .notPaired : .down
        }
        let voiceState: RideHealthInput.Voice = !voiceEnabled ? .off : (voice.holdReason.map { [voice] in .held($0, speakerCanHelp: voice.holds.contains(.speakerFallback)) } ?? .ok)
        let input = RideHealthInput(
            phase: phase, position: position, navigationState: navigationState, intent: intent, route: route,
            link: link, delivery: coordinator.delivery, voice: voiceState,
            approaching: routeApproach != nil, isHot: isHot)
        let next = RideHealthEvaluator.evaluate(input)
        if next != health { health = next }
        voice.setEligible(isRiding && health.directionEligible)
        if health.directionEligible { refreshFasterOffer() } else { monitor.setRoutineVisibility(false) }
        announceLostPosition()
    }

    /// Said once for each gap that lasts: without an arrow the rider may not notice that directions have stopped.
    private func announceLostPosition() {
        guard isRiding, mode == .live, !arrivalFinalized, guidance != nil, health.items.contains(where: { $0.kind == .position }) else {
            (positionLostAt, saidPositionLost) = (nil, false)
            return
        }
        let lost = positionLostAt ?? clock.now
        positionLostAt = lost
        guard !saidPositionLost, clock.now >= lost + Self.lostPositionNotice else { return }
        saidPositionLost = true
        voice.announce(SpokenLine("Directions are paused until GPS is back.", "Indicaciones en pausa hasta que vuelva el GPS."), aboutRoute: true)
    }

    private func isCurrent(_ snapshot: NavigationSnapshot) -> Bool {
        guard snapshot.state != .noLocation, let measured = snapshot.measurementAt else { return false }
        return clock.now < measured + RideHealthEvaluator.maxMeasurementAge
    }

    // MARK: Scheduling

    /// One wake at the earliest deadline anyone has; none when nothing is due.
    private func scheduleWake() {
        var deadlines: [MonotonicInstant] = []
        if let due = coordinator.nextDeadline { deadlines.append(due) }
        if fixture != nil, isRiding, !arrivalFinalized { deadlines.append(clock.now + Self.fixtureTick) }
        if isRiding, let measured = guidance?.measurementAt {
            let expiry = measured + RideHealthEvaluator.maxMeasurementAge
            if expiry > clock.now { deadlines.append(expiry) }
        }
        if let positionLostAt, !saidPositionLost { deadlines.append(positionLostAt + Self.lostPositionNotice) }
        guard let earliest = deadlines.min() else {
            wake?.cancel()
            wake = nil
            wakeAt = nil
            return
        }
        let at = max(earliest, clock.now + Self.minimumWake)
        if let wakeAt, wake != nil, wakeAt <= at { return }
        wake?.cancel()
        wakeAt = at
        wake = timers.schedule(after: at.duration(since: clock.now)) { [weak self] in self?.wakeUp() }
    }

    /// Processes everything due, in order: freshness and output first, then resends
    /// and status, then presentation. Reschedules itself only for future work.
    private func wakeUp() {
        wake = nil
        wakeAt = nil
        counters.wakes += 1
        fixture?.tick()
        coordinator.phoneStatus = customStatusEnabled && !diagnosticsLocked ? customPhoneStatus : currentPhoneStatus()
        tellDashboardWhatElseIsAhead()
        coordinator.tick()
        updateNavigationState()
        updateHealth()
        if isRiding, let guidance { updateLiveActivity(guidance) }
        updateCompanion()
        scheduleWake()
    }

    private func updateLiveActivity(_ snapshot: NavigationSnapshot) {
        liveActivity.update(snapshot, health: health, linkReady: bike.state.isReady, staleDate: staleDate,
                            approach: currentApproach, actions: lockScreenActions)
    }

    /// iOS may have paused the app: whatever was due meanwhile has to run before anything is shown or said.
    func catchUp() {
        wake?.cancel()
        wakeUp()
    }

    func foregroundSafetyCheck() {
        crashWatch.catchUp()
        crashWatch.refreshMotionStatus()
        catchUp()
        storageBecameAvailable()
        offlineMap.evaluate()
        // Those for the way on from a stop are too old after a night there.
        if case .atStop = stage { fetchNextLeg() }
        // The phone's region may have been changed meanwhile.
        provider?.setDrivingSide(activeDrivingSide)
        voice.retryIfAudible()
        bike.resumeIfGivenUp()
        group.checkConnection()
        if let freeRide { liveActivity.startFreeIfMissing(since: freeRide.startedAt, metres: freeRide.metres, recording: isRecording) }
        autoRide.resume()
    }

    func storageBecameAvailable() {
        openStoresAgain()
        updateWidgets()
        // It can only be resumed for a day, and the app may have been waiting for longer.
        if recoveryOffer != nil || recovery.isUnavailable && ride == nil {
            lookForInterruptedRide()
            updateHealth()
        }
    }

    /// Whatever couldn't be opened when the app started.
    private func openStoresAgain() {
        history.reopen(now: clock.wallNow)
        garage.reopen()
        if crashEmergency.reopen() { updateCrashPresentation() }
        garageReminders.refreshSoon(now: clock.wallNow)
        inbox.reopen(now: clock.wallNow)
        tracks.reopen()
        routes.reopen()
        parked.reopen()
        heldRoutes.reopen()
        packs.reopen()
        packs.network = packNetwork
        group.reopen()
        if !keepsDestinations { forgetDestinations() }
    }

    private func forgetDestinations() {
        history.forgetNames()
        tracks.forgetNames()
    }

    private func matchStatusProfile() {
        if coordinator.statusProfile != statusProfile { coordinator.statusProfile = statusProfile }
    }

    private func linkChanged() {
        let link = DiagnosticsLog.LinkSummary(bike.state)
        if link != lastLinkSummary {
            lastLinkSummary = link
            record(.link(link))
        }
        if !bike.state.isReady { handlebar.linkLost() }
        matchStatusProfile()
        if bike.state.isReady != bikeWasReady {
            bikeWasReady = bike.state.isReady
            if bikeWasReady {
                parker.bikeConnected()
                autoRide.bikeConnected()
            } else {
                parker.bikeLeft(at: provider?.lastFix?.sample, duringRide: isRiding || freeRide != nil)
                autoRide.bikeLeft()
            }
        }
        setup.linkSpoke()
        updateHealth()
        if isRiding, let guidance { updateLiveActivity(guidance) }
        updateCompanion()
        scheduleWake()
    }

    var activityUpdates: Int { liveActivity.updates }

    func resetCounters() {
        counters = EnergyCounters()
    }

    private func applyEnergyMode() {
        liveActivity.minimumInterval = energySaving || isHot ? 10 : 2
        provider?.setFollowAnimations(!energySaving && !isHot)
    }

    // MARK: Parked diagnostics

    /// Shows one synthetic frame for a few seconds, or as long as asked, without starting a navigation
    /// session, so the panel never locks itself. Refused while navigating.
    func sendTestFrame(_ maneuver: Maneuver, stepMetres: Int, roundaboutDirection: RoundaboutDirection? = nil, for hold: Duration? = nil) {
        // As on a ride: at the destination nothing is left of the way.
        let arrived = maneuver == .arrival
        let stepMetres = arrived ? 0 : stepMetres, remainingMetres = arrived ? 0 : 4_200, minutes = arrived ? 0 : 15
        let arrival = clock.wallNow.addingTimeInterval(TimeInterval(minutes * 60))
        if coordinator.driver != nil, bike.state.isReady {
            guard !diagnosticsLocked, coordinator.session == nil else { return }
            let at = ClusterClock(arrival, .current)
            coordinator.showTest(ClusterGuidance(phase: arrived ? .arrived : .turn, maneuver: maneuver,
                                                 roundaboutExit: roundaboutDirection == nil ? nil : 2, roundaboutDirection: roundaboutDirection,
                                                 stepMetres: stepMetres, remainingMetres: remainingMetres, remainingMinutes: minutes,
                                                 arrivalHour24: at.hour24, arrivalMinute: at.minute, roadText: arrived ? nil : "TEST"), for: hold)
            return
        }
        guard let icon = ManeuverMapper.icon(for: maneuver, stepMetres: stepMetres),
              let exit = ManeuverMapper.roundaboutExit(for: maneuver, direction: roundaboutDirection) else { return }
        let eta = Calendar.current.dateComponents([.hour, .minute], from: arrival)
        let hour24 = eta.hour ?? 0
        showDiagnostic(TbtFields(
            frameType: .navigation, icon: icon, isAM: hour24 < 12,
            stepMetres: stepMetres, totalMetres: remainingMetres,
            etaHour: hour24 % 12 == 0 ? 12 : hour24 % 12, etaMinute: eta.minute ?? 0,
            roundaboutExit: exit, text: arrived ? nil : "TEST"), for: hold)
    }

    /// A raw navigation frame from the Bluetooth console, held like a test frame.
    func sendConsoleFrame(_ frame: [UInt8]) -> String? {
        if let reason = diagnosticsLockReason { return reason }
        guard bike.state.isReady else { return "Bike not connected." }
        guard coordinator.driver == nil else { return "These frames are for Bajaj dashboards only." }
        guard TbtFrame.hasValidChecksum(frame) else { return "Checksum is wrong. Turn on Fix checksum." }
        guard coordinator.showDiagnosticFrame(frame) else { return "Refused: a ride session is active." }
        if let summary = TbtFrameSummary(frame: frame) {
            recentFrames.insert(SentFrame(summary: summary), at: 0)
            if recentFrames.count > 20 { recentFrames.removeLast() }
        }
        return nil
    }

    /// Bench: a new clear whose own Bluetooth answer can be checked.
    func requestFreshClear() -> Int? {
        guard diagnosticsLockReason == nil, bike.state.isReady else { return nil }
        return coordinator.requestFreshClear()
    }

    func clearRequestOutcome(_ id: Int) -> DashboardDelivery? {
        coordinator.clearRequestOutcome(id)
    }

    @discardableResult
    func clearTestFrame() -> String? {
        if let reason = diagnosticsLockReason { return reason }
        guard bike.state.isReady else { return "Bike not connected." }
        guard coordinator.requestFreshClear() != nil else { return "The clear couldn't be sent." }
        return nil
    }

    /// Leaving bench tools should stop a running test, without sending another clear if it already ended.
    func stopTestFrame() {
        if coordinator.isShowingDiagnosticFrame { coordinator.stopDiagnosticFrame() }
    }

    /// Bench probe for the unproven roundabout nibble: roundabout icon plus a raw 0-15
    /// value, held for a few seconds. Parked use only.
    func sendRoundaboutProbe(rightGlyph: Bool, nibble: Int) {
        let fields = TbtFields(frameType: .navigation,
                               icon: rightGlyph ? ClusterIcon.roundaboutRight : ClusterIcon.roundaboutLeft,
                               isAM: true, stepMetres: 300, totalMetres: 4_200, etaHour: 9, etaMinute: 30)
        showDiagnostic(fields, roundaboutNibble: nibble)
    }

    private func showDiagnostic(_ fields: TbtFields, roundaboutNibble: Int? = nil, for hold: Duration? = nil) {
        guard !diagnosticsLocked, coordinator.session == nil, coordinator.driver == nil,
              var frame = try? TbtFrame.encode(fields) else { return }
        if let roundaboutNibble {
            guard let probed = TbtFrame.withRoundaboutNibble(frame, roundaboutNibble) else { return }
            frame = probed
        }
        guard coordinator.showDiagnosticFrame(frame, for: hold), let summary = TbtFrameSummary(frame: frame) else { return }
        recentFrames.insert(SentFrame(summary: summary), at: 0)
        if recentFrames.count > 20 { recentFrames.removeLast() }
    }

    private var customPhoneStatus: PhoneStatus {
        PhoneStatus(volume: customVolume, batteryBars: customBatteryBars, signal: customSignal,
                    rawOverrides: GeneralStatusEncoder.parseOverrides(customRawBytes) ?? [:])
    }

    /// Sends the status packet now (with custom values when enabled).
    func sendStatusNow() {
        guard !diagnosticsLocked else { return }
        coordinator.phoneStatus = customStatusEnabled ? customPhoneStatus : currentPhoneStatus()
        coordinator.sendStatusNow()
    }

    func useSearchSuggestion(_ suggestion: PlaceSearch.Suggestion) {
        search.resolve(suggestion) { [weak self] coordinate, name in
            self?.propose(coordinate, label: name, provenance: .searchResult)
            self?.search.clear()
        }
    }

    /// The Bluetooth console is sending its own status packets; the app's pause meanwhile.
    func holdStatusForConsole(_ hold: Bool) {
        guard hold != consoleHoldsStatus else { return }
        consoleHoldsStatus = hold
        updateStatusPause()
        if statusProfile != nil {
            console.note(hold ? "App's status packets paused for this test." : "App's status packets resumed.")
        }
    }

    /// A call never stops navigation: guidance, dashboard arrows and voice carry on.
    /// Only the app's phone-status packets (which say "no call") pause, for the whole
    /// call and at least 15 s from the first ring, so the dashboard keeps showing it.
    private func callChanged(_ active: Bool, anotherBegan: Bool) {
        voice.callChanged(active)
        updateHealth()
        guard active != callInProgress || active && anotherBegan else { return }
        callInProgress = active
        if active {
            callHoldUntil = clock.now + Self.callHoldMinimum
            callHoldTimer?.cancel()
            callHoldTimer = timers.schedule(after: Self.callHoldMinimum) { [weak self] in
                guard let self else { return }
                callHoldUntil = nil
                callHoldTimer = nil
                updateStatusPause()
                if !callInProgress, statusProfile != nil { console.note("Call over: status packets resumed.") }
            }
        }
        updateStatusPause()
        guard statusProfile != nil else { return }
        if active {
            console.note("Phone call: status packets paused so the dashboard keeps the call.")
        } else {
            console.note(callHoldUntil == nil ? "Call over: status packets resumed."
                                              : "Call over: status packets resume 15 s after it started ringing.")
        }
    }

    /// Status packets pause while a call (and its 15 s minimum) or the console holds them.
    private func updateStatusPause() {
        let callHold = callInProgress || callHoldUntil.map { clock.now < $0 } ?? false
        coordinator.statusPaused = callHold || consoleHoldsStatus
    }

    var statusPaused: Bool { coordinator.statusPaused }

    func allowPhoneSpeaker() {
        voice.allowSpeaker()
        updateHealth()
    }

    func setStatusProfile(_ profile: GeneralStatusProfile?) {
        statusChoice = profile?.rawValue ?? "off"
        defaults.set(statusChoice, forKey: Self.statusProfileKey)
        coordinator.statusProfile = profile
    }

    func diagnosticsExport() -> String {
        let info = Bundle.main.infoDictionary ?? [:]
        let version = "\(info["CFBundleShortVersionString"] as? String ?? "?") (\(info["CFBundleVersion"] as? String ?? "?"))"
        return diagnostics.export(
            appVersion: version,
            sdkVersion: provider.flatMap { p in p.sdkVersion.map { "\(p.name) \($0)" } ?? p.name },
            osVersion: ProcessInfo.processInfo.operatingSystemVersionString,
            openedAt: clock.wallNow.addingTimeInterval(-clock.now.offset.seconds)
        )
    }

    func clearDiagnostics() {
        diagnostics.removeAll()
    }

    // MARK: Plumbing

    private func record(_ event: DiagnosticsLog.Event) {
        diagnostics.record(event, at: clock.now)
    }

    private func updateNavigationState() {
        let state = coordinator.navigationState
        if state != navigationState {
            navigationState = state
            record(.navigationState(state))
        }
    }

    private func persistFavourites() {
        defaults.store(favourites, forKey: Self.favouritesKey)
    }

    /// Real battery bars and media volume for the status packet; defaults when unknown (simulator).
    func currentPhoneStatus() -> PhoneStatus {
        let level = UIDevice.current.batteryLevel
        let volume = AVAudioSession.sharedInstance().outputVolume
        return PhoneStatus(
            volume: Int((volume * 15).rounded()),
            batteryBars: level < 0 ? 3 : GeneralStatusFields.batteryBars(forLevel: Double(level)),
            signal: connectivity.isOnline ? networkBars() : 0
        )
    }

    static func message(for denial: RouteRequestDenial) -> String {
        switch denial {
        case .providerDisabled(let reason): "Live navigation is off: \(reason)."
        case .requestInFlight: "A route request is already in progress."
        case .tooSoon: "Please wait a moment before requesting another route."
        case .invalidDestinationCount: "No destination selected."
        case .dailyLimitReached(let limit): "Daily limit of \(limit) destinations reached. It resets at midnight."
        case .monthlyLimitReached(let limit): "Monthly limit of \(limit) destinations reached."
        }
    }

    static func summary(for failure: RouteRequestFailure) -> DiagnosticsLog.RouteRequestSummary {
        switch failure {
        case .noTwoWheelerRoute, .noRoute, .unreachable: .failedNoRoute
        case .network, .noOfflineMap: .failedNetwork
        case .quotaExceeded: .failedQuota
        case .keyNotAuthorized: .failedKey
        case .cancelled: .cancelled
        case .blocked: .failedNoRoute
        case .throttled, .locationUnavailable, .timedOut, .other: .failedOther
        }
    }
}

/// Persists route-request counters locally. They reset on reinstall, so they are
/// a guard rail, not a spend guarantee.
final class UserDefaultsUsageCounterStore: UsageCounterStore {
    private let defaults: UserDefaults
    private let key = "routeUsageCounters"

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    func load() -> UsageCounters? {
        defaults.data(forKey: key).flatMap { try? JSONDecoder().decode(UsageCounters.self, from: $0) }
    }

    func save(_ counters: UsageCounters) {
        defaults.store(counters, forKey: key)
    }
}
