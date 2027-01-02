import CoreLocation
import Foundation
import Observation

@MainActor
@Observable
final class WatchNavigationSession: NSObject, CLLocationManagerDelegate {
    enum Status: Equatable { case stopped, requesting, active, denied }

    private(set) var status = Status.stopped
    private(set) var activeSessionID: UUID?
    @ObservationIgnored private let manager = CLLocationManager()
    @ObservationIgnored private var wantsStart = false
    @ObservationIgnored private var foreground = false

    var isActive: Bool { status == .active }

    override init() {
        super.init()
        manager.delegate = self
        manager.activityType = .automotiveNavigation
        manager.desiredAccuracy = kCLLocationAccuracyHundredMeters
        manager.distanceFilter = 250
    }

    func setForeground(_ active: Bool) {
        foreground = active
        if active, wantsStart { startIfAllowed() }
    }

    func start() {
        wantsStart = true
        startIfAllowed()
    }

    func stop() {
        wantsStart = false
        manager.stopUpdatingLocation()
        manager.allowsBackgroundLocationUpdates = false
        activeSessionID = nil
        status = .stopped
    }

    private func startIfAllowed() {
        guard foreground, wantsStart, status != .active else { return }
        switch manager.authorizationStatus {
        case .notDetermined:
            guard status != .requesting else { return }
            status = .requesting
            manager.requestWhenInUseAuthorization()
        case .authorizedAlways, .authorizedWhenInUse:
            manager.allowsBackgroundLocationUpdates = true
            manager.startUpdatingLocation()
            activeSessionID = UUID()
            status = .active
        case .denied, .restricted:
            stop()
            status = .denied
        @unknown default:
            stop()
            status = .denied
        }
    }

    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        let authorization = manager.authorizationStatus
        Task { @MainActor [weak self] in
            guard let self else { return }
            if authorization == .denied || authorization == .restricted {
                stop()
                status = .denied
            } else if wantsStart {
                startIfAllowed()
            } else if status == .denied {
                status = .stopped
            }
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didFailWithError error: any Error) {
        guard (error as? CLError)?.code == .denied else { return }
        Task { @MainActor [weak self] in
            self?.stop()
            self?.status = .denied
        }
    }
}
