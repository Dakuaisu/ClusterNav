import Foundation
import Observation
import RideCore
import UIKit

struct RideTrackPoint: Codable, Equatable, Sendable {
    let coordinate: Coordinate
    let timestamp: Date
    let horizontalAccuracy: Double
    var altitude: Double? = nil
    var verticalAccuracy: Double? = nil
    var speed: Double? = nil
    var speedAccuracy: Double? = nil
    var course: Double? = nil
    var courseAccuracy: Double? = nil
    var navigation: TrackNavigation? = nil

    /// Nil where the phone wasn't sure enough. With an accuracy of 0 or less the altitude means nothing.
    var reliableAltitude: Double? {
        guard let altitude, altitude.isFinite, let verticalAccuracy, verticalAccuracy > 0, verticalAccuracy <= 30 else { return nil }
        return altitude
    }
}

struct RideTrack: Codable, Identifiable, Equatable, Sendable {
    let id: RideID
    let startedAt: Date
    let consentEpoch: String
    var endedAt: Date?
    /// False for an interrupted recording, a storage failure or a capacity limit.
    var complete: Bool
    var segments: [[RideTrackPoint]]
    var pointCount: Int { segments.reduce(0) { $0 + $1.count } }

    static let privacyRadiusMetres = 500.0

    /// A copy for sharing. Use the first and last guidance-quality fixes as anchors,
    /// omit uncertain leading/trailing fixes, and widen the zones by the reported
    /// endpoint uncertainty and by a little that nobody knows. A removed stretch leaves a gap in the exported route.
    func hidingEnds(within radius: Double = RideTrack.privacyRadiusMetres) -> RideTrack {
        let points = segments.flatMap { $0 }
        var shared = self
        func reliable(_ point: RideTrackPoint) -> Bool {
            (0...FixRequirement.current.maxAccuracy).contains(point.horizontalAccuracy)
        }
        guard let first = points.firstIndex(where: reliable), let last = points.lastIndex(where: reliable),
              let start = points.first, let end = points.last,
              start.horizontalAccuracy.isFinite, start.horizontalAccuracy >= 0,
              end.horizontalAccuracy.isFinite, end.horizontalAccuracy >= 0 else {
            shared.segments = []
            return shared
        }
        // Protect the plausible area around even a coarse endpoint, not just the
        // better anchor: the rider may have moved since the last accurate fix.
        let hidden = GPXExport.hiddenMetres(id.raw, atLeast: radius)
        let anchors = [(points[first], hidden.start), (start, hidden.start), (points[last], hidden.end), (end, hidden.end)]
        var offset = 0
        shared.segments = segments.flatMap { segment in
            defer { offset += segment.count }
            return segment.enumerated().split { index, point in
                !(first...last).contains(offset + index) || anchors.contains { anchor, metres in
                    point.coordinate.distance(to: anchor.coordinate) <= metres + anchor.horizontalAccuracy + max(point.horizontalAccuracy, 0)
                }
            }.map { part in
                part.map { _, point in
                    var point = point
                    point.navigation?.sequence = nil
                    point.navigation?.stepMetres = nil
                    point.navigation?.remainingMetres = nil
                    point.navigation?.remainingSeconds = nil
                    return point
                }
            }
        }
        return shared
    }

    var gpx: String { RideGPX.encode(self) }
}

struct RideTrackMetadata: Codable, Identifiable, Equatable {
    fileprivate static let currentMetricsVersion = 1

    let id: RideID
    let startedAt: Date
    var endedAt: Date?
    var complete: Bool
    var pointCount: Int
    var segmentCount: Int
    var distanceMetres: Double?
    var averageKmh: Double?
    var maximumKmh: Double?
    /// Metres above the sea; nil when no reading was good enough.
    var highestMetres: Double?
    fileprivate var knowsHighest: Bool?
    /// Kept only here, not in the track itself.
    var about: RideAbout?
    fileprivate var metricsVersion: Int?
    /// A finish was queued but its file and index may not both have reached disk.
    fileprivate var finishing: Bool?
    /// A damaged payload is not repeatedly decoded at every launch.
    fileprivate var unreadable: Bool?

    fileprivate var needsMetricsBackfill: Bool { (metricsVersion ?? 0) < Self.currentMetricsVersion }

    init(_ track: RideTrack, calculatingMetrics: Bool = true) {
        id = track.id
        startedAt = track.startedAt
        endedAt = track.endedAt
        complete = track.complete
        pointCount = track.pointCount
        segmentCount = track.segments.filter { !$0.isEmpty }.count
        metricsVersion = Self.currentMetricsVersion
        if calculatingMetrics { updateMetrics(from: track) }
    }

    fileprivate mutating func updateHighest(from track: RideTrack) {
        highestMetres = track.segments.joined().lazy.compactMap(\.reliableAltitude).max()
        knowsHighest = true
    }

    fileprivate mutating func updateMetrics(from track: RideTrack) {
        var distance = 0.0
        var hasPair = false
        for segment in track.segments {
            for (first, second) in zip(segment, segment.dropFirst()) {
                distance += first.coordinate.distance(to: second.coordinate)
                hasPair = true
            }
        }
        distanceMetres = hasPair && distance.isFinite ? distance : nil
        updateHighest(from: track)
        let speeds = track.speedSummary
        averageKmh = speeds.averageKmh.flatMap { $0.isFinite ? $0 : nil }
        maximumKmh = speeds.maximumKmh.flatMap { $0.isFinite ? $0 : nil }
        metricsVersion = Self.currentMetricsVersion
    }
}

/// Separate, opt-in raw GPS history: one file per track, so a ride only ever rewrites
/// its own recording, plus a small index that can always be rebuilt from those files.
/// A draft is deliberately incomplete on disk: a crash or lost buffered fixes can never
/// be mistaken for a complete recording. The newest `maxTracks` are kept.
@MainActor
@Observable
final class RideTrackStore {
    private(set) var enabled: Bool
    private(set) var problem: String?
    /// Newest first.
    private(set) var tracks: [RideTrackMetadata] = []
    @ObservationIgnored private let directory: URL
    @ObservationIgnored private let singleFileURLs: [URL]
    @ObservationIgnored private let io: RecordIO
    @ObservationIgnored private let defaults: UserDefaults
    @ObservationIgnored private let indexFile: RecordFile<[RideTrackMetadata]>
    /// Oldest first.
    @ObservationIgnored private var index: [RideTrackMetadata] = []
    @ObservationIgnored private var active: RideTrack?
    @ObservationIgnored private var activeFile: RecordFile<RideTrack>?
    @ObservationIgnored private var cached: RideTrack?
    @ObservationIgnored private var legStartedAt: Date?
    @ObservationIgnored private var hasGap = false
    @ObservationIgnored private var lastFlush: Date?
    @ObservationIgnored private var pendingNavigationFlush: UUID?
    /// Until the track write succeeds, the disk index must still describe a resumable draft.
    @ObservationIgnored private var pendingFinishes: [RideID: (token: UUID, draft: RideTrackMetadata)] = [:]
    /// Said again after every recording, because only deleting all tracks gets rid of those files.
    @ObservationIgnored private var unreadableTracks: String?
    @ObservationIgnored private var needsNameSave = false
    /// Something couldn't be opened, which says nothing about what is in it.
    private(set) var isUnavailable = false
    /// Checkpoints are encoded and written here: a long ride takes long enough to drop
    /// frames. Everything else that touches a track file waits for it first, so an old
    /// checkpoint can neither replace a newer save nor bring back a deleted track.
    @ObservationIgnored private let writeQueue = DispatchQueue(label: "com.n250ride.track-writes", qos: .utility)
    private static let enabledKey = "rideTracksEnabled"
    private static let epochKey = "rideTracksConsentEpoch"
    static let maxPoints = 20_000
    static let maxTracks = 100
    /// Allow space for sensor readings and navigation metadata on every point.
    nonisolated private static let maxTrackBytes = 32 * 1_024 * 1_024
    private static let unreadable = "Some saved tracks couldn't be read. Delete all GPS tracks to discard them."
    private static let unavailable = "Some saved tracks can't be opened right now. \(StoreError.triedAgain)"
    private static let saveFailed = "Tracks couldn't be saved; the recording may be incomplete."
    private static let incomplete = "This track is incomplete."
    private static let full = "Track point limit reached; this recording is incomplete."

    init(directory parent: URL, defaults: UserDefaults, io: RecordIO = .real) {
        self.defaults = defaults
        self.io = io
        enabled = defaults.bool(forKey: Self.enabledKey)
        directory = parent.appendingPathComponent("PrivateRideTracks", isDirectory: true)
        singleFileURLs = [parent, directory].map { $0.appendingPathComponent("ride-tracks.json") }
        indexFile = RecordFile(directory: directory, name: "index.json", schemaVersion: 1,
                               maxBytes: 1_024 * 1_024, io: io)
        open()
    }

    /// Reads the tracks after all, if something couldn't be opened before.
    func reopen() { if isUnavailable, active == nil { open() } }

    private func open() {
        isUnavailable = false
        var unreadable = !splitSingleFiles()
        do {
            for entry in try indexFile.load() ?? [] {
                // One made from the track itself since then knows everything but what kind of ride it was.
                if let position = index.firstIndex(where: { $0.id == entry.id }) { index[position].about = index[position].about ?? entry.about }
                else { index.append(entry) }
            }
        } catch {
            // The index is derived data, rebuilt from the track files. One from a newer version may hold more than that.
            switch error {
            case .unavailable: isUnavailable = true
            case .unknownSchema: break
            case .corrupt, .tooLarge: try? indexFile.delete()
            }
        }
        let files = try? FileManager.default.contentsOfDirectory(atPath: directory.path)
        let stored = Set((files ?? [])
            .compactMap { UUID(uuidString: ($0 as NSString).deletingPathExtension) }.map { RideID($0) })
        let known = index.count
        if files != nil { index.removeAll { !stored.contains($0.id) } }
        else if !index.isEmpty { isUnavailable = true }
        var changed = index.count != known
        unreadable = unreadable || index.contains { $0.unreadable == true }
        for position in index.indices where stored.contains(index[position].id)
            && (index[position].finishing == true || index[position].endedAt == nil) && index[position].unreadable != true {
            do {
                guard let track = try trackFile(index[position].id).load() else { continue }
                // The app may have stopped after the track was written but before its index was updated.
                if index[position].finishing == true || index[position].endedAt == nil && track.endedAt != nil {
                    let about = index[position].about
                    index[position] = RideTrackMetadata(track)
                    index[position].about = about
                    changed = true
                } else if index[position].needsMetricsBackfill {
                    index[position].updateMetrics(from: track)
                    changed = true
                }
            } catch .unavailable {
                isUnavailable = true
            } catch {
                unreadable = true
                // Do not repeatedly read payloads we cannot decode.
                index[position].metricsVersion = RideTrackMetadata.currentMetricsVersion
                index[position].finishing = nil
                index[position].unreadable = true
                changed = true
            }
        }
        for id in stored where !index.contains(where: { $0.id == id }) {
            do {
                guard let track = try trackFile(id).load() else { continue }
                index.append(RideTrackMetadata(track))
                changed = true
            } catch .unavailable {
                isUnavailable = true
            } catch {
                unreadable = true
            }
        }
        index.sort { $0.startedAt < $1.startedAt }
        if changed { saveIndex() }
        unreadableTracks = unreadable ? Self.unreadable : isUnavailable ? Self.unavailable : nil
        problem = unreadableTracks
        publish()
        if !isUnavailable, !index.contains(where: { $0.endedAt == nil }) { makeRoom() }
    }

    func setEnabled(_ on: Bool) {
        guard enabled != on else { return }
        enabled = on
        defaults.set(on, forKey: Self.enabledKey)
        defaults.set(UUID().uuidString, forKey: Self.epochKey)
        if !on {
            let now = Date()
            if let active {
                hasGap = true
                finish(active.id, now: now)
            }
            // Consent changed: no earlier draft may be continued.
            closeAbandonedDrafts()
        }
    }

    /// Called only for a new journey, never for a recovery or a later leg.
    func begin(_ id: RideID, startedAt: Date) {
        guard enabled, !index.contains(where: { $0.id == id }) else { return }
        if let active { finish(active.id, now: startedAt) }
        closeAbandonedDrafts()
        let epoch = defaults.string(forKey: Self.epochKey) ?? UUID().uuidString
        defaults.set(epoch, forKey: Self.epochKey)
        let track = RideTrack(id: id, startedAt: startedAt, consentEpoch: epoch,
                              endedAt: nil, complete: false, segments: [[]])
        active = track
        activeFile = trackFile(id)
        hasGap = false
        legStartedAt = startedAt
        lastFlush = startedAt
        index.append(RideTrackMetadata(track))
        flush()
    }

    /// Only resumes a draft that existed before interruption under uninterrupted consent.
    func resume(_ id: RideID, at now: Date) {
        guard enabled, let epoch = defaults.string(forKey: Self.epochKey) else { return }
        if active?.id != id {
            writeQueue.sync {}
            let file = trackFile(id)
            guard index.contains(where: { $0.id == id && $0.endedAt == nil }),
                  let track = (try? file.load()) ?? nil, track.endedAt == nil, track.consentEpoch == epoch
            else { return }
            if let active { finish(active.id, now: now) }
            active = track
            activeFile = file
            hasGap = true
        }
        legStartedAt = now
        active?.segments.append([])
        lastFlush = now
        flush()
    }

    var isRecording: Bool { enabled && active != nil }

    func describe(_ id: RideID, _ about: RideAbout) {
        guard let position = index.firstIndex(where: { $0.id == id }), index[position].about != about else { return }
        index[position].about = about
        saveIndex()
        publish()
    }

    func forgetNames() {
        guard needsNameSave || index.contains(where: { $0.about?.title != nil }) else { return }
        for position in index.indices { index[position].about?.title = nil }
        needsNameSave = true
        saveIndex()
        publish()
    }

    /// Tracks from before the highest point was kept, read one at a time off the main thread.
    func findHighestPoints() async {
        var changed = false
        defer {
            if changed { saveIndex(); publish() }
        }
        for entry in index where entry.endedAt != nil && (entry.needsMetricsBackfill || entry.knowsHighest != true) {
            let id = entry.id
            let url = trackFile(id).url
            let read = await readAfterWrites(url)
            guard !Task.isCancelled else { return }
            var updated = entry
            switch read {
            case .success(let track?):
                updated = await Task.detached(priority: .utility) {
                    var result = entry
                    if result.needsMetricsBackfill { result.updateMetrics(from: track) }
                    else { result.updateHighest(from: track) }
                    return result
                }.value
            case .success(nil), .failure(.unavailable): continue
            // It won't be readable the next time either.
            case .failure:
                updated.knowsHighest = true
                updated.metricsVersion = RideTrackMetadata.currentMetricsVersion
                updated.unreadable = true
            }
            guard let position = index.firstIndex(of: entry) else { continue }
            index[position] = updated
            if updated.unreadable == true { unreadableTracks = Self.unreadable; problem = Self.unreadable }
            changed = true
        }
    }

    @discardableResult
    func add(_ sample: LocationSample, now: Date, awaitingNavigation: Bool = false) -> Bool {
        if pendingNavigationFlush != nil { checkpoint() }
        guard enabled, let recorded = active?.pointCount, let legStartedAt, sample.timestamp >= legStartedAt,
              sample.timestamp.timeIntervalSinceReferenceDate.isFinite,
              sample.horizontalAccuracy.isFinite, sample.horizontalAccuracy >= 0 else { return false }
        let lastPoint = active?.segments.reversed().lazy.compactMap(\.last).first
        if let lastPoint, sample.timestamp <= lastPoint.timestamp { return false }
        guard recorded < Self.maxPoints else {
            hasGap = true
            problem = Self.full
            return false
        }
        // Mutated in place: a copy here would duplicate the whole recording on every fix.
        if active?.segments.isEmpty == true { active?.segments.append([]) }
        if let last = active?.segments.last?.last, sample.timestamp.timeIntervalSince(last.timestamp) > 5 {
            active?.segments.append([])
            hasGap = true
            problem = Self.incomplete
        }
        if let segment = active?.segments.indices.last {
            let sensor = LocationSample(coordinate: sample.coordinate, horizontalAccuracy: sample.horizontalAccuracy,
                                        timestamp: sample.timestamp, altitude: sample.altitude,
                                        verticalAccuracy: sample.verticalAccuracy, speed: sample.speed,
                                        speedAccuracy: sample.speedAccuracy, course: sample.course,
                                        courseAccuracy: sample.courseAccuracy)
            active?.segments[segment].append(
                RideTrackPoint(coordinate: sample.coordinate, timestamp: sample.timestamp,
                               horizontalAccuracy: sample.horizontalAccuracy,
                               altitude: sensor.altitude, verticalAccuracy: sensor.verticalAccuracy,
                               speed: sensor.speed, speedAccuracy: sensor.speedAccuracy,
                               course: sensor.course, courseAccuracy: sensor.courseAccuracy))
        }
        if let active { record(active, calculatingMetrics: false) }
        // Every time would draw History again once a second for hours, though it shows none of this.
        if recorded < 60 || recorded.isMultiple(of: 60) { publish() }
        // With the last point too, because no other comes to save it.
        if now.timeIntervalSince(lastFlush ?? now) >= 20 || recorded + 1 == Self.maxPoints {
            lastFlush = now
            if awaitingNavigation {
                let token = UUID()
                pendingNavigationFlush = token
                DispatchQueue.main.async { [weak self] in
                    guard let self, self.pendingNavigationFlush == token else { return }
                    self.checkpoint()
                }
            } else {
                checkpoint()
            }
        }
        return true
    }

    func attachNavigation(_ navigation: TrackNavigation, timestamp: Date) {
        guard enabled, legStartedAt != nil, let segment = active?.segments.indices.last,
              let point = active?.segments[segment].indices.last,
              active?.segments[segment][point].timestamp == timestamp,
              active?.segments[segment][point].navigation == nil else { return }
        active?.segments[segment][point].navigation = navigation
        if pendingNavigationFlush != nil { checkpoint() }
    }

    /// Pause at a stop; no fixes are accepted until a new leg starts.
    func pause() {
        legStartedAt = nil
        checkpoint(keepAwake: true)
    }

    func finish(_ id: RideID, now: Date) {
        guard var track = active, track.id == id, let file = activeFile else { return }
        pendingNavigationFlush = nil
        let token = UUID(), draft = index.first(where: { $0.id == id }) ?? RideTrackMetadata(track)
        pendingFinishes[id] = (token, draft)
        track.endedAt = now
        track.complete = !hasGap
        active = nil
        activeFile = nil
        legStartedAt = nil
        cached = track
        record(track)
        saveIndex()
        problem = unreadableTracks
        publish()
        let finished = track
        guard prepareDirectory(), let save = try? file.backgroundSave() else {
            return finishSaved(finished, token: token, saved: false)
        }
        let background = TrackBackgroundTime()
        writeQueue.async { [weak self] in
            let saved = (try? save(finished)) != nil
            DispatchQueue.main.async {
                defer { background.end() }
                self?.finishSaved(finished, token: token, saved: saved)
            }
        }
    }

    private func finishSaved(_ track: RideTrack, token: UUID, saved: Bool) {
        guard pendingFinishes[track.id]?.token == token else { return }
        pendingFinishes[track.id] = nil
        guard index.contains(where: { $0.id == track.id }) else { return }
        if !saved {
            var incomplete = track
            incomplete.complete = false
            incomplete.endedAt = nil
            if cached?.id == track.id { cached = incomplete }
            record(incomplete)
            problem = Self.saveFailed
        }
        saveIndex()
        publish()
        if active == nil { makeRoom() }
    }

    /// Not when a ride begins: one that ends within a minute isn't kept.
    private func makeRoom() {
        guard !isUnavailable else { return }
        while index.count > Self.maxTracks, let oldest = index.first, delete(oldest.id) {}
    }

    /// Saves now, before returning.
    func flush() {
        pendingNavigationFlush = nil
        guard let active, let activeFile else { return }
        let saved = write(active, to: activeFile)
        checkpointed(RideTrackMetadata(active), saved: saved)
    }

    /// Saves without holding up the ride screen.
    private func checkpoint(keepAwake: Bool = false) {
        pendingNavigationFlush = nil
        guard let active, let activeFile else { return }
        let background = keepAwake ? TrackBackgroundTime() : nil
        guard prepareDirectory(), let save = try? activeFile.backgroundSave() else {
            background?.end()
            return checkpointed(RideTrackMetadata(active), saved: false)
        }
        writeQueue.async { [weak self] in
            let saved = (try? save(active)) != nil
            let metadata = RideTrackMetadata(active)
            DispatchQueue.main.async {
                defer { background?.end() }
                // Finished, deleted or replaced meanwhile: that already recorded its own result.
                guard let self, let live = self.active, live.id == metadata.id else { return }
                // Fixes that arrived during the save are already counted.
                var metadata = metadata
                metadata.pointCount = live.pointCount
                metadata.segmentCount = live.segments.filter { !$0.isEmpty }.count
                self.checkpointed(metadata, saved: saved)
            }
        }
    }

    private func checkpointed(_ metadata: RideTrackMetadata, saved: Bool) {
        if saved {
            problem = !hasGap ? unreadableTracks : metadata.pointCount < Self.maxPoints ? Self.incomplete : Self.full
        } else {
            hasGap = true
            problem = Self.saveFailed
        }
        if let position = index.firstIndex(where: { $0.id == metadata.id }) {
            var metadata = metadata
            metadata.about = index[position].about
            index[position] = metadata
        }
        else { index.append(metadata) }
        saveIndex()
        publish()
    }

    /// Returns once queued track operations are on disk and recorded.
    func settle() async {
        await withCheckedContinuation { done in
            writeQueue.async { DispatchQueue.main.async { done.resume() } }
        }
    }

    /// Ends drafts that can no longer be continued (a discarded recovery, changed consent,
    /// a newer ride) at their last recorded point, as incomplete.
    func closeAbandonedDrafts() {
        let urls = index.filter { $0.endedAt == nil && $0.id != active?.id }.map { trackFile($0.id).url }
        guard !urls.isEmpty, prepareDirectory() else { return }
        let io = io, background = TrackBackgroundTime()
        writeQueue.async { [weak self] in
            var closed: [RideTrack] = []
            for url in urls {
                guard var track = (try? RecordFile<RideTrack>.read(url, schemaVersion: 1, maxBytes: Self.maxTrackBytes)) ?? nil,
                      track.endedAt == nil else { continue }
                track.endedAt = track.segments.reversed().lazy.compactMap(\.last).first?.timestamp ?? track.startedAt
                track.complete = false
                guard (try? RecordFile<RideTrack>.write(track, to: url, schemaVersion: 1, maxBytes: Self.maxTrackBytes, io: io)) != nil
                else { continue }
                closed.append(track)
            }
            DispatchQueue.main.async {
                defer { background.end() }
                guard let self else { return }
                var changed = false
                for track in closed where self.active?.id != track.id && self.index.contains(where: { $0.id == track.id && $0.endedAt == nil }) {
                    if self.cached?.id == track.id { self.cached = track }
                    self.record(track)
                    changed = true
                }
                if changed {
                    self.saveIndex()
                    self.publish()
                    if self.active == nil { self.makeRoom() }
                }
            }
        }
    }

    func route(_ id: RideID) -> RideTrack? {
        if let active, active.id == id { return active }
        if cached?.id != id {
            writeQueue.sync {}
            cached = (try? trackFile(id).load()) ?? nil
        }
        return cached
    }

    /// `route` without blocking the screen that asked: a long ride is megabytes of JSON.
    func loadRoute(_ id: RideID) async -> RideTrack? {
        if let active, active.id == id { return active }
        if let cached, cached.id == id { return cached }
        let url = trackFile(id).url
        guard case .success(let track?) = await readAfterWrites(url) else { return nil }
        // It may have been deleted while it was being read.
        guard index.contains(where: { $0.id == id }) else { return nil }
        if let active, active.id == id { return active }
        if let cached, cached.id == id { return cached }
        if active?.id != id { cached = track }
        return track
    }

    private func readAfterWrites(_ url: URL) async -> Result<RideTrack?, StoreError> {
        await withCheckedContinuation { done in
            writeQueue.async {
                do throws(StoreError) {
                    done.resume(returning: .success(try RecordFile<RideTrack>.read(url, schemaVersion: 1, maxBytes: Self.maxTrackBytes)))
                } catch {
                    done.resume(returning: .failure(error))
                }
            }
        }
    }

    @discardableResult
    func delete(_ id: RideID) -> Bool {
        writeQueue.sync {}
        do {
            try trackFile(id).delete()
        } catch {
            problem = "Couldn't delete the recap."
            return false
        }
        if active?.id == id {
            pendingNavigationFlush = nil
            active = nil
            activeFile = nil
            legStartedAt = nil
        }
        if cached?.id == id { cached = nil }
        pendingFinishes[id] = nil
        index.removeAll { $0.id == id }
        saveIndex()
        publish()
        return true
    }

    /// Also discards anything unreadable, including recordings in an earlier layout.
    @discardableResult
    func deleteAll() -> Bool {
        writeQueue.sync {}
        do {
            for url in singleFileURLs + [directory] where FileManager.default.fileExists(atPath: url.path) {
                try FileManager.default.removeItem(at: url)
            }
        } catch {
            problem = "Couldn't delete the saved tracks."
            return false
        }
        try? indexFile.delete()
        index = []
        pendingNavigationFlush = nil
        pendingFinishes.removeAll()
        active = nil
        activeFile = nil
        cached = nil
        legStartedAt = nil
        unreadableTracks = nil
        isUnavailable = false
        problem = nil
        publish()
        return true
    }

    func exportGPX(_ id: RideID, hidingEnds: Bool = false) -> String? {
        guard let track = route(id) else { return nil }
        return (hidingEnds ? track.hidingEnds() : track).gpx
    }

    private func trackFile(_ id: RideID) -> RecordFile<RideTrack> {
        RecordFile(directory: directory, name: "\(id).json", schemaVersion: 1, maxBytes: Self.maxTrackBytes, io: io)
    }

    /// Coordinates are written only into a directory already excluded from backups.
    private func prepareDirectory() -> Bool {
        do {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            try io.excludeFromBackup(directory)
            return true
        } catch {
            return false
        }
    }

    private func write(_ track: RideTrack, to file: RecordFile<RideTrack>) -> Bool {
        writeQueue.sync {}
        guard prepareDirectory() else { return false }
        do {
            try file.save(track)
            return true
        } catch {
            return false
        }
    }

    /// Best effort: a missing or outdated index is rebuilt from the track files at launch.
    private func saveIndex() {
        guard prepareDirectory() else { return }
        let durable = index.map { entry in
            guard var draft = pendingFinishes[entry.id]?.draft else { return entry }
            draft.about = entry.about
            draft.finishing = true
            return draft
        }
        if (try? indexFile.save(durable)) != nil { needsNameSave = false }
    }

    private func record(_ track: RideTrack, calculatingMetrics: Bool = true) {
        var entry = RideTrackMetadata(track, calculatingMetrics: calculatingMetrics)
        if let position = index.firstIndex(where: { $0.id == track.id }) {
            if !calculatingMetrics {
                entry.distanceMetres = index[position].distanceMetres
                entry.averageKmh = index[position].averageKmh
                entry.maximumKmh = index[position].maximumKmh
                entry.highestMetres = index[position].highestMetres
                entry.knowsHighest = index[position].knowsHighest
            }
            entry.about = index[position].about
            index[position] = entry
        } else {
            index.append(entry)
        }
    }

    private func publish() {
        tracks = index.reversed()
    }

    /// Earlier builds kept every track in one file. False when one of those can't be read;
    /// it is then left untouched until the rider deletes all tracks.
    private func splitSingleFiles() -> Bool {
        var readable = true
        for url in singleFileURLs where FileManager.default.fileExists(atPath: url.path) {
            let old = RecordFile<[RideTrack]>(directory: url.deletingLastPathComponent(), name: url.lastPathComponent,
                                              schemaVersion: 1, maxBytes: 8 * 1_024 * 1_024, io: io)
            guard let stored = (try? old.load()) ?? nil else {
                if old.isUnavailable { isUnavailable = true } else { readable = false }
                continue
            }
            let moved = stored.allSatisfy { track in
                let file = trackFile(track.id)
                return FileManager.default.fileExists(atPath: file.url.path) || write(track, to: file)
            }
            if moved { try? old.delete() } else { readable = false }
        }
        return readable
    }
}

@MainActor
private final class TrackBackgroundTime {
    private var task = UIBackgroundTaskIdentifier.invalid

    init() {
        task = UIApplication.shared.beginBackgroundTask(withName: "Save GPS track") { [weak self] in self?.end() }
    }

    func end() {
        guard task != .invalid else { return }
        let finished = task
        task = .invalid
        UIApplication.shared.endBackgroundTask(finished)
    }
}
