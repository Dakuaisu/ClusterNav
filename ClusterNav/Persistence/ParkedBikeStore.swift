import CoreLocation
import Foundation
import Observation
import RideCore
import UIKit

struct ParkedSpot: Codable, Equatable, Sendable {
    let coordinate: Coordinate
    let accuracy: Double
    let savedAt: Date
    /// The bike has connected again since, so it may have been moved.
    var connectedSince = false
    /// Saved by the rider, not on a disconnection. Nil in older records.
    var manual: Bool?
}

/// Where the bike was last left. Only the latest spot is kept, on this phone.
@MainActor
@Observable
final class ParkedBikeStore {
    private(set) var spot: ParkedSpot? {
        didSet { if spot != oldValue { onChange?() } }
    }
    @ObservationIgnored var onChange: (() -> Void)?
    private(set) var problem: String?
    var automatic: Bool {
        didSet { defaults.set(automatic, forKey: Self.automaticKey) }
    }
    @ObservationIgnored private let file: RecordFile<ParkedSpot>
    @ObservationIgnored private let defaults: UserDefaults
    private static let automaticKey = "saveParkedBike"

    init(directory: URL, defaults: UserDefaults) {
        self.defaults = defaults
        automatic = defaults.object(forKey: Self.automaticKey) as? Bool ?? true
        file = RecordFile(directory: directory, name: "parked-bike.json", schemaVersion: 1, maxBytes: 10_000)
        spot = (try? file.load()) ?? nil
    }

    /// Reads the spot after all, if it couldn't be opened before.
    func reopen() { if file.isUnavailable { spot = (try? file.load()) ?? nil } }

    static let sameStopMetres = 150.0

    /// The rider's own pin is kept when the bike disconnects at that same stop.
    func save(_ sample: LocationSample, manual: Bool) {
        if !manual, let spot, spot.manual == true, !spot.connectedSince,
           spot.coordinate.distance(to: sample.coordinate) < Self.sameStopMetres { return }
        store(ParkedSpot(coordinate: sample.coordinate, accuracy: sample.horizontalAccuracy, savedAt: sample.timestamp,
                         manual: manual))
    }

    func bikeConnected() {
        guard var spot, !spot.connectedSince else { return }
        spot.connectedSince = true
        store(spot)
    }

    func missed(manual: Bool, needsAlways: Bool = false) {
        problem = if manual { "Couldn't get your position. Try again under open sky." }
            else if needsAlways { "The bike disconnected while the phone was locked or another app was open, when iOS gives this app no position." }
            else { "Couldn't get your position when the bike disconnected." }
    }

    func forget() {
        do {
            try file.delete()
            spot = nil
            problem = nil
        } catch {
            problem = "Couldn't remove the parked spot."
        }
    }

    private func store(_ new: ParkedSpot) {
        do {
            try file.replace(with: new)
            spot = new
            problem = nil
        } catch {
            problem = "Couldn't save the parked spot on this phone."
        }
    }
}

/// One short position request for the parked spot.
@MainActor
protocol ParkingLocator: AnyObject {
    func locate(_ completion: @escaping @MainActor (LocationSample?) -> Void)
    func cancel()
}

@MainActor
final class CoreLocationParkingLocator: ParkingLocator {
    private lazy var client = makeClient()
    private let makeClient: @MainActor () -> LocationClient
    private var best: LocationSample?
    private var completion: (@MainActor (LocationSample?) -> Void)?
    private var timeout: Task<Void, Never>?
    /// Asks iOS not to pause the app yet, and returns how to end that. It says when the time runs out.
    typealias StayAwake = @MainActor (_ expired: @escaping @MainActor () -> Void) -> () -> Void
    private let stayAwake: StayAwake
    private var letSleep: (() -> Void)?

    init(makeClient: @escaping @MainActor () -> LocationClient = { CoreLocationClient() },
         stayAwake: @escaping StayAwake = { expired in
             let time = BackgroundTime(expired)
             return { time.end() }
         }) {
        self.makeClient = makeClient
        self.stayAwake = stayAwake
    }

    static let goodAccuracy = 30.0
    static let usableAccuracy = 100.0

    func locate(_ completion: @escaping @MainActor (LocationSample?) -> Void) {
        cancel()
        self.completion = completion
        client.onSamples = { [weak self] in self?.received($0) }
        client.onAuthorizationDenied = { [weak self] in self?.finish() }
        // Before starting, which may answer at once.
        timeout = Task { [weak self] in
            try? await Task.sleep(for: .seconds(10))
            if !Task.isCancelled { self?.finish() }
        }
        letSleep = stayAwake { [weak self] in self?.finish() }
        client.start(background: true, precise: true)
    }

    func cancel() {
        completion = nil
        finish()
    }

    private func received(_ samples: [LocationSample]) {
        for sample in samples where (0...Self.usableAccuracy).contains(sample.horizontalAccuracy)
            && abs(sample.timestamp.timeIntervalSinceNow) < 15 {
            if best.map({ sample.horizontalAccuracy < $0.horizontalAccuracy }) ?? true { best = sample }
        }
        if let best, best.horizontalAccuracy <= Self.goodAccuracy { finish() }
    }

    private func finish() {
        guard timeout != nil else { return }
        timeout?.cancel()
        timeout = nil
        client.stop()
        let answer = (completion, best, letSleep)
        (completion, best, letSleep) = (nil, nil, nil)
        answer.0?(answer.1)
        answer.2?()
    }
}

@MainActor
private final class BackgroundTime {
    private var task = UIBackgroundTaskIdentifier.invalid

    init(_ expired: @escaping @MainActor () -> Void) {
        task = UIApplication.shared.beginBackgroundTask(withName: "Parked bike") { expired() }
    }

    func end() {
        guard task != .invalid else { return }
        let finished = task
        task = .invalid
        UIApplication.shared.endBackgroundTask(finished)
    }

    deinit {
        guard task != .invalid else { return }
        Task { @MainActor [task] in UIApplication.shared.endBackgroundTask(task) }
    }
}
