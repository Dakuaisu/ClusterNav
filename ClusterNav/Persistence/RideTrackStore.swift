import Foundation
import Observation
import RideCore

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
    /// Said again after every recording, because only deleting all tracks gets rid of those files.
    @ObservationIgnored private var unreadableTracks: String?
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
        for position in index.indices where stored.contains(index[position].id) && index[position].needsMetricsBackfill {
            do {
                guard let track = try trackFile(index[position].id).load() else { continue }
                index[position].updateMetrics(from: track)
                changed = true
            } catch .unavailable {
                isUnavailable = true
            } catch {
                unreadable = true
                // Do not repeatedly read payloads we cannot decode.
                index[position].metricsVersion = RideTrackMetadata.currentMetricsVersion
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
        guard index.contains(where: { $0.about?.title != nil }) else { return }
        for position in index.indices { index[position].about?.title = nil }
        saveIndex()
        publish()
    }

    /// Tracks from before the highest point was kept, read one at a time off the main thread.
    func findHighestPoints() async {
        for id in index.filter({ $0.knowsHighest != true && $0.endedAt != nil }).map(\.id) {
            let url = trackFile(id).url
            let read = await Task.detached(priority: .utility) { () -> Result<RideTrack?, StoreError> in
                do throws(StoreError) {
                    return .success(try RecordFile<RideTrack>.read(url, schemaVersion: 1, maxBytes: Self.maxTrackBytes))
                } catch {
                    return .failure(error)
                }
            }.value
            guard !Task.isCancelled else { return }
            guard let position = index.firstIndex(where: { $0.id == id }) else { continue }
            switch read {
            case .success(let track?): index[position].updateHighest(from: track)
            case .success(nil), .failure(.unavailable): continue
            // It won't be readable the next time either.
            case .failure: index[position].knowsHighest = true
            }
            saveIndex()
            publish()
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
        flush()
    }

    func finish(_ id: RideID, now: Date) {
        guard var track = active, track.id == id, let file = activeFile else { return }
        pendingNavigationFlush = nil
        track.endedAt = now
        track.complete = !hasGap
        let saved = write(track, to: file)
        // The draft on disk has no ending either. It gets one when the next ride begins.
        if !saved {
            track.complete = false
            track.endedAt = nil
        }
        active = nil
        activeFile = nil
        legStartedAt = nil
        cached = track
        record(track)
        saveIndex()
        problem = saved ? unreadableTracks : Self.saveFailed
        publish()
        makeRoom()
    }

    /// Not when a ride begins: one that ends within a minute isn't kept.
    private func makeRoom() {
        while index.count > Self.maxTracks, let oldest = index.first, delete(oldest.id) {}
    }

    /// Saves now, before returning. For moments with nothing after them, like a pause.
    func flush() {
        pendingNavigationFlush = nil
        guard let active, let activeFile else { return }
        let saved = write(active, to: activeFile)
        checkpointed(RideTrackMetadata(active), saved: saved)
    }

    /// Saves without holding up the ride screen.
    private func checkpoint() {
        pendingNavigationFlush = nil
        guard let active, let activeFile else { return }
        guard prepareDirectory(), let save = try? activeFile.backgroundSave() else {
            return checkpointed(RideTrackMetadata(active), saved: false)
        }
        writeQueue.async { [weak self] in
            let saved = (try? save(active)) != nil
            let metadata = RideTrackMetadata(active)
            DispatchQueue.main.async {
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

    /// Returns once every checkpoint so far is on disk and recorded.
    func settle() async {
        await withCheckedContinuation { done in
            writeQueue.async { DispatchQueue.main.async { done.resume() } }
        }
    }

    /// Ends drafts that can no longer be continued (a discarded recovery, changed consent,
    /// a newer ride) at their last recorded point, as incomplete.
    func closeAbandonedDrafts() {
        var changed = false
        for entry in index where entry.endedAt == nil && entry.id != active?.id {
            let file = trackFile(entry.id)
            guard var track = (try? file.load()) ?? nil else { continue }
            track.endedAt = track.segments.reversed().lazy.compactMap(\.last).first?.timestamp ?? track.startedAt
            track.complete = false
            guard write(track, to: file) else { continue }
            if cached?.id == track.id { cached = track }
            record(track)
            changed = true
        }
        if changed {
            saveIndex()
            publish()
            makeRoom()
        }
    }

    func route(_ id: RideID) -> RideTrack? {
        if let active, active.id == id { return active }
        if cached?.id != id { cached = (try? trackFile(id).load()) ?? nil }
        return cached
    }

    /// `route` without blocking the screen that asked: a long ride is megabytes of JSON.
    func loadRoute(_ id: RideID) async -> RideTrack? {
        if let active, active.id == id { return active }
        if let cached, cached.id == id { return cached }
        let url = trackFile(id).url
        let track = await Task.detached(priority: .userInitiated) {
            (try? RecordFile<RideTrack>.read(url, schemaVersion: 1, maxBytes: Self.maxTrackBytes)) ?? nil
        }.value
        // It may have been deleted while it was being read.
        guard let track, index.contains(where: { $0.id == id }) else { return nil }
        if active?.id != id { cached = track }
        return track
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
        try? indexFile.save(index)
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
