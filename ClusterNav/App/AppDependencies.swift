import CoreBluetooth
import Foundation
import RideCore
import WidgetKit

/// Whether a phone call is ringing, dialling or connected.
@MainActor
protocol CallStateSource: AnyObject {
    var onChange: ((_ active: Bool, _ anotherBegan: Bool) -> Void)? { get set }
    var callInProgress: Bool { get }
}

extension CallMonitor: CallStateSource {}

/// Everything time-, storage- and platform-related that AppModel needs, supplied
/// before any live service starts. Tests pass virtual time and fakes; the app uses `live()`.
@MainActor
struct AppDependencies {
    var clock: RideClock
    var timers: RideTimers
    var storage: URL
    var calls: CallStateSource
    var speech: SpeechClient
    var audio: AudioSessionClient
    var liveActivities: Bool
    var activitySink: ActivitySink
    var startBluetooth = true
    /// Nil for the phone's own.
    var radio: (any BikeCentral)?
    /// The rider hasn't been asked about Bluetooth yet.
    var bluetoothWaits = false
    var parking: ParkingLocator
    var connectivity: Connectivity
    /// Of the mobile network, from 0 to 4.
    var networkBars: @MainActor () -> Int = { 4 }
    var publishWidgets: @MainActor (WidgetSnapshot) -> Bool = { _ in true }
    var groupTransport: @MainActor () -> GroupTransport = { WebSocketGroupTransport() }
    /// Nil in a build without the routing library.
    var onDeviceRouter: OnDeviceRouter?
    /// Nil for a store that fetches nothing.
    var packs: OfflinePackStore?
    /// Nil for the store above.
    var mapPacks: (any MapPackSource)?
    /// Nil for MapLibre's.
    var makeMapSurface: OfflineMapController.MakeSurface?
    var reminderScheduler: any ReminderScheduler = SystemReminderScheduler()
    var vaultKeys: any VaultKeyStore = KeychainVaultKeyStore()
    var roadAlertQuery: RoadAlerts.Query? = nil
    var weatherClient: (any WeatherClient)? = nil
    var crashMotion: (any CrashMotionClient)? = nil
    var crashNotifications: (any CrashNotificationClient)? = nil
    var crashAlarm: (any CrashAlarmClient)? = nil
    var watchLink: (any WatchLink)? = nil
    var autoRideNotices: (any AutoRideNotices)? = nil

    static func live() -> AppDependencies {
        let network = MobileNetwork()
        let clock = SystemRideClock()
        // A file on this Mac, in tests, can't be read by the background session.
        let isLocalFile = AppConfiguration.packCatalogue(configured: nil, override: UserDefaults.standard.string(forKey: "packCatalogueURL"))?.isFileURL == true
        let packs = OfflinePackStore(directory: StorageLocation.standard, transfers: PackDownloader(configuration: isLocalFile ? .ephemeral : nil))
        let router = OnDeviceEngineFactory.make().map { OnDeviceRouter(engine: $0, packs: packs) }
        if let router { packs.changeRoutingTiles = { router.changeTiles($0, completion: $1) } }
        let crashNotifications = SystemCrashNotifications()
        var dependencies = AppDependencies(clock: clock, timers: SystemRideTimers(), storage: StorageLocation.standard,
                        calls: CallMonitor(), speech: SystemSpeechClient(), audio: SystemAudioSessionClient(),
                        liveActivities: true, activitySink: ActivityKitSink(),
                        bluetoothWaits: CBManager.authorization == .notDetermined,
                        parking: CoreLocationParkingLocator(), connectivity: PathConnectivity(), networkBars: network.bars, publishWidgets: { snapshot in
                            guard snapshot.save() else { return false }
                            WidgetCenter.shared.reloadAllTimelines()
                            return true
                        }, onDeviceRouter: router, packs: packs, weatherClient: OpenMeteoWeatherClient(),
                        crashMotion: SystemCrashMotion(clock: clock), crashNotifications: crashNotifications,
                        crashAlarm: SystemCrashAlarm())
        dependencies.autoRideNotices = SystemAutoRideNotices(sharing: crashNotifications)
        #if N250_WATCH
        dependencies.watchLink = SystemWatchLink()
        #endif
        #if DEBUG
        if ProcessInfo.processInfo.arguments.contains("-groupLoopback") { dependencies.groupTransport = { LoopbackGroupTransport() } }
        let arguments = ProcessInfo.processInfo.arguments
        if let option = arguments.firstIndex(of: "-garageUITest"), arguments.indices.contains(option + 1),
           let id = UUID(uuidString: arguments[option + 1]) {
            dependencies.storage = StorageLocation.standard.appendingPathComponent("GarageUITest-\(id.uuidString)", isDirectory: true)
        }
        #if targetEnvironment(simulator)
        if let option = arguments.firstIndex(of: "-vaultUITest"), arguments.indices.contains(option + 1),
           let id = UUID(uuidString: arguments[option + 1]) {
            dependencies.storage = StorageLocation.standard.appendingPathComponent("VaultUITest-\(id.uuidString)", isDirectory: true)
            dependencies.vaultKeys = MemoryVaultKeyStore()
        }
        #endif
        #endif
        return dependencies
    }
}
