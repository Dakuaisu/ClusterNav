import CoreBluetooth
import Foundation
import Observation
import RideCore

struct DiscoveredBike: Identifiable, Equatable {
    let id: UUID
    var name: String
    var rssi: Int
    /// A guess from the name; the bike's services decide once connected.
    var kind: ClusterProfile? { ClusterProfile.likely(name: name) }
}

struct GattCharacteristicInfo: Identifiable, Equatable {
    let id: String
    let serviceID: String
    let properties: CharacteristicProperties

    static func == (a: Self, b: Self) -> Bool { a.id == b.id && a.serviceID == b.serviceID && a.properties == b.properties }
}

struct GattServiceInfo: Identifiable, Equatable {
    let id: String
    var characteristics: [GattCharacteristicInfo]
}

/// Results of console operations, reported back to the Bluetooth console.
enum ConsoleLinkEvent {
    /// The bike acknowledged (or rejected) an acknowledged write.
    case wrote(characteristic: String, error: String?)
    /// Handed to Bluetooth without any acknowledgement from the bike.
    case submitted(characteristic: String)
    case read(characteristic: String, bytes: [UInt8]?, error: String?)
    case explored([GattServiceInfo])
}

/// Owns the CoreBluetooth link to the cluster: bounded discovery, explicit bike
/// selection by peripheral identifier (never by name alone), characteristic
/// validation, state restoration and bounded reconnection. Every delegate callback
/// arrives on the main queue and is handled on the main actor.
@MainActor
@Observable
final class BikeConnection: NSObject {
    private(set) var state: BikeLinkState = .idle {
        didSet { if state != oldValue { onStateChange?(state) } }
    }
    @ObservationIgnored var onStateChange: ((BikeLinkState) -> Void)?
    private(set) var discovered: [DiscoveredBike] = []
    private(set) var rememberedBikeID: UUID?
    /// As the rider saw it in the scan.
    private(set) var rememberedBikeName: String?
    /// What kind of dashboard the remembered bike has. Bikes from before there was a choice are Bajaj ones.
    private(set) var profile = ClusterProfile.bajaj
    private(set) var tvsModel: TVSModel?
    /// Of a Bajaj. Guessed from the name until the first connection.
    private(set) var hasColourScreen = false
    /// Filled by `exploreGatt()` for the Bluetooth console.
    private(set) var gattServices: [GattServiceInfo] = []
    @ObservationIgnored var onConsoleEvent: ((ConsoleLinkEvent) -> Void)?
    @ObservationIgnored var onWriteEvent: ((ClusterWriteEvent) -> Void)?
    /// How long the bike took to answer one of the app's own writes.
    @ObservationIgnored var onWriteAnswered: ((_ milliseconds: Int) -> Void)?
    /// A press on the dashboard's own buttons.
    @ObservationIgnored var onButton: ((HandlebarEvent) -> Void)?
    /// Just before a link opens, when it is known what kind of dashboard this is.
    @ObservationIgnored var beforeOpening: (() -> Void)?
    @ObservationIgnored private var exploring = false
    /// Services whose characteristics are still to be reported, for the console or before the link opens.
    @ObservationIgnored private var unread: Set<ObjectIdentifier> = []
    @ObservationIgnored private var router = WriteCompletionRouter()

    @ObservationIgnored private let coordinator: SessionCoordinator
    @ObservationIgnored private let clock: RideClock
    @ObservationIgnored private let timers: RideTimers
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let policy = ReconnectPolicy()
    /// Tests bring their own.
    @ObservationIgnored private let radio: (any BikeCentral)?
    @ObservationIgnored private var central: (any BikeCentral)?
    @ObservationIgnored private var peripheral: (any BikePeripheral)?
    @ObservationIgnored private var otherRestored: [any BikePeripheral] = []
    @ObservationIgnored private(set) var radioIsWaiting = false
    @ObservationIgnored private var scansWhenOn = false
    @ObservationIgnored private var transport: CoreBluetoothClusterTransport?
    @ObservationIgnored private var pump: ClusterWritePump?
    @ObservationIgnored private var driver: (any ClusterDriver)?
    @ObservationIgnored private var handshake: TripperHandshake?
    @ObservationIgnored private var session: (any ClusterSession)?
    @ObservationIgnored private var steps: [ClusterStep] = []
    @ObservationIgnored private var waitingFor: ClusterStep?
    @ObservationIgnored private var stepTimer: TimerToken?
    @ObservationIgnored private var answerTimer: TimerToken?
    @ObservationIgnored private var podTimer: TimerToken?
    @ObservationIgnored private var podPackets: [[UInt8]] = []
    @ObservationIgnored private var podRounds = 0
    /// How often in a row the Pod wasn't ready for the next packet.
    @ObservationIgnored private var podWaits = 0
    @ObservationIgnored private(set) var replies: PodReplies?
    /// Tests offer the reply service themselves.
    @ObservationIgnored private let offerReplies: (() -> Void)?
    /// Packets sent to a Pod before the pump took over, whose answers are still to come.
    @ObservationIgnored private var podAnswersDue = 0
    /// Packets of the greeting that the bike has yet to confirm.
    @ObservationIgnored private var greetingsDue = 0
    /// Keys the keychain wouldn't take yet.
    @ObservationIgnored private var unsavedKeys: [UUID: [UInt8]] = [:]
    /// Found while the link is checked, before anything is written.
    @ObservationIgnored private var checked: (info: ClusterLinkInfo, write: CBCharacteristic)?
    @ObservationIgnored private var wantConnection = false
    @ObservationIgnored private var releasingLink = false
    /// The old bike is being let go so that another can be connected.
    private(set) var isSwitching = false
    @ObservationIgnored private var bikeAfterRelease: (any BikePeripheral)?
    /// The next bike has yet to be found.
    @ObservationIgnored private var looksAfterRelease = false
    /// The bike's name stays on the screen until its last clear is out.
    @ObservationIgnored private var forgetsAfterRelease = false
    /// iOS no longer knows this bike, so it is looked for in the air.
    @ObservationIgnored private var lookingFor: UUID?
    @ObservationIgnored private var lookTimer: TimerToken?
    @ObservationIgnored private var wasNotFound = false
    @ObservationIgnored private var scanTimeout: TimerToken?
    @ObservationIgnored private var retryTimer: TimerToken?
    @ObservationIgnored private var discoveryTimeout: TimerToken?
    @ObservationIgnored private var lifecycle = BikeLinkLifecycle()

    static let restoreIdentifier = "com.n250ride.cluster-central"
    private static let rememberedKey = "rememberedBikeID"
    private static let nameKey = "rememberedBikeName"
    private static let profileKey = "rememberedBikeKind"
    private static let tvsKey = "rememberedTVSModel"
    private static let colourKey = "rememberedBikeHasColourScreen"
    /// Bikes that have been greeted, or have accepted their code, before.
    private static let knownKey = "bikesThatKnowThisPhone"
    private static let scanDuration: Duration = .seconds(10)
    private static let connectTimeout: Duration = .seconds(15)
    private static let discoveryLimit: Duration = .seconds(15)
    private static let answerLimit: Duration = .seconds(3)
    /// Stands in for a name iOS doesn't know.
    static let unnamed = "Connected device"

    private let navigationUUID = CBUUID(string: ClusterGATT.navigation)
    private let statusUUID = CBUUID(string: ClusterGATT.generalStatus)
    /// Button channel (read-only on Pulsar clusters); discovered up front for the console.
    private let controlUUID = CBUUID(string: "0A10676E-6972-6565-6E69-676E4543544F")

    /// `waitsForRider`: the first use of the radio makes iOS ask for permission, so it is put
    /// off until the rider looks for a bike.
    init(coordinator: SessionCoordinator, clock: RideClock, timers: RideTimers, defaults: UserDefaults = .standard, startRadio: Bool = true,
         waitsForRider: Bool = false, radio: (any BikeCentral)? = nil, offerReplies: (() -> Void)? = nil) {
        self.coordinator = coordinator
        self.clock = clock
        self.timers = timers
        self.defaults = defaults
        self.radio = radio
        self.offerReplies = offerReplies
        rememberedBikeID = defaults.string(forKey: Self.rememberedKey).flatMap(UUID.init(uuidString:))
        rememberedBikeName = defaults.string(forKey: Self.nameKey).flatMap { $0 == Self.unnamed ? nil : $0 }
        profile = defaults.string(forKey: Self.profileKey).flatMap(ClusterDriverID.init(rawValue:)).map(ClusterProfile.profile) ?? .bajaj
        tvsModel = defaults.string(forKey: Self.tvsKey).flatMap(TVSModel.init(rawValue:))
        hasColourScreen = defaults.bool(forKey: Self.colourKey)
        super.init()
        coordinator.blinksCloseTurns = !hasColourScreen
        radioIsWaiting = startRadio && waitsForRider
        if startRadio, !waitsForRider { turnOnRadio() }
        coordinator.onWriteEvent = { [weak self] event in
            self?.onWriteEvent?(event)
            switch event {
            case .unhealthy, .timedOut:
                // A timed-out acknowledged write leaves the link's ordering unknown:
                // retire it and start clean (the new link clears before anything else).
                self?.dropLinkForReconnect()
            default:
                break
            }
        }
    }

    private func turnOnRadio() {
        radioIsWaiting = false
        if let radio { return central = radio }
        var options: [String: Any] = [CBCentralManagerOptionShowPowerAlertKey: true]
        #if os(iOS)
        options[CBCentralManagerOptionRestoreIdentifierKey] = Self.restoreIdentifier
        #endif
        central = CBCentralManager(delegate: self, queue: .main, options: options)
    }

    // MARK: User actions

    /// Foreground-only bounded scan. The custom service may not be advertised, so
    /// the scan is unfiltered; nothing connects until the rider picks a bike.
    /// The remembered bike goes on being connected meanwhile.
    func scan() {
        if radioIsWaiting { turnOnRadio() }
        guard let central, !releasingLink else { return }
        switch state {
        case .discovering, .needsCode, .checkingCode, .needsModel, .ready: return
        case .unavailable, .idle, .scanning, .connecting, .reconnecting, .failed: break
        }
        guard central.state == .poweredOn else {
            scansWhenOn = central.state == .unknown || central.state == .resetting
            return
        }
        var listed = Set<UUID>()
        discovered = ClusterProfile.all.flatMap { profile in
            central.connected(offering: CBUUID(string: profile.service)).filter { profile.accepts(name: $0.name) }
        }
            .filter { listed.insert($0.identifier).inserted }
            .map { DiscoveredBike(id: $0.identifier, name: $0.name ?? Self.unnamed, rssi: 0) }
        central.scanForAnything()
        state = .scanning
        scanTimeout?.cancel()
        scanTimeout = timers.schedule(after: Self.scanDuration) { [weak self] in self?.stopScan() }
    }

    func stopScan() {
        scansWhenOn = false
        scanTimeout?.cancel()
        if lookingFor == nil, let central, central.isScanning { central.stopScan() }
        if state == .scanning { state = attempt }
    }

    /// What the link to the remembered bike is doing, with or without a scan beside it.
    private var attempt: BikeLinkState {
        guard wantConnection else { return .idle }
        return lifecycle.retryAttempt == 0 ? .connecting : .reconnecting(attempt: lifecycle.retryAttempt)
    }

    private func showAttempt() {
        if state != .scanning { state = attempt }
    }

    func select(_ bike: DiscoveredBike) {
        let isNew = bike.id != rememberedBikeID
        if isNew { setTVSModel(nil) }
        forgetsAfterRelease = false
        rememberedBikeID = bike.id
        defaults.set(bike.id.uuidString, forKey: Self.rememberedKey)
        remember(name: bike.name == Self.unnamed ? nil : bike.name)
        if let kind = bike.kind ?? (isNew ? .bajaj : nil) { remember(kind) }
        rememberColourScreen(!isNew && hasColourScreen || Self.hasColourScreen(name: bike.name, characteristics: []))
        if isNew { stopLooking() }
        stopScan()
        connectRemembered()
    }

    private func setTVSModel(_ model: TVSModel?) {
        tvsModel = model
        defaults.set(model?.rawValue, forKey: Self.tvsKey)
    }

    /// Nothing is sent to a TVS until its rider has said which one it is.
    func chooseTVSModel(_ model: TVSModel) {
        guard profile.id == .tvsNtorq, model != tvsModel else { return }
        setTVSModel(model)
        if state == .needsModel, let peripheral, let service = peripheral.services?.first(where: { $0.uuid == CBUUID(string: profile.service) }) {
            state = .discovering
            startDiscoveryTimeout(for: peripheral)
            check(service, as: profile)
        } else if state.isReady || state == .needsModel || checked != nil {
            startOver()
        }
    }

    /// Takes the arrow away in the packets this link was opened with, then connects again.
    private func startOver() {
        guard let peripheral, lifecycle.isCurrent(peripheral.identifier) else { return connectRemembered() }
        releaseLink(thenConnect: peripheral)
    }

    private func remember(name: String?) {
        rememberedBikeName = name
        defaults.set(name, forKey: Self.nameKey)
    }

    private var names: [String] { [rememberedBikeName, peripheral?.name].compactMap { $0 } }

    /// Which model of its dashboard this is, as far as the app can tell. Never a name or a serial number.
    var checkedModel: String? {
        switch profile.id {
        case .bajajOTC: hasColourScreen ? "colour" : "one-colour"
        case .suzukiConnect: names.lazy.compactMap { SuzukiModel(name: $0) }.first.map { "\($0.name) (\($0.code))" }
        case .tvsNtorq: tvsModel?.rawValue
        default: nil
        }
    }

    private func remember(_ found: ClusterProfile) {
        profile = found
        defaults.set(found.id.rawValue, forKey: Self.profileKey)
    }

    private func rememberColourScreen(_ found: Bool) {
        hasColourScreen = found
        defaults.set(found, forKey: Self.colourKey)
        coordinator.blinksCloseTurns = !found
    }

    private func remember(key: [UInt8]) {
        guard let id = rememberedBikeID else { return }
        unsavedKeys[id] = BikeKeys.save(key, for: id) ? nil : key
    }

    private func loadKey() -> [UInt8]? {
        guard let id = rememberedBikeID else { return nil }
        guard let key = unsavedKeys[id] else { return BikeKeys.load(id) }
        remember(key: key)
        return key
    }

    private var knowsThisPhone: Bool {
        get { rememberedBikeID.map { (defaults.stringArray(forKey: Self.knownKey) ?? []).contains($0.uuidString) } ?? false }
        set {
            guard let id = rememberedBikeID?.uuidString else { return }
            let others = (defaults.stringArray(forKey: Self.knownKey) ?? []).filter { $0 != id }
            defaults.set(newValue ? others + [id] : others, forKey: Self.knownKey)
        }
    }

    /// `automatically`: nobody asked just now, so nobody is told when the bike isn't there.
    func connectRemembered(automatically: Bool = false) {
        if radioIsWaiting, rememberedBikeID != nil { return turnOnRadio() }
        guard let id = rememberedBikeID, releasingLink || !lifecycle.isCurrent(id), let central, central.state == .poweredOn else { return }
        // One that iOS gave back at the start may be in neither list.
        let held = peripheral.flatMap { $0.identifier == id ? $0 : nil }
        guard let target = held ?? central.known(id) ?? connectedElsewhere(id) else { return look(for: id, automatically: automatically) }
        lifecycle.resetRetryBudget()
        if releasingLink || (peripheral.map { lifecycle.isCurrent($0.identifier) } ?? false) {
            releaseLink(thenConnect: target)
        } else {
            wantConnection = true
            connect(target)
        }
    }

    private func connectedElsewhere(_ id: UUID) -> (any BikePeripheral)? {
        ClusterProfile.all.lazy.compactMap { [central] in
            central?.connected(offering: CBUUID(string: $0.service)).first { $0.identifier == id }
        }.first
    }

    /// iOS forgets devices it isn't paired with after a while, or when Bluetooth is reset. The next
    /// advertisement brings them back.
    private func look(for id: UUID, automatically: Bool) {
        if let peripheral, peripheral.identifier != id, lifecycle.isCurrent(peripheral.identifier) {
            releaseLink(thenConnect: nil)
            looksAfterRelease = releasingLink
            isSwitching = releasingLink
        }
        guard !releasingLink, lookingFor == nil, let central else { return }
        lifecycle.resetRetryBudget()
        (lookingFor, wantConnection) = (id, true)
        showAttempt()
        if !central.isScanning { central.scanForAnything() }
        lookTimer = timers.schedule(after: Self.connectTimeout) { [weak self] in
            guard let self else { return }
            stopLooking()
            (wantConnection, wasNotFound) = (false, true)
            if state != .scanning { state = automatically ? .idle : .failed(.connectTimeout) }
        }
    }

    private func stopLooking() {
        wasNotFound = false
        lookTimer?.cancel()
        guard lookingFor != nil else { return }
        lookingFor = nil
        if state != .scanning, let central, central.isScanning { central.stopScan() }
    }

    /// Another chance after repeated failures, when the rider is back or sets off.
    func resumeIfGivenUp() {
        if case .failed(.gaveUp) = state { return connectRemembered() }
        if wasNotFound { connectRemembered(automatically: true) }
    }

    func disconnect() {
        stopLooking()
        wantConnection = false
        stopScan()
        releaseLink(thenConnect: nil)
    }

    var linkEpoch: Int { lifecycle.epoch }

    /// Clears the remembered bike; the rider must scan and pick again.
    func forgetBike() {
        knowsThisPhone = false
        if let rememberedBikeID {
            BikeKeys.delete(rememberedBikeID)
            unsavedKeys[rememberedBikeID] = nil
        }
        for key in [Self.rememberedKey, Self.nameKey, Self.profileKey, Self.tvsKey, Self.colourKey] { defaults.removeObject(forKey: key) }
        forgetsAfterRelease = true
        disconnect()
    }

    private func forgetIdentity() {
        forgetsAfterRelease = false
        peripheral?.delegate = nil
        peripheral = nil
        rememberedBikeID = nil
        rememberedBikeName = nil
        tvsModel = nil
        profile = .bajaj
        hasColourScreen = false
        coordinator.blinksCloseTurns = true
        coordinator.forgetDriver()
        replies?.stop()
        replies = nil
    }

    /// Keep the old link alive just long enough for its final stop write. A
    /// second user action supersedes the queued destination without restarting the drain.
    private func releaseLink(thenConnect target: (any BikePeripheral)?) {
        wantConnection = target != nil
        bikeAfterRelease = target
        looksAfterRelease = false
        greetingsDue = 0
        retryTimer?.cancel()
        let switches = target.map { $0.identifier != peripheral?.identifier } ?? false
        guard !releasingLink else { return isSwitching = switches }
        guard state.isReady, pump != nil, central == nil || peripheral?.state == .connected else { return finishLinkRelease() }
        releasingLink = true
        isSwitching = switches
        coordinator.clearForLinkRelease { [weak self] in self?.finishLinkRelease() }
    }

    private func finishLinkRelease(cancelPeripheral: Bool = true) {
        releasingLink = false
        isSwitching = false
        let (next, looks) = (bikeAfterRelease, looksAfterRelease)
        (bikeAfterRelease, looksAfterRelease) = (nil, false)
        let old = peripheral.flatMap { lifecycle.isCurrent($0.identifier) ? $0 : nil }
        if old != nil || pump != nil { tearDownLink() }
        old?.delegate = nil
        if let old, cancelPeripheral { central?.cancelConnection(old) }
        if forgetsAfterRelease { forgetIdentity() }
        guard let next, central?.state == .poweredOn else {
            if case .unavailable = state { return }
            state = .idle
            if looks { connectRemembered() }
            return
        }
        guard cancelPeripheral, next.identifier == old?.identifier else { return connect(next) }
        // iOS reports the end of the old link a little later, and it would pass for the end of the new one.
        state = attempt
        let epoch = lifecycle.epoch
        retryTimer = timers.schedule(after: .seconds(1)) { [weak self] in
            guard let self, wantConnection, lifecycle.epoch == epoch else { return }
            connect(next)
        }
    }

    // MARK: Bluetooth console (parked bike only; the console enforces when)

    /// Firmware updates. Texas Instruments' families were seen on Pulsar clusters: OAD image transfer and control
    /// (F000FFC_) and OAD reset (F000FFD_). The rest are Nordic's old and new service, MCUmgr, Silicon Labs and Dialog.
    private static let firmware = ["F000FFC", "F000FFD", "00001530-1212-EFDE-1523-785FEABCD123", "FE59",
                                   "8D53DC1D-1DB7-4CD3-868B-8A527460AA84", "1D14D6EE-FD63-4FA1-BFA4-8F47B42119F0", "FEF5"]

    /// Never written to, because a bad write could brick the dashboard.
    static func isBlocked(_ characteristic: String) -> Bool {
        let id = characteristic.uppercased()
        return firmware.contains { id.hasPrefix($0) }
    }

    /// Also refuses any characteristic inside a firmware-update service, whatever its own UUID.
    static func isBlocked(_ characteristic: String, service: String) -> Bool {
        isBlocked(characteristic) || isBlocked(service)
    }

    func exploreGatt() {
        guard !releasingLink, state.isReady, !exploring, let peripheral else { return }
        exploring = true
        peripheral.discoverServices(nil)
    }

    /// Writes raw bytes; returns a reason when refused. Navigation frames go through
    /// the session (so they are held and cleared like test frames), and the status
    /// channel only while the app is not sending its own status packets.
    func rawWrite(_ bytes: [UInt8], to uuid: String, withResponse: Bool) -> String? {
        guard !releasingLink else { return "The bike is disconnecting." }
        guard state.isReady, let peripheral else { return "Bike not connected." }
        guard driver == nil else { return "These tests are for Bajaj dashboards only." }
        guard !Self.isBlocked(uuid) else { return "Blocked: firmware-update service." }
        guard uuid.uppercased() != ClusterGATT.navigation else { return "Use the navigation frame sender for this channel." }
        if uuid.uppercased() == ClusterGATT.generalStatus, coordinator.statusProfile != nil, !coordinator.statusPaused {
            return "Set Status packet to Off in Diagnostics first, so the app's own packets don't interfere."
        }
        guard let characteristic = characteristic(uuid) else { return "Channel not found. Explore services first." }
        if let service = characteristic.service, Self.isBlocked(uuid, service: service.uuid.uuidString) {
            return "Blocked: firmware-update service."
        }
        let type: CBCharacteristicWriteType = withResponse ? .withResponse : .withoutResponse
        let canWrite = withResponse ? characteristic.properties.contains(.write)
                                    : characteristic.properties.contains(.writeWithoutResponse)
        guard canWrite else { return "This channel doesn't accept \(withResponse ? "acknowledged" : "unacknowledged") writes." }
        let maximum = peripheral.maximumWriteValueLength(for: type)
        guard bytes.count <= maximum else { return "Too long: \(bytes.count) bytes, the bike accepts at most \(maximum)." }
        if withResponse {
            guard case .success(let id) = router.beginRaw(characteristic.uuid.uuidString,
                                                         pumpBusyOn: pump?.inFlightChannel) else {
                return "The app's own write on this channel is still waiting for the bike. Try again in a moment."
            }
            watchRawWrite(id, on: peripheral.identifier, characteristic: uuid)
        } else {
            guard peripheral.canSendWriteWithoutResponse else {
                return "Bluetooth is busy sending. Try again in a moment."
            }
        }
        peripheral.writeValue(Data(bytes), for: characteristic, type: type)
        if !withResponse { onConsoleEvent?(.submitted(characteristic: uuid)) }
        return nil
    }

    /// A raw write the bike never answers leaves the link's answer order unknown and
    /// holds its channel: after the same 3 s as the app's own writes, the link is retired.
    private func watchRawWrite(_ id: Int, on target: UUID, characteristic: String) {
        let epoch = lifecycle.epoch
        _ = timers.schedule(after: Self.answerLimit) { [weak self] in
            guard let self, !releasingLink, lifecycle.owns(target, epoch: epoch), router.isPending(id) else { return }
            onConsoleEvent?(.wrote(characteristic: characteristic, error: "No answer from the bike in 3 s; reconnecting."))
            dropLinkForReconnect()
        }
    }

    func rawRead(_ uuid: String) -> String? {
        guard !releasingLink else { return "The bike is disconnecting." }
        guard state.isReady, let peripheral else { return "Bike not connected." }
        guard driver == nil else { return "These tests are for Bajaj dashboards only." }
        guard let characteristic = characteristic(uuid) else { return "Channel not found. Explore services first." }
        guard characteristic.properties.contains(.read) else { return "This channel can't be read." }
        peripheral.readValue(for: characteristic)
        return nil
    }

    private func characteristic(_ uuid: String) -> CBCharacteristic? {
        let wanted = CBUUID(string: uuid)
        return peripheral?.services?.lazy.compactMap { $0.characteristics?.first { $0.uuid == wanted } }.first
    }

    private func recordGatt() {
        let services = peripheral?.services ?? []
        gattServices = services.map { service in
            GattServiceInfo(id: service.uuid.uuidString, characteristics: (service.characteristics ?? []).map {
                GattCharacteristicInfo(id: $0.uuid.uuidString, serviceID: service.uuid.uuidString,
                                       properties: Self.properties($0.properties))
            })
        }
        if exploring, unread.isEmpty {
            exploring = false
            onConsoleEvent?(.explored(gattServices))
        }
    }

    private func connect(_ target: any BikePeripheral) {
        guard !lifecycle.isCurrent(target.identifier) else { return }
        stopLooking()
        if let peripheral, peripheral.identifier != target.identifier { coordinator.forgetDriver() }
        let (epoch, _) = lifecycle.begin(target.identifier)
        peripheral = target
        target.delegate = self
        retryTimer?.cancel()
        // The Pod looks for this as soon as it is connected.
        if profile.answersOnPhone {
            let replies = replies ?? PodReplies(addService: offerReplies) { [weak self] in self?.podWrote($0) }
            self.replies = replies
            if !replies.isReady { return prepare(replies, for: target, epoch: epoch) }
        } else {
            replies?.stop()
            replies = nil
        }
        openConnection(to: target, epoch: epoch)
    }

    /// Fails like any other attempt when the phone can't offer the service, so it is tried again.
    private func prepare(_ replies: PodReplies, for target: any BikePeripheral, epoch: Int) {
        // The connection can come up while the service is still being added, and then this runs again.
        retryTimer?.cancel()
        showAttempt()
        retryTimer = timers.schedule(after: Self.connectTimeout) { [weak self] in
            guard let self, lifecycle.owns(target.identifier, epoch: epoch) else { return }
            replies.stop()
            endFailedLink(.interrupted, cancelPeripheral: true)
        }
        replies.start { [weak self] isReady in
            guard let self, lifecycle.owns(target.identifier, epoch: epoch) else { return }
            guard isReady else { return endFailedLink(.interrupted, cancelPeripheral: true) }
            retryTimer?.cancel()
            openConnection(to: target, epoch: epoch)
        }
    }

    private func openConnection(to target: any BikePeripheral, epoch: Int) {
        if target.state == .connected { return discoverLink(target) }
        showAttempt()
        central?.connect(target)
        // A first connection is given up after a while so the rider learns of it. A lost one
        // is left standing: iOS then connects the moment the bike is in range again, with the
        // phone locked too, which asking over and over can miss.
        guard lifecycle.retryAttempt == 0 else { return }
        retryTimer = timers.schedule(after: Self.connectTimeout) { [weak self] in
            guard let self, lifecycle.owns(target.identifier, epoch: epoch), target.state != .connected else { return }
            endFailedLink(.interrupted, cancelPeripheral: true)
        }
    }

    private func discoverLink(_ target: any BikePeripheral) {
        retryTimer?.cancel()
        stopScan()
        if rememberedBikeName == nil { remember(name: target.name) }
        state = .discovering
        startDiscoveryTimeout(for: target)
        target.discoverServices(ClusterProfile.all.flatMap { [$0.service] + $0.otherServices }.map { CBUUID(string: $0) })
    }

    private func startDiscoveryTimeout(for target: any BikePeripheral) {
        let epoch = lifecycle.epoch
        discoveryTimeout?.cancel()
        discoveryTimeout = timers.schedule(after: Self.discoveryLimit) { [weak self] in
            guard let self, lifecycle.owns(target.identifier, epoch: epoch), state == .discovering else { return }
            endFailedLink(.interrupted, cancelPeripheral: true)
        }
    }

    private func endFailedLink(_ reason: BikeLinkLifecycle.EndReason, cancelPeripheral: Bool) {
        // The link was being given up anyway. What was to follow, such as another bike, still has to.
        if releasingLink { return finishLinkRelease(cancelPeripheral: cancelPeripheral) }
        guard let target = peripheral,
              let action = lifecycle.end(target.identifier, reason: reason, retryWith: wantConnection ? policy : nil)
        else { return }
        // Retire before requesting a cancel. Its callback must not own teardown or retry.
        tearDownLink(retire: false)
        target.delegate = nil
        retryTimer?.cancel()
        if cancelPeripheral { central?.cancelConnection(target) }
        switch action {
        case .fail(let failure):
            wantConnection = false
            // The rider is looking for another bike by now. Without one, this gets another chance later.
            guard state != .scanning else { return wasNotFound = true }
            stopScan()
            state = .failed(failure)
        case .retry(_, let delay):
            showAttempt()
            let epoch = lifecycle.epoch
            retryTimer = timers.schedule(after: delay) { [weak self] in
                guard let self, wantConnection, lifecycle.owns(target.identifier, epoch: epoch) else { return }
                connect(target)
            }
        }
    }

    private func dropLinkForReconnect() {
        guard !releasingLink else { return }
        endFailedLink(.interrupted, cancelPeripheral: true)
    }

    private func tearDownLink(retire: Bool = true) {
        discoveryTimeout?.cancel()
        podTimer?.cancel()
        podPackets = []
        handshake = nil
        session = nil
        steps = []
        waitingFor = nil
        stepTimer?.cancel()
        answerTimer?.cancel()
        podAnswersDue = 0
        greetingsDue = 0
        checked = nil
        driver = nil
        if retire { lifecycle.retire() }
        exploring = false
        unread = []
        router.reset()
        gattServices = []
        coordinator.linkLost()
        pump = nil
        transport = nil
    }

    // MARK: Dashboards other than the Bajaj one

    /// The services say what kind it is, and the name has to agree. Nothing has been written yet.
    private func identify(_ services: [CBService]) -> (profile: ClusterProfile, service: CBService)? {
        for profile in ClusterProfile.all where profile.accepts(names: names) {
            if let service = services.first(where: { $0.uuid == CBUUID(string: profile.service) }) { return (profile, service) }
        }
        return nil
    }

    private func check(_ service: CBService, as found: ClusterProfile) {
        if found.id == .tvsNtorq, tvsModel == nil {
            discoveryTimeout?.cancel()
            return state = .needsModel
        }
        guard let current = peripheral, let driver = found.driver(names: names, tvsModel: tvsModel) else {
            return endFailedLink(.incompatible(.serviceNotFound), cancelPeripheral: true)
        }
        let characteristics = service.characteristics ?? []
        let write = characteristics.first { $0.uuid == CBUUID(string: found.write) }
        let notify = found.notify.flatMap { id in characteristics.first { $0.uuid == CBUUID(string: id) } }
        switch found.validate(write: write.map { Self.properties($0.properties) }, notify: notify.map { Self.properties($0.properties) },
                              maximumWriteLength: { current.maximumWriteValueLength(for: $0 == .withResponse ? .withResponse : .withoutResponse) }) {
        case .failure(let failure):
            endFailedLink(.incompatible(failure), cancelPeripheral: true)
        case .success(let info):
            guard let write else { return }
            self.driver = driver
            checked = (info, write)
            let session = driver.session(key: loadKey())
            switch found.opening(hasSession: session != nil) {
            case .session: if let session { begin(session) }
            // Subscribing comes first: these bikes expect to be listened to before they are spoken to.
            case .listen: if let notify { current.setNotifyValue(true, for: notify) }
            case .podCode: beginPairing()
            case .undefined:
                endFailedLink(.incompatible(.refused("This dashboard isn't finished in this version of the app.")), cancelPeripheral: true)
            }
        }
    }

    /// Pairing may put a code on the dashboard that iOS asks for, which takes a while.
    /// Tests hand over a session of their own.
    func begin(_ session: any ClusterSession) {
        let epoch = lifecycle.epoch
        discoveryTimeout?.cancel()
        discoveryTimeout = timers.schedule(after: .seconds(90)) { [weak self] in
            guard let self, lifecycle.epoch == epoch, !state.isReady else { return }
            endFailedLink(.interrupted, cancelPeripheral: true)
        }
        self.session = session
        run(self.session?.start() ?? [])
    }

    private func run(_ more: [ClusterStep]) {
        // Once the bike has said no, nothing still to be sent matters.
        if let no = more.first(where: { if case .refuse = $0 { true } else { false } }) { return take(no) }
        steps += more
        while waitingFor == nil, session != nil, !steps.isEmpty { take(steps.removeFirst()) }
    }

    private func finished(_ step: ClusterStep) {
        guard waitingFor == step else { return }
        waitingFor = nil
        answerTimer?.cancel()
        run([])
    }

    private func take(_ step: ClusterStep) {
        let epoch = lifecycle.epoch
        switch step {
        case .listen(let id):
            guard let found = characteristic(id) else { return endFailedLink(.incompatible(.characteristicNotFound(id)), cancelPeripheral: true) }
            waitingFor = step
            peripheral?.setNotifyValue(true, for: found)
        case .read(let id):
            guard let found = characteristic(id) else { return endFailedLink(.incompatible(.characteristicNotFound(id)), cancelPeripheral: true) }
            peripheral?.readValue(for: found)
        case .write(let bytes, let id, let response):
            guard let found = characteristic(id) else { return endFailedLink(.incompatible(.characteristicNotFound(id)), cancelPeripheral: true) }
            // iOS drops a write of a kind the characteristic doesn't take, without a word.
            let takes = Self.properties(found.properties)
            guard let mode = takes.contains(response ? .write : .writeWithoutResponse) ? (response ? .withResponse : .withoutResponse)
                    : takes.preferredWriteMode else {
                return endFailedLink(.incompatible(.characteristicNotWritable(id)), cancelPeripheral: true)
            }
            if mode == .withoutResponse, peripheral?.canSendWriteWithoutResponse != true {
                return awaitAnswer(to: .write(bytes, to: id, response: false))
            }
            if mode == .withResponse { awaitAnswer(to: .write(bytes, to: id, response: true)) }
            peripheral?.writeValue(Data(bytes), for: found, type: mode == .withResponse ? .withResponse : .withoutResponse)
        case .wait(let milliseconds):
            waitingFor = step
            _ = timers.schedule(after: .milliseconds(milliseconds)) { [weak self] in
                guard let self, lifecycle.epoch == epoch else { return }
                finished(step)
            }
        case .timer(let milliseconds):
            stepTimer?.cancel()
            stepTimer = timers.schedule(after: .milliseconds(milliseconds)) { [weak self] in
                guard let self, lifecycle.epoch == epoch else { return }
                run(session?.timedOut() ?? [])
            }
        case .remember(let key):
            remember(key: key)
        case .ready:
            stepTimer?.cancel()
            openLink(greeting: driver?.greeting(firstTime: !knowsThisPhone, clock: podClock) ?? [])
        case .button(let event): onButton?(event)
        case .refuse(let reason):
            endFailedLink(.incompatible(.refused(reason)), cancelPeripheral: true)
        }
    }

    /// While pairing iOS may be asking the rider for a code; once the link is up an answer comes at once or never.
    private func awaitAnswer(to step: ClusterStep) {
        waitingFor = step
        guard state.isReady else { return }
        answerTimer?.cancel()
        answerTimer = timers.schedule(after: Self.answerLimit) { [weak self] in self?.dropLinkForReconnect() }
    }

    private func openLink(greeting: [[UInt8]]) {
        guard let peripheral, let driver, let checked, lifecycle.validated(peripheral.identifier, epoch: lifecycle.epoch) else { return }
        discoveryTimeout?.cancel()
        lifecycle.resetRetryBudget()
        let transport = transport ?? CoreBluetoothClusterTransport(peripheral: peripheral, navigation: checked.write, status: nil)
        self.transport = transport
        // It knows this phone once it has confirmed the greeting.
        greetingsDue = checked.info.navigationWriteMode == .withResponse ? greeting.count : 0
        if greetingsDue == 0 { knowsThisPhone = true }
        installValidatedLink(transport, info: checked.info, driver: driver, greeting: greeting)
    }

    /// A Tripper Pod. Packets are kept a moment apart: sent too fast, it drops the link.
    private func beginPairing() {
        guard let peripheral, let checked else { return }
        discoveryTimeout?.cancel()
        let transport = CoreBluetoothClusterTransport(peripheral: peripheral, navigation: checked.write, status: nil)
        self.transport = transport
        let (handshake, packets) = TripperHandshake.begin(paired: knowsThisPhone, clock: podClock)
        self.handshake = handshake
        sendToPod(packets)
    }

    private var podClock: ClusterClock { ClusterClock(clock.wallNow, .current) }

    private func sendToPod(_ packets: [[UInt8]]) {
        podPackets = packets
        (podRounds, podWaits) = (0, 0)
        showPairing()
        continuePod(after: .milliseconds(200))
    }

    private func continuePod(after delay: Duration) {
        podTimer?.cancel()
        podTimer = timers.schedule(after: delay) { [weak self] in self?.continuePod() }
    }

    private func continuePod() {
        guard let step = handshake?.step else { return }
        // One at a time, and the pump would take an answer still to come for one to its own first packet.
        guard podAnswersDue == 0, checked?.info.navigationWriteMode == .withResponse || transport?.canSendWriteWithoutResponse == true else {
            podWaits += 1
            return podWaits >= 15 ? dropLinkForReconnect() : continuePod(after: .milliseconds(200))
        }
        podWaits = 0
        if !podPackets.isEmpty {
            writeToPod(podPackets.removeFirst())
            return continuePod(after: podPackets.isEmpty && step != .done ? .seconds(2) : .milliseconds(200))
        }
        if step == .done { return openLink(greeting: []) }
        podRounds += 1
        if step == .checkingPIN, podRounds >= 3 {
            handshake?.gaveNoAnswer()
            showPairing()
        }
        writeToPod(TripperHandshake.keepOpen)
        continuePod(after: .seconds(2))
    }

    private func writeToPod(_ packet: [UInt8]) {
        let mode = checked?.info.navigationWriteMode ?? .withoutResponse
        if mode == .withResponse { podAnswersDue += 1 }
        transport?.write(packet, to: .navigation, mode: mode)
    }

    private func showPairing() {
        switch handshake?.step {
        case .needsPIN(let wasWrong): state = .needsCode(wasWrong: wasWrong)
        case .checkingPIN: state = .checkingCode
        case .done, nil: state = .discovering
        }
    }

    /// The six digits on the Pod. False when they can't be right.
    @discardableResult
    func enterCode(_ digits: String) -> Bool {
        guard let packet = handshake?.enter(digits.filter(\.isWholeNumber)) else { return false }
        sendToPod([packet])
        return true
    }

    /// The Pod no longer knows this phone: ask for its code again.
    func pairAgain() {
        guard profile.answersOnPhone else { return }
        greetingsDue = 0
        knowsThisPhone = false
        startOver()
    }

    private func podWrote(_ bytes: [UInt8]) {
        guard handshake != nil, let packets = handshake?.received(bytes, clock: podClock), !packets.isEmpty else { return }
        sendToPod(packets)
    }

    private func linkValidated(_ info: ClusterLinkInfo, navigation: CBCharacteristic, status: CBCharacteristic?, beside: [CBCharacteristic]) {
        guard let peripheral, lifecycle.validated(peripheral.identifier, epoch: lifecycle.epoch) else { return }
        retryTimer?.cancel()
        discoveryTimeout?.cancel()
        lifecycle.resetRetryBudget()
        let transport = CoreBluetoothClusterTransport(peripheral: peripheral, navigation: navigation, status: status)
        self.transport = transport
        rememberColourScreen(Self.hasColourScreen(name: names.joined(separator: " "), characteristics: beside.map(\.uuid)))
        installValidatedLink(transport, info: info)
    }

    /// The write side of a validated link. Tests supply a recording transport here without starting the radio.
    @discardableResult
    func installValidatedLink(_ transport: ClusterWriteTransport, info: ClusterLinkInfo, driver: (any ClusterDriver)? = nil,
                              greeting: [[UInt8]] = []) -> ClusterWritePump {
        let pump = ClusterWritePump(transport: transport, clock: clock, link: info, clear: driver?.clear ?? [TbtFrame.stop()],
                                    numbered: driver.map { driver in { driver.numbered($0, $1) } })
        router = driver.map { WriteCompletionRouter(channels: [CBUUID(string: $0.profile.write).uuidString.uppercased(): .navigation]) }
            ?? WriteCompletionRouter()
        self.driver = driver
        pump.isChannelHeld = { [weak self] channel in self?.router.holds(channel) ?? false }
        self.pump = pump
        // First what may be sent to this dashboard, then its clear, and only then is anybody told that it is there.
        beforeOpening?()
        coordinator.linkReady(pump, driver: driver, greeting: greeting)
        state = .ready(info)
        return pump
    }

    /// Only Bajaj's colour dashboards have favourites or recent calls. The one-colour Pulsar N160 has a playlist (0510) too.
    static func hasColourScreen(name: String?, characteristics: [CBUUID]) -> Bool {
        let name = name?.uppercased() ?? ""
        return name.contains("TFT") || name.contains("NS400") || characteristics.contains { colourOnly.contains($0) }
    }

    private static let colourOnly = ["0910", "0B10"].map { CBUUID(string: "\($0)676E-6972-6565-6E69-676E4543544F") }
    private static let consoleOnly = [PhonePackets.missedCallCharacteristic, PhonePackets.alertCharacteristic].map { CBUUID(string: $0) }

    func radioChanged() {
        switch central?.state {
        case .poweredOn:
            for bike in otherRestored where bike.identifier != rememberedBikeID && (bike.state == .connected || bike.state == .connecting) {
                central?.cancelConnection(bike)
            }
            otherRestored = []
            if case .unavailable = state { state = .idle }
            let scans = scansWhenOn
            scansWhenOn = false
            if wantConnection || peripheral == nil { connectRemembered(automatically: true) }
            if scans { scan() }
        case .poweredOff: radioLost(.poweredOff)
        case .unauthorized: radioLost(.unauthorized)
        case .unsupported: radioLost(.unsupported)
        case .resetting: radioLost(.resetting)
        default:
            break
        }
    }

    private func radioLost(_ reason: BluetoothUnavailableReason) {
        if releasingLink { finishLinkRelease(cancelPeripheral: false) } else { tearDownLink() }
        stopLooking()
        stopScan()
        state = .unavailable(reason)
    }
}

// MARK: What Bluetooth reports

/// Only about the current bike: anything else belongs to a link that's gone.
extension BikeConnection {
    private func isCurrent(_ id: UUID) -> Bool { peripheral?.identifier == id && lifecycle.isCurrent(id) }

    /// Comes before the radio is on, so nothing can be asked of it yet; it only has to be held on to.
    func restored(_ peripherals: [any BikePeripheral]) {
        otherRestored = peripherals.filter { $0.identifier != rememberedBikeID }
        guard let target = peripherals.first(where: { $0.identifier == rememberedBikeID }) else { return }
        wantConnection = true
        peripheral = target
        target.delegate = self
    }

    func found(_ bike: any BikePeripheral, advertised: String?, rssi: Int) {
        let id = bike.identifier
        if id == lookingFor { connect(bike) }
        let advertised = advertised.flatMap { $0.isEmpty ? nil : $0 }
        guard state == .scanning, let name = advertised ?? bike.name, !name.isEmpty else { return }
        if let index = discovered.firstIndex(where: { $0.id == id }) {
            discovered[index].rssi = rssi
            if advertised != nil || discovered[index].name == Self.unnamed { discovered[index].name = name }
        } else {
            discovered.append(DiscoveredBike(id: id, name: name, rssi: rssi))
        }
    }

    func nameChanged(_ id: UUID) {
        guard isCurrent(id), rememberedBikeName == nil else { return }
        remember(name: peripheral?.name)
    }

    func connected(_ id: UUID) {
        guard isCurrent(id), let peripheral, state != .discovering, !state.isReady else { return }
        // A connection iOS had kept can come up before the phone is ready for a Pod's answers.
        if profile.answersOnPhone, let replies, !replies.isReady {
            return prepare(replies, for: peripheral, epoch: lifecycle.epoch)
        }
        discoverLink(peripheral)
    }

    func failedToConnect(_ id: UUID) {
        guard isCurrent(id) else { return }
        endFailedLink(.interrupted, cancelPeripheral: false)
    }

    func disconnected(_ id: UUID) {
        guard isCurrent(id) else { return }
        if releasingLink { finishLinkRelease(cancelPeripheral: false) } else { endFailedLink(.interrupted, cancelPeripheral: false) }
    }

    func servicesFound(_ id: UUID, failed: Bool) {
        guard isCurrent(id), let peripheral else { return }
        let services = peripheral.services ?? []
        // Once the link is up, discovery only serves the console's service list.
        if state.isReady {
            guard exploring, !releasingLink else { return }
            guard !failed, !services.isEmpty else {
                exploring = false
                onConsoleEvent?(.explored([]))
                return
            }
            unread = Set(services.map(ObjectIdentifier.init))
            for service in services { peripheral.discoverCharacteristics(nil, for: service) }
            recordGatt()
            return
        }
        guard state == .discovering else { return }
        guard !failed else { return endFailedLink(.interrupted, cancelPeripheral: true) }
        guard let found = identify(services) else { return endFailedLink(.incompatible(.serviceNotFound), cancelPeripheral: true) }
        // Its name said something else: start over with what this kind needs.
        let wasPrepared = profile.answersOnPhone == found.profile.answersOnPhone
        remember(found.profile)
        guard wasPrepared else { return endFailedLink(.interrupted, cancelPeripheral: true) }
        let others = found.profile.otherServices.map { id in services.first { $0.uuid == CBUUID(string: id) } }
        guard !others.contains(nil) else { return endFailedLink(.incompatible(.serviceNotFound), cancelPeripheral: true) }
        // iOS still has the lists of an earlier link, so what counts is which ones it reports now.
        unread = Set(([found.service] + others.compactMap { $0 }).map(ObjectIdentifier.init))
        peripheral.discoverCharacteristics(found.profile.id == .bajajOTC ? [navigationUUID, statusUUID, controlUUID] + Self.colourOnly + Self.consoleOnly
            : found.profile.notify.map { [CBUUID(string: found.profile.write), CBUUID(string: $0)] }, for: found.service)
        for service in others.compactMap({ $0 }) { peripheral.discoverCharacteristics(nil, for: service) }
    }

    func characteristicsFound(_ id: UUID, in service: ObjectIdentifier, failed: Bool) {
        guard isCurrent(id), let peripheral else { return }
        guard state == .discovering || exploring, unread.remove(service) != nil else { return }
        if state.isReady {
            if !releasingLink { recordGatt() }
            return
        }
        guard !failed else { return endFailedLink(.interrupted, cancelPeripheral: true) }
        guard unread.isEmpty, let clusterService = peripheral.services?.first(where: { $0.uuid == CBUUID(string: profile.service) }) else { return }
        guard profile.id == .bajajOTC else { return check(clusterService, as: profile) }
        let characteristics = clusterService.characteristics ?? []
        let navigation = characteristics.first { $0.uuid == navigationUUID }, status = characteristics.first { $0.uuid == statusUUID }
        switch ClusterGATT.validate(serviceFound: true, navigation: navigation.map { Self.properties($0.properties) },
                                    status: status.map { Self.properties($0.properties) },
                                    maximumWriteLength: { peripheral.maximumWriteValueLength(for: $0 == .withResponse ? .withResponse : .withoutResponse) }) {
        case .success(let info):
            if let navigation { linkValidated(info, navigation: navigation, status: status, beside: characteristics) }
        case .failure(let failure):
            endFailedLink(.incompatible(failure), cancelPeripheral: true)
        }
    }

    func listening(_ id: UUID, to characteristic: String, _ isOn: Bool) {
        guard isCurrent(id) else { return }
        if session != nil {
            guard isOn else { return endFailedLink(.interrupted, cancelPeripheral: true) }
            return finished(.listen(characteristic))
        }
        guard state == .discovering, let driver, checked != nil else { return }
        guard isOn else { return endFailedLink(.interrupted, cancelPeripheral: true) }
        openLink(greeting: driver.greeting(firstTime: !knowsThisPhone, clock: podClock))
    }

    func wrote(_ id: UUID, to characteristic: String, error: String?) {
        guard isCurrent(id) else { return }
        let uuid = characteristic.uppercased()
        if case .write(_, let written, true) = waitingFor, written.uppercased() == uuid, let step = waitingFor {
            guard error == nil else { return endFailedLink(.interrupted, cancelPeripheral: true) }
            return finished(step)
        }
        if pump == nil, podAnswersDue > 0, checked?.write.uuid == CBUUID(string: uuid) {
            guard error == nil else { return endFailedLink(.interrupted, cancelPeripheral: true) }
            return podAnswersDue -= 1
        }
        switch router.complete(uuid) {
        case .raw:
            onConsoleEvent?(.wrote(characteristic: uuid, error: error))
            pump?.channelReleased()
        case .pump(let channel):
            if error == nil, let sent = transport?.lastWrite { onWriteAnswered?(Int(sent.duration(to: .now).seconds * 1_000)) }
            if greetingsDue > 0 {
                greetingsDue = error == nil ? greetingsDue - 1 : 0
                if error == nil, greetingsDue == 0 { knowsThisPhone = true }
            }
            pump?.didCompleteWrite(on: channel, success: error == nil)
        case .none:
            break
        }
    }

    func received(_ id: UUID, _ bytes: [UInt8]?, from characteristic: String, error: String?) {
        guard isCurrent(id) else { return }
        if session != nil {
            guard let bytes, error == nil else {
                if !state.isReady { endFailedLink(.interrupted, cancelPeripheral: true) }
                return
            }
            let answer = session?.received(bytes, from: characteristic) ?? []
            // A press never waits behind a step that waits for an answer, and isn't an answer itself.
            for case .button(let event) in answer { onButton?(event) }
            let next = answer.filter { if case .button = $0 { false } else { true } }
            // The question was answered in time, even if the next one can't go out just yet.
            if !next.isEmpty {
                stepTimer?.cancel()
                // The answer can precede confirmation of the write that queued its timer.
                steps.removeAll { if case .timer = $0 { true } else { false } }
            }
            return run(next)
        }
        if let driver {
            // Speed, odometer and the like: not used and not logged.
            if let bytes, let reason = driver.refusal(bytes) { endFailedLink(.incompatible(.refused(reason)), cancelPeripheral: true) }
            return
        }
        onConsoleEvent?(.read(characteristic: characteristic, bytes: bytes, error: error))
    }

    func readyToWrite(_ id: UUID) {
        guard isCurrent(id) else { return }
        if let step = waitingFor, case .write(_, _, false) = step {
            steps.insert(step, at: 0)
            finished(step)
        }
        pump?.transportReadyForWriteWithoutResponse()
    }

    private static func properties(_ p: CBCharacteristicProperties) -> CharacteristicProperties {
        var result: CharacteristicProperties = []
        if p.contains(.read) { result.insert(.read) }
        if p.contains(.write) { result.insert(.write) }
        if p.contains(.writeWithoutResponse) { result.insert(.writeWithoutResponse) }
        if p.contains(.notify) || p.contains(.indicate) { result.insert(.notify) }
        return result
    }
}

extension BikeConnection: CBCentralManagerDelegate {
    nonisolated func centralManagerDidUpdateState(_ central: CBCentralManager) {
        MainActor.assumeIsolated { radioChanged() }
    }

    // `unsafe` below: Bluetooth calls back on the main queue, so these never leave the main actor.
    nonisolated func centralManager(_ central: CBCentralManager, willRestoreState dict: [String: Any]) {
        nonisolated(unsafe) let peripherals = dict[CBCentralManagerRestoredStatePeripheralsKey] as? [CBPeripheral] ?? []
        MainActor.assumeIsolated { restored(peripherals) }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral,
                                    advertisementData: [String: Any], rssi RSSI: NSNumber) {
        let rssi = RSSI.intValue, advertised = advertisementData[CBAdvertisementDataLocalNameKey] as? String
        nonisolated(unsafe) let bike = peripheral
        MainActor.assumeIsolated { found(bike, advertised: advertised, rssi: rssi) }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        let id = peripheral.identifier
        MainActor.assumeIsolated { connected(id) }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        let id = peripheral.identifier
        MainActor.assumeIsolated { failedToConnect(id) }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        let id = peripheral.identifier
        MainActor.assumeIsolated { disconnected(id) }
    }
}

extension BikeConnection: CBPeripheralDelegate {
    nonisolated func peripheralDidUpdateName(_ peripheral: CBPeripheral) {
        let id = peripheral.identifier
        MainActor.assumeIsolated { nameChanged(id) }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        let id = peripheral.identifier, failed = error != nil
        MainActor.assumeIsolated { servicesFound(id, failed: failed) }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        let id = peripheral.identifier, instance = ObjectIdentifier(service), failed = error != nil
        MainActor.assumeIsolated { characteristicsFound(id, in: instance, failed: failed) }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic, error: Error?) {
        let id = peripheral.identifier, isOn = error == nil && characteristic.isNotifying, uuid = characteristic.uuid.uuidString
        MainActor.assumeIsolated { listening(id, to: uuid, isOn) }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic, error: Error?) {
        let id = peripheral.identifier, uuid = characteristic.uuid.uuidString, message = error?.localizedDescription
        MainActor.assumeIsolated { wrote(id, to: uuid, error: message) }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        let id = peripheral.identifier, uuid = characteristic.uuid.uuidString, message = error?.localizedDescription
        let bytes = characteristic.value.map { [UInt8]($0) }
        MainActor.assumeIsolated { received(id, bytes, from: uuid, error: message) }
    }

    nonisolated func peripheralIsReady(toSendWriteWithoutResponse peripheral: CBPeripheral) {
        let id = peripheral.identifier
        MainActor.assumeIsolated { readyToWrite(id) }
    }
}

/// Bridges the RideCore write pump to one connected peripheral.
final class CoreBluetoothClusterTransport: ClusterWriteTransport {
    private let peripheral: any BikePeripheral
    private let navigation: CBCharacteristic
    private let status: CBCharacteristic?
    /// When the write now waiting for an answer was sent; there is never more than one.
    private(set) var lastWrite: ContinuousClock.Instant?

    init(peripheral: any BikePeripheral, navigation: CBCharacteristic, status: CBCharacteristic?) {
        self.peripheral = peripheral
        self.navigation = navigation
        self.status = status
    }

    func maximumWriteLength(for mode: WriteMode) -> Int {
        peripheral.maximumWriteValueLength(for: mode == .withResponse ? .withResponse : .withoutResponse)
    }

    var canSendWriteWithoutResponse: Bool { peripheral.canSendWriteWithoutResponse }

    func write(_ bytes: [UInt8], to channel: ClusterChannel, mode: WriteMode) {
        guard let characteristic = channel == .navigation ? navigation : status else { return }
        lastWrite = mode == .withResponse ? .now : nil
        peripheral.writeValue(Data(bytes), for: characteristic, type: mode == .withResponse ? .withResponse : .withoutResponse)
    }
}
