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
    var publishWidgets: @MainActor (WidgetSnapshot) -> Void = { _ in }
    var groupTransport: @MainActor () -> GroupTransport = { WebSocketGroupTransport() }
    var weatherClient: (any WeatherClient)? = nil
    var crashMotion: (any CrashMotionClient)? = nil
    var crashNotifications: (any CrashNotificationClient)? = nil
    var crashAlarm: (any CrashAlarmClient)? = nil
    var watchLink: (any WatchLink)? = nil

    static func live() -> AppDependencies {
        let network = MobileNetwork()
        let clock = SystemRideClock()
        return AppDependencies(clock: clock, timers: SystemRideTimers(), storage: StorageLocation.standard,
                        calls: CallMonitor(), speech: SystemSpeechClient(), audio: SystemAudioSessionClient(),
                        liveActivities: true, activitySink: ActivityKitSink(),
                        bluetoothWaits: CBManager.authorization == .notDetermined,
                        parking: CoreLocationParkingLocator(), connectivity: PathConnectivity(), networkBars: network.bars, publishWidgets: { snapshot in
                            if snapshot.save() { WidgetCenter.shared.reloadAllTimelines() }
                        }, weatherClient: OpenMeteoWeatherClient(), crashMotion: SystemCrashMotion(clock: clock),
                        crashNotifications: SystemCrashNotifications(), crashAlarm: SystemCrashAlarm(),
                        watchLink: SystemWatchLink())
    }
}
