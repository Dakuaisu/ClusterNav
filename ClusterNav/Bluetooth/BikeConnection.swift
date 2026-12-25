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
    @ObservationIgnored private var exploring = false
    @ObservationIgnored private var unexploredServices = 0
    @ObservationIgnored private var router = WriteCompletionRouter()

    @ObservationIgnored private let coordinator: SessionCoordinator
    @ObservationIgnored private let clock: RideClock
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let policy = ReconnectPolicy()
    @ObservationIgnored private var central: CBCentralManager!
    @ObservationIgnored private var peripheral: CBPeripheral?
    @ObservationIgnored private(set) var radioIsWaiting = false
    @ObservationIgnored private var scansWhenOn = false
    @ObservationIgnored private var transport: CoreBluetoothClusterTransport?
    @ObservationIgnored private var pump: ClusterWritePump?
    @ObservationIgnored private var driver: (any ClusterDriver)?
    @ObservationIgnored private var handshake: TripperHandshake?
    @ObservationIgnored private var session: (any ClusterSession)?
    @ObservationIgnored private var steps: [ClusterStep] = []
    @ObservationIgnored private var waitingFor: ClusterStep?
    @ObservationIgnored private var stepTimer: Task<Void, Never>?
    @ObservationIgnored private var pairingTask: Task<Void, Never>?
    @ObservationIgnored private var replies: PodReplies?
    /// Packets sent to a Pod before the pump took over, whose answers are still to come.
    @ObservationIgnored private var podAnswersDue = 0
    /// Found while the link is checked, before anything is written.
    @ObservationIgnored private var checked: (info: ClusterLinkInfo, write: CBCharacteristic)?
    @ObservationIgnored private var wantConnection = false
    @ObservationIgnored private var releasingLink = false
    /// The old bike is being let go so that another can be connected.
    private(set) var isSwitching = false
    @ObservationIgnored private var bikeAfterRelease: CBPeripheral?
    @ObservationIgnored private var scanTimeout: Task<Void, Never>?
    @ObservationIgnored private var retryTask: Task<Void, Never>?
    @ObservationIgnored private var discoveryTimeout: Task<Void, Never>?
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

    private let navigationUUID = CBUUID(string: ClusterGATT.navigation)
    private let statusUUID = CBUUID(string: ClusterGATT.generalStatus)
    /// Button channel (read-only on Pulsar clusters); discovered up front for the console.
    private let controlUUID = CBUUID(string: "0A10676E-6972-6565-6E69-676E4543544F")

    /// `waitsForRider`: the first use of the radio makes iOS ask for permission, so it is put
    /// off until the rider looks for a bike.
    init(coordinator: SessionCoordinator, clock: RideClock, defaults: UserDefaults = .standard, startRadio: Bool = true,
         waitsForRider: Bool = false) {
        self.coordinator = coordinator
        self.clock = clock
        self.defaults = defaults
        rememberedBikeID = defaults.string(forKey: Self.rememberedKey).flatMap(UUID.init(uuidString:))
        rememberedBikeName = defaults.string(forKey: Self.nameKey)
        profile = defaults.string(forKey: Self.profileKey).flatMap(ClusterDriverID.init(rawValue:)).map(ClusterProfile.profile) ?? .bajaj
        tvsModel = defaults.string(forKey: Self.tvsKey).flatMap(TVSModel.init(rawValue:))
        hasColourScreen = defaults.bool(forKey: Self.colourKey)
        super.init()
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
        var options: [String: Any] = [CBCentralManagerOptionShowPowerAlertKey: true]
        #if os(iOS)
        options[CBCentralManagerOptionRestoreIdentifierKey] = Self.restoreIdentifier
        #endif
        central = CBCentralManager(delegate: self, queue: .main, options: options)
    }

    // MARK: User actions

    /// Foreground-only bounded scan. The custom service may not be advertised, so
    /// the scan is unfiltered; nothing connects until the rider picks a bike.
    func scan() {
        if radioIsWaiting {
            scansWhenOn = true
            return turnOnRadio()
        }
        guard let central, central.state == .poweredOn else { return }
        discovered = ClusterProfile.all.flatMap { profile in
            central.retrieveConnectedPeripherals(withServices: [CBUUID(string: profile.service)]).filter { profile.accepts(name: $0.name) }
        }
            .map { DiscoveredBike(id: $0.identifier, name: $0.name ?? "Connected device", rssi: 0) }
        central.scanForPeripherals(withServices: nil, options: [CBCentralManagerScanOptionAllowDuplicatesKey: false])
        state = .scanning
        scanTimeout?.cancel()
        scanTimeout = Task { [weak self] in
            try? await Task.sleep(for: Self.scanDuration)
            guard !Task.isCancelled else { return }
            self?.stopScan()
        }
    }

    func stopScan() {
        scanTimeout?.cancel()
        if central?.isScanning == true { central.stopScan() }
        if state == .scanning { state = .idle }
    }

    func select(_ bike: DiscoveredBike) {
        if bike.id != rememberedBikeID { setTVSModel(nil) }
        rememberedBikeID = bike.id
        defaults.set(bike.id.uuidString, forKey: Self.rememberedKey)
        remember(name: bike.name)
        remember(bike.kind ?? .bajaj)
        rememberColourScreen(Self.hasColourScreen(name: bike.name, characteristics: []))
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
        } else if state.isReady || state == .needsModel {
            dropLinkForReconnect()
        }
    }

    private func remember(name: String?) {
        rememberedBikeName = name
        defaults.set(name, forKey: Self.nameKey)
    }

    private var names: [String] { [rememberedBikeName, peripheral?.name].compactMap { $0 } }

    private func remember(_ found: ClusterProfile) {
        profile = found
        defaults.set(found.id.rawValue, forKey: Self.profileKey)
    }

    private func rememberColourScreen(_ found: Bool) {
        hasColourScreen = found
        defaults.set(found, forKey: Self.colourKey)
    }

    private var knowsThisPhone: Bool {
        get { rememberedBikeID.map { (defaults.stringArray(forKey: Self.knownKey) ?? []).contains($0.uuidString) } ?? false }
        set {
            guard let id = rememberedBikeID?.uuidString else { return }
            let others = (defaults.stringArray(forKey: Self.knownKey) ?? []).filter { $0 != id }
            defaults.set(newValue ? others + [id] : others, forKey: Self.knownKey)
        }
    }

    func connectRemembered() {
        if radioIsWaiting, rememberedBikeID != nil { return turnOnRadio() }
        guard let id = rememberedBikeID, releasingLink || !lifecycle.isCurrent(id), let central, central.state == .poweredOn,
              let target = central.retrievePeripherals(withIdentifiers: [id]).first else { return }
        lifecycle.resetRetryBudget()
        if releasingLink || (peripheral.map { lifecycle.isCurrent($0.identifier) } ?? false) {
            releaseLink(thenConnect: target)
        } else {
            wantConnection = true
            connect(target)
        }
    }

    /// Another chance after repeated failures, when the rider is back or sets off.
    func resumeIfGivenUp() {
        if case .failed(.gaveUp) = state { connectRemembered() }
    }

    func disconnect() {
        releaseLink(thenConnect: nil)
    }

    var linkEpoch: Int { lifecycle.epoch }

    /// Clears the remembered bike; the rider must scan and pick again.
    func forgetBike() {
        disconnect()
        knowsThisPhone = false
        if let rememberedBikeID { BikeKeys.delete(rememberedBikeID) }
        setTVSModel(nil)
        remember(name: nil)
        rememberedBikeID = nil
        defaults.removeObject(forKey: Self.rememberedKey)
        defaults.removeObject(forKey: Self.profileKey)
        profile = .bajaj
        rememberColourScreen(false)
    }

    /// Keep the old link alive just long enough for its final stop write. A
    /// second user action supersedes the queued destination without restarting the drain.
    private func releaseLink(thenConnect target: CBPeripheral?) {
        wantConnection = target != nil
        bikeAfterRelease = target
        retryTask?.cancel()
        guard !releasingLink else {
            isSwitching = target != nil
            return
        }
        guard state.isReady, pump != nil, central == nil || peripheral?.state == .connected else { return finishLinkRelease() }
        releasingLink = true
        isSwitching = target != nil
        coordinator.clearForLinkRelease { [weak self] in self?.finishLinkRelease() }
    }

    private func finishLinkRelease(cancelPeripheral: Bool = true) {
        releasingLink = false
        isSwitching = false
        let next = bikeAfterRelease
        bikeAfterRelease = nil
        if let old = peripheral, lifecycle.isCurrent(old.identifier) {
            tearDownLink()
            old.delegate = nil
            if cancelPeripheral { central.cancelPeripheralConnection(old) }
        } else if pump != nil {
            tearDownLink()
        }
        if let next, central?.state == .poweredOn { connect(next) }
        else { state = .idle }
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
        guard !releasingLink, state.isReady, let peripheral else { return }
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
            watchRawWrite(id, on: peripheral.identifier)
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
    private func watchRawWrite(_ id: Int, on target: UUID) {
        let epoch = lifecycle.epoch
        Task { [weak self] in
            try? await Task.sleep(for: .seconds(3))
            guard let self, !self.releasingLink, self.lifecycle.owns(target, epoch: epoch), self.router.isPending(id) else { return }
            self.onConsoleEvent?(.wrote(characteristic: "-", error: "No answer from the bike in 3 s; reconnecting."))
            self.dropLinkForReconnect()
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
        if exploring, !services.isEmpty, unexploredServices == 0 {
            exploring = false
            onConsoleEvent?(.explored(gattServices))
        }
    }

    private func connect(_ target: CBPeripheral) {
        guard !lifecycle.isCurrent(target.identifier) else { return }
        let (epoch, _) = lifecycle.begin(target.identifier)
        peripheral = target
        target.delegate = self
        retryTask?.cancel()
        // The Pod looks for this as soon as it is connected.
        if profile.answersOnPhone {
            let replies = replies ?? PodReplies { [weak self] in self?.podWrote($0) }
            self.replies = replies
            if !replies.isReady { return prepare(replies, for: target, epoch: epoch) }
        }
        openConnection(to: target, epoch: epoch)
    }

    /// Fails like any other attempt when the phone can't offer the service, so it is tried again.
    private func prepare(_ replies: PodReplies, for target: CBPeripheral, epoch: Int) {
        state = lifecycle.retryAttempt == 0 ? .connecting : .reconnecting(attempt: lifecycle.retryAttempt)
        retryTask = Task { [weak self] in
            try? await Task.sleep(for: Self.connectTimeout)
            guard !Task.isCancelled, let self, lifecycle.owns(target.identifier, epoch: epoch) else { return }
            endFailedLink(.interrupted, cancelPeripheral: true)
        }
        replies.start { [weak self] isReady in
            guard let self, lifecycle.owns(target.identifier, epoch: epoch) else { return }
            guard isReady else { return endFailedLink(.interrupted, cancelPeripheral: true) }
            retryTask?.cancel()
            openConnection(to: target, epoch: epoch)
        }
    }

    private func openConnection(to target: CBPeripheral, epoch: Int) {
        if target.state == .connected { return discoverLink(target) }
        state = lifecycle.retryAttempt == 0 ? .connecting : .reconnecting(attempt: lifecycle.retryAttempt)
        central.connect(target, options: nil)
        // A first connection is given up after a while so the rider learns of it. A lost one
        // is left standing: iOS then connects the moment the bike is in range again, with the
        // phone locked too, which asking over and over can miss.
        guard lifecycle.retryAttempt == 0 else { return }
        retryTask = Task { [weak self] in
            try? await Task.sleep(for: Self.connectTimeout)
            guard !Task.isCancelled, let self, self.lifecycle.owns(target.identifier, epoch: epoch),
                  target.state != .connected else { return }
            self.endFailedLink(.interrupted, cancelPeripheral: true)
        }
    }

    private func discoverLink(_ target: CBPeripheral) {
        retryTask?.cancel()
        if rememberedBikeName == nil { remember(name: target.name) }
        state = .discovering
        startDiscoveryTimeout(for: target)
        target.discoverServices(ClusterProfile.all.flatMap { [$0.service] + $0.otherServices }.map { CBUUID(string: $0) })
    }

    private func startDiscoveryTimeout(for target: CBPeripheral) {
        let epoch = lifecycle.epoch
        discoveryTimeout?.cancel()
        discoveryTimeout = Task { [weak self] in
            try? await Task.sleep(for: Self.discoveryLimit)
            guard !Task.isCancelled, let self, self.lifecycle.owns(target.identifier, epoch: epoch),
                  self.state == .discovering else { return }
            self.endFailedLink(.interrupted, cancelPeripheral: true)
        }
    }

    private func endFailedLink(_ reason: BikeLinkLifecycle.EndReason, cancelPeripheral: Bool) {
        guard let target = peripheral,
              let action = lifecycle.end(target.identifier, reason: reason, retryWith: wantConnection ? policy : nil)
        else { return }
        // Retire before requesting a cancel. Its callback must not own teardown or retry.
        tearDownLink(retire: false)
        target.delegate = nil
        retryTask?.cancel()
        if cancelPeripheral { central.cancelPeripheralConnection(target) }
        switch action {
        case .fail(let failure):
            wantConnection = false
            state = .failed(failure)
        case .retry(let attempt, let delay):
            state = .reconnecting(attempt: attempt)
            let epoch = lifecycle.epoch
            retryTask = Task { [weak self] in
                try? await Task.sleep(for: delay)
                guard !Task.isCancelled, let self, self.wantConnection,
                      self.lifecycle.owns(target.identifier, epoch: epoch) else { return }
                self.connect(target)
            }
        }
    }

    private func dropLinkForReconnect() {
        guard !releasingLink else { return }
        endFailedLink(.interrupted, cancelPeripheral: true)
    }

    private func tearDownLink(retire: Bool = true) {
        discoveryTimeout?.cancel()
        pairingTask?.cancel()
        handshake = nil
        session = nil
        steps = []
        waitingFor = nil
        stepTimer?.cancel()
        podAnswersDue = 0
        checked = nil
        driver = nil
        if retire { lifecycle.retire() }
        exploring = false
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
            if let session = driver.session(key: rememberedBikeID.flatMap(BikeKeys.load)) { return begin(session) }
            // Subscribing comes first: these bikes expect to be listened to before they are spoken to.
            if let notify { current.setNotifyValue(true, for: notify) } else { beginPairing() }
        }
    }

    /// Pairing may put a code on the dashboard that iOS asks for, which takes a while.
    private func begin(_ session: any ClusterSession) {
        let epoch = lifecycle.epoch
        discoveryTimeout?.cancel()
        discoveryTimeout = Task { [weak self] in
            try? await Task.sleep(for: .seconds(90))
            guard !Task.isCancelled, let self, lifecycle.epoch == epoch, !state.isReady else { return }
            endFailedLink(.interrupted, cancelPeripheral: true)
        }
        self.session = session
        run(self.session?.start() ?? [])
    }

    private func run(_ more: [ClusterStep]) {
        steps += more
        while waitingFor == nil, session != nil, !steps.isEmpty { take(steps.removeFirst()) }
    }

    private func finished(_ step: ClusterStep) {
        guard waitingFor == step else { return }
        waitingFor = nil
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
            if response { waitingFor = step }
            peripheral?.writeValue(Data(bytes), for: found, type: response ? .withResponse : .withoutResponse)
        case .wait(let milliseconds):
            waitingFor = step
            Task { [weak self] in
                try? await Task.sleep(for: .milliseconds(milliseconds))
                guard let self, lifecycle.epoch == epoch else { return }
                finished(step)
            }
        case .timer(let milliseconds):
            stepTimer?.cancel()
            stepTimer = Task { [weak self] in
                try? await Task.sleep(for: .milliseconds(milliseconds))
                guard !Task.isCancelled, let self, lifecycle.epoch == epoch else { return }
                run(session?.timedOut() ?? [])
            }
        case .remember(let key):
            if let rememberedBikeID { BikeKeys.save(key, for: rememberedBikeID) }
        case .ready:
            stepTimer?.cancel()
            openLink(greeting: driver?.greeting(firstTime: !knowsThisPhone, clock: podClock) ?? [])
        case .refuse(let reason):
            endFailedLink(.incompatible(.refused(reason)), cancelPeripheral: true)
        }
    }

    private func openLink(greeting: [[UInt8]]) {
        guard let peripheral, let driver, let checked, lifecycle.validated(peripheral.identifier, epoch: lifecycle.epoch) else { return }
        discoveryTimeout?.cancel()
        lifecycle.resetRetryBudget()
        let transport = transport ?? CoreBluetoothClusterTransport(peripheral: peripheral, navigation: checked.write, status: nil)
        self.transport = transport
        installValidatedLink(transport, info: checked.info, driver: driver, greeting: greeting)
        knowsThisPhone = true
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
        let epoch = lifecycle.epoch
        pairingTask?.cancel()
        showPairing()
        pairingTask = Task { [weak self] in
            for packet in packets {
                try? await Task.sleep(for: .milliseconds(200))
                guard !Task.isCancelled, let self, lifecycle.epoch == epoch else { return }
                writeToPod(packet)
            }
            var waited = 0
            while !Task.isCancelled, let self, lifecycle.epoch == epoch, let step = handshake?.step {
                if step == .done {
                    // The pump would take an answer still to come for one to its own first packet.
                    try? await Task.sleep(for: .milliseconds(200))
                    guard !Task.isCancelled, lifecycle.epoch == epoch else { return }
                    if podAnswersDue == 0 { return openLink(greeting: []) }
                    waited += 1
                    if waited >= 15 { return dropLinkForReconnect() }
                    continue
                }
                try? await Task.sleep(for: .seconds(2))
                guard !Task.isCancelled else { return }
                waited += 1
                if step == .checkingPIN, waited >= 3 {
                    handshake?.gaveNoAnswer()
                    showPairing()
                }
                writeToPod(TripperHandshake.keepOpen)
            }
        }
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
        knowsThisPhone = false
        dropLinkForReconnect()
    }

    private func podWrote(_ bytes: [UInt8]) {
        guard handshake != nil, let packets = handshake?.received(bytes, clock: podClock), !packets.isEmpty else { return }
        sendToPod(packets)
    }

    private func linkValidated(_ info: ClusterLinkInfo, navigation: CBCharacteristic, status: CBCharacteristic?) {
        guard let peripheral, lifecycle.validated(peripheral.identifier, epoch: lifecycle.epoch) else { return }
        retryTask?.cancel()
        discoveryTimeout?.cancel()
        lifecycle.resetRetryBudget()
        let transport = CoreBluetoothClusterTransport(peripheral: peripheral, navigation: navigation, status: status)
        self.transport = transport
        rememberColourScreen(Self.hasColourScreen(name: names.joined(separator: " "), characteristics: (navigation.service?.characteristics ?? []).map(\.uuid)))
        coordinator.blinksCloseTurns = !hasColourScreen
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
        state = .ready(info)
        coordinator.linkReady(pump, driver: driver, greeting: greeting)
        return pump
    }

    /// Only Bajaj's colour dashboards have a playlist, favourites or recent calls.
    static func hasColourScreen(name: String?, characteristics: [CBUUID]) -> Bool {
        let name = name?.uppercased() ?? ""
        return name.contains("TFT") || name.contains("NS400") || characteristics.contains { colourOnly.contains($0) }
    }

    private static let colourOnly = ["0510", "0910", "0B10"].map { CBUUID(string: "\($0)676E-6972-6565-6E69-676E4543544F") }

    private func handleStateChange() {
        switch central.state {
        case .poweredOn:
            if case .unavailable = state { state = .idle }
            if scansWhenOn {
                scansWhenOn = false
                scan()
            } else if wantConnection || peripheral == nil {
                connectRemembered()
            }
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
        state = .unavailable(reason)
    }
}

extension BikeConnection: CBCentralManagerDelegate {
    nonisolated func centralManagerDidUpdateState(_ central: CBCentralManager) {
        MainActor.assumeIsolated { handleStateChange() }
    }

    nonisolated func centralManager(_ central: CBCentralManager, willRestoreState dict: [String: Any]) {
        let restored = (dict[CBCentralManagerRestoredStatePeripheralsKey] as? [CBPeripheral] ?? []).map(\.identifier)
        MainActor.assumeIsolated {
            guard let id = rememberedBikeID, restored.contains(id),
                  let target = self.central.retrievePeripherals(withIdentifiers: [id]).first else { return }
            wantConnection = true
            peripheral = target
            target.delegate = self
        }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral,
                                    advertisementData: [String: Any], rssi RSSI: NSNumber) {
        let id = peripheral.identifier
        let advertised = advertisementData[CBAdvertisementDataLocalNameKey] as? String
        let name = advertised ?? peripheral.name
        let rssi = RSSI.intValue
        MainActor.assumeIsolated {
            guard let name, !name.isEmpty else { return }
            if let index = discovered.firstIndex(where: { $0.id == id }) {
                discovered[index].rssi = rssi
                if let advertised, !advertised.isEmpty { discovered[index].name = advertised }
            } else {
                discovered.append(DiscoveredBike(id: id, name: name, rssi: rssi))
            }
        }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        let id = peripheral.identifier
        MainActor.assumeIsolated {
            guard let current = self.peripheral, current.identifier == id, lifecycle.isCurrent(id),
                  state != .discovering, !state.isReady else { return }
            discoverLink(current)
        }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        let id = peripheral.identifier
        MainActor.assumeIsolated {
            guard self.peripheral?.identifier == id, lifecycle.isCurrent(id) else { return }
            endFailedLink(.interrupted, cancelPeripheral: false)
        }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral,
                                    error: Error?) {
        let id = peripheral.identifier
        MainActor.assumeIsolated {
            guard self.peripheral?.identifier == id, lifecycle.isCurrent(id) else { return }
            if releasingLink {
                finishLinkRelease(cancelPeripheral: false)
            } else {
                endFailedLink(.interrupted, cancelPeripheral: false)
            }
        }
    }
}

extension BikeConnection: CBPeripheralDelegate {
    nonisolated func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        let id = peripheral.identifier
        let failed = error != nil
        MainActor.assumeIsolated {
            guard self.peripheral?.identifier == id, lifecycle.isCurrent(id) else { return }
            // Once the link is up, discovery only serves the console's service list.
            if state.isReady {
                guard !failed, !releasingLink else { return }
                let services = self.peripheral?.services ?? []
                unexploredServices = services.count
                for service in services { self.peripheral?.discoverCharacteristics(nil, for: service) }
                recordGatt()
                return
            }
            guard state == .discovering else { return }
            guard !failed else { return endFailedLink(.interrupted, cancelPeripheral: true) }
            guard let found = identify(self.peripheral?.services ?? []) else {
                return endFailedLink(.incompatible(.serviceNotFound), cancelPeripheral: true)
            }
            // Its name said something else: start over with what this kind needs.
            let wasPrepared = profile.answersOnPhone == found.profile.answersOnPhone
            remember(found.profile)
            guard wasPrepared else { return endFailedLink(.interrupted, cancelPeripheral: true) }
            self.peripheral?.discoverCharacteristics(found.profile.id == .bajajOTC ? [navigationUUID, statusUUID, controlUUID] + Self.colourOnly
                : found.profile.notify.map { [CBUUID(string: found.profile.write), CBUUID(string: $0)] }, for: found.service)
            for service in self.peripheral?.services ?? [] where found.profile.otherServices.contains(where: { CBUUID(string: $0) == service.uuid }) {
                self.peripheral?.discoverCharacteristics(nil, for: service)
            }
        }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService,
                                error: Error?) {
        let id = peripheral.identifier
        let serviceID = service.uuid.uuidString
        let failed = error != nil
        MainActor.assumeIsolated {
            guard self.peripheral?.identifier == id, lifecycle.isCurrent(id) else { return }
            if state.isReady {
                unexploredServices -= 1
                if !releasingLink { recordGatt() }
                return
            }
            let wanted = ([profile.service] + profile.otherServices).map { CBUUID(string: $0) }
            guard state == .discovering, session == nil, wanted.contains(CBUUID(string: serviceID)) else { return }
            guard !failed else { return endFailedLink(.interrupted, cancelPeripheral: true) }
            guard let current = self.peripheral,
                  let clusterService = current.services?.first(where: { $0.uuid == CBUUID(string: profile.service) }) else { return }
            guard profile.id == .bajajOTC else {
                let found = (current.services ?? []).filter { wanted.contains($0.uuid) }
                if found.allSatisfy({ $0.characteristics != nil }) { check(clusterService, as: profile) }
                return
            }
            let characteristics = clusterService.characteristics ?? []
            let navigation = characteristics.first { $0.uuid == navigationUUID }
            let status = characteristics.first { $0.uuid == statusUUID }
            let result = ClusterGATT.validate(
                serviceFound: true,
                navigation: navigation.map { Self.properties($0.properties) },
                status: status.map { Self.properties($0.properties) },
                maximumWriteLength: { mode in
                    current.maximumWriteValueLength(for: mode == .withResponse ? .withResponse : .withoutResponse)
                }
            )
            switch result {
            case .success(let info):
                if let navigation { linkValidated(info, navigation: navigation, status: status) }
            case .failure(let failure):
                endFailedLink(.incompatible(failure), cancelPeripheral: true)
            }
        }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic,
                                error: Error?) {
        let id = peripheral.identifier, listening = error == nil && characteristic.isNotifying, uuid = characteristic.uuid.uuidString
        MainActor.assumeIsolated {
            if self.peripheral?.identifier == id, lifecycle.isCurrent(id), session != nil {
                guard listening else { return endFailedLink(.interrupted, cancelPeripheral: true) }
                return finished(.listen(uuid))
            }
            guard self.peripheral?.identifier == id, lifecycle.isCurrent(id), state == .discovering, let driver, checked != nil else { return }
            guard listening else { return endFailedLink(.interrupted, cancelPeripheral: true) }
            openLink(greeting: driver.greeting(firstTime: !knowsThisPhone, clock: podClock))
        }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didWriteValueFor characteristic: CBCharacteristic,
                                error: Error?) {
        let uuid = characteristic.uuid.uuidString.uppercased()
        let id = peripheral.identifier
        let message = error?.localizedDescription
        MainActor.assumeIsolated {
            // Only the current bike's answers count; anything else belongs to a link that's gone.
            guard self.peripheral?.identifier == id, lifecycle.isCurrent(id) else { return }
            if case .write(_, let written, true) = waitingFor, written == uuid, let step = waitingFor {
                guard message == nil else { return endFailedLink(.interrupted, cancelPeripheral: true) }
                return finished(step)
            }
            if pump == nil, podAnswersDue > 0 { return podAnswersDue -= 1 }
            switch router.complete(uuid) {
            case .raw:
                onConsoleEvent?(.wrote(characteristic: uuid, error: message))
                pump?.channelReleased()
            case .pump(let channel):
                if let sent = transport?.lastWrite { onWriteAnswered?(Int(sent.duration(to: .now).seconds * 1_000)) }
                pump?.didCompleteWrite(on: channel, success: message == nil)
            case .none:
                break
            }
        }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic,
                                error: Error?) {
        let uuid = characteristic.uuid.uuidString
        let id = peripheral.identifier
        let bytes = characteristic.value.map { [UInt8]($0) }
        let message = error?.localizedDescription
        MainActor.assumeIsolated {
            guard self.peripheral?.identifier == id, lifecycle.isCurrent(id) else { return }
            if session != nil {
                guard let bytes, message == nil else {
                    if !state.isReady { endFailedLink(.interrupted, cancelPeripheral: true) }
                    return
                }
                let next = session?.received(bytes, from: uuid) ?? []
                // The question was answered in time, even if the next one can't go out just yet.
                if !next.isEmpty { stepTimer?.cancel() }
                return run(next)
            }
            if let driver {
                // Speed, odometer and the like: not used and not logged.
                if let bytes, let reason = driver.refusal(bytes) { endFailedLink(.incompatible(.refused(reason)), cancelPeripheral: true) }
                return
            }
            onConsoleEvent?(.read(characteristic: uuid, bytes: bytes, error: message))
        }
    }

    nonisolated func peripheralIsReady(toSendWriteWithoutResponse peripheral: CBPeripheral) {
        let id = peripheral.identifier
        MainActor.assumeIsolated {
            guard self.peripheral?.identifier == id, lifecycle.isCurrent(id) else { return }
            pump?.transportReadyForWriteWithoutResponse()
        }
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

/// Bridges the RideCore write pump to one connected peripheral.
final class CoreBluetoothClusterTransport: ClusterWriteTransport {
    private let peripheral: CBPeripheral
    private let navigation: CBCharacteristic
    private let status: CBCharacteristic?
    /// When the write now waiting for an answer was sent; there is never more than one.
    private(set) var lastWrite: ContinuousClock.Instant?

    init(peripheral: CBPeripheral, navigation: CBCharacteristic, status: CBCharacteristic?) {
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
