import Foundation
import Observation
import RideCore

/// Opt-in ride summaries, kept on this phone only: at most 100 rides or 30 days,
/// excluded from backups. Each summary holds times and an estimated distance;
/// never positions or a track. Where a ride went to is kept by name unless the rider turns that off.
@MainActor
@Observable
final class RideHistoryStore {
    private struct Contents: Codable {
        /// Consent token; nil when history is off. A new token per enable.
        var consentEpoch: UUID?
        var rides: [RideSummary] = []
        var draft: RideSummary?
        /// Rides the rider deleted while still resumable; never recreated.
        var deleted: [RideID] = []
        var archive: Archive?
    }

    /// Totals of rides too old to be kept one by one.
    struct Archive: Codable, Equatable {
        var rides = 0
        var metres = 0.0
        var seconds = 0.0
        var longestMetres = 0.0
        /// So that a ride whose GPS track is still here isn't counted twice.
        var ids: [RideID] = []

        mutating func add(_ ride: RideSummary) {
            guard !ids.contains(ride.id) else { return }
            rides += 1
            if ride.estimatedMetres.isFinite { metres += max(ride.estimatedMetres, 0) }
            if ride.activeSeconds.isFinite { seconds += max(ride.activeSeconds, 0) }
            if ride.estimatedMetres.isFinite { longestMetres = max(longestMetres, ride.estimatedMetres) }
            ids = Array((ids + [ride.id]).suffix(1_000))
        }
    }

    private struct Recording {
        let id: RideID
        let startedAt: Date
        let epoch: UUID
        var accumulator: RideAccumulator
        var revision: Int
        var lastFlush: Date
        var lastFlushFix: MonotonicInstant?
        var about: RideAbout?
    }

    static let draftInterval: TimeInterval = 60

    private(set) var rides: [RideSummary] = []
    private(set) var archive = Archive()
    private(set) var problem: String?
    /// Stored history couldn't be read; it is kept untouched until discarded.
    private(set) var isBlocked = false
    /// Nothing is wrong with what merely couldn't be opened.
    var isDiscardable: Bool { isBlocked && !file.isUnavailable }
    var enabled: Bool { contents.consentEpoch != nil }

    @ObservationIgnored private var contents = Contents()
    @ObservationIgnored private var recording: Recording?
    @ObservationIgnored private var needsNameSave = false
    @ObservationIgnored private let file: RecordFile<Contents>
    @ObservationIgnored private let defaults: UserDefaults
    /// Set before an opt-out is written and cleared once it is stored, so an opt-out
    /// whose file write failed still holds after a restart.
    private static let optOutPendingKey = "historyOptOutPending"
    /// The ending of a ride whose final write failed: "<ride id>|<outcome>|<seconds since 1970>".
    /// Without it the draft left on disk would come back as an interrupted ride.
    private static let finishPendingKey = "historyFinishPending"

    init(directory: URL, now: Date, defaults: UserDefaults = .standard, io: RecordIO = .real) {
        self.defaults = defaults
        file = RecordFile(directory: directory, name: "history.json", schemaVersion: 1, maxBytes: 512 * 1_024, io: io)
        open(now: now)
    }

    /// Reads the stored history after all, if it couldn't be opened before.
    func reopen(now: Date) { if file.isUnavailable { open(now: now) } }

    private func open(now: Date) {
        do {
            contents = try file.load() ?? Contents()
            (isBlocked, problem) = (false, nil)
        } catch {
            isBlocked = true
            problem = file.isUnavailable ? "Stored ride history can't be opened right now. \(StoreError.triedAgain)"
                : "Stored ride history can't be read (it may be from a newer version). Discard it to record again."
        }
        var changed = false
        if defaults.bool(forKey: Self.optOutPendingKey) {
            // A previous opt-out couldn't be stored: it still applies, also to the ride it interrupted.
            changed = contents.consentEpoch != nil || contents.draft != nil
            contents.consentEpoch = nil
            contents.draft = nil
        }
        // A draft left by a stopped app becomes an interrupted ride at its last observation.
        if let draft = contents.draft {
            upsert(draft, now: now)
            contents.draft = nil
            changed = true
        }
        // A resumed ride can finish before its first new draft is due.
        let ending = (defaults.string(forKey: Self.finishPendingKey) ?? "").split(separator: "|").map(String.init)
        if ending.count == 3, let i = contents.rides.firstIndex(where: { $0.id.description == ending[0] }),
           let outcome = RideSummary.Outcome(rawValue: ending[1]), let ended = Double(ending[2]), ended.isFinite {
            contents.rides[i].outcome = outcome
            contents.rides[i].lastObservedAt = Date(timeIntervalSince1970: ended)
            changed = true
        }
        let before = contents.rides
        prune(now: now)
        changed = changed || before != contents.rides
        publish()
        if changed { save() }
        if defaults.bool(forKey: Self.optOutPendingKey), !isBlocked, problem == nil {
            defaults.removeObject(forKey: Self.optOutPendingKey)
        }
    }

    /// Turning history off stops recording at once and is never undone by a failed save:
    /// the choice is also kept in preferences until the history file records it.
    func setEnabled(_ on: Bool) {
        let before = contents
        if on {
            guard contents.consentEpoch == nil else { return }
            contents.consentEpoch = UUID()
            if save() {
                defaults.removeObject(forKey: Self.optOutPendingKey)
            } else {
                contents = before
            }
        } else {
            defaults.set(true, forKey: Self.optOutPendingKey)
            contents.consentEpoch = nil
            contents.draft = nil
            recording = nil
            if save() {
                defaults.removeObject(forKey: Self.optOutPendingKey)
            } else {
                problem = "History is off and nothing is recorded, but the change couldn't be saved to the history file. It will be applied again next time the app opens."
            }
        }
    }

    /// Explicitly throws away stored history that couldn't be read.
    func discardStored() {
        do {
            try file.delete()
            defaults.removeObject(forKey: Self.optOutPendingKey)
            defaults.removeObject(forKey: Self.finishPendingKey)
            contents = Contents()
            recording = nil
            isBlocked = false
            rides = []
            archive = Archive()
            problem = nil
        } catch {
            problem = "Couldn't remove the stored ride history."
        }
    }

    /// Whether this ride ended for good (and must not be offered for recovery).
    func isFinished(_ id: RideID) -> Bool {
        contents.rides.contains { $0.id == id && $0.outcome.isTerminal }
    }

    /// Starts recording a new ride if history is on now.
    func begin(_ id: RideID, startedAt: Date, now: Date) {
        guard let epoch = contents.consentEpoch, !contents.deleted.contains(id) else {
            recording = nil
            return
        }
        recording = Recording(id: id, startedAt: startedAt, epoch: epoch, accumulator: RideAccumulator(),
                              revision: 0, lastFlush: now)
        // Records that this ride started with history on, so a resume after a restart may continue it.
        flushDraft(now: now)
    }

    /// The next leg of the ride being recorded: totals and revision carry on; only the
    /// position anchor resets, so the gap at the stop is never counted.
    func continueRide(_ id: RideID) {
        guard recording?.id == id else { return }
        recording?.accumulator.breakSegment()
    }

    /// A ride resumed after the app stopped. It records again only if it was being
    /// recorded under the consent that is still in force, continuing from its saved totals.
    func resume(_ id: RideID, now: Date) {
        if recording?.id == id { return continueRide(id) }
        guard let epoch = contents.consentEpoch, !contents.deleted.contains(id) else {
            recording = nil
            return
        }
        if let previous = contents.draft.flatMap({ $0.id == id ? $0 : nil })
            ?? contents.rides.first(where: { $0.id == id }) {
            guard previous.consentEpoch == epoch, !previous.outcome.isTerminal else {
                recording = nil
                return
            }
            recording = Recording(id: id, startedAt: previous.startedAt, epoch: epoch,
                                  accumulator: RideAccumulator(baselineSeconds: previous.activeSeconds,
                                                               baselineMetres: previous.estimatedMetres),
                                  revision: previous.revision, lastFlush: now, about: previous.about)
        } else {
            // Never saved under this consent: it wasn't being recorded, so it isn't now.
            recording = nil
        }
    }

    var isRecording: Bool { recording != nil }
    var recordedAbout: RideAbout? { recording?.about }

    func describe(_ id: RideID, _ about: RideAbout) {
        guard recording?.id == id, recording?.about != about else { return }
        recording?.about = about
        // Not with the next draft: until then an interrupted ride would be of no known kind.
        if contents.draft?.id == id {
            contents.draft?.about = about
        } else if let index = contents.rides.firstIndex(where: { $0.id == id }) {
            // Resumed after a restart, which had turned the draft into an interrupted ride.
            contents.rides[index].about = about
        } else {
            return
        }
        save()
    }

    /// The rider no longer wants destinations kept.
    func forgetNames() {
        recording?.about?.title = nil
        guard needsNameSave || contents.draft?.about?.title != nil || contents.rides.contains(where: { $0.about?.title != nil }) else { return }
        contents.draft?.about?.title = nil
        for index in contents.rides.indices { contents.rides[index].about?.title = nil }
        needsNameSave = !save()
    }

    private func prune(now: Date) {
        let kept = RideHistoryPolicy.pruned(contents.rides, now: now), ids = Set(kept.map(\.id))
        var archive = contents.archive ?? Archive()
        // The newest version of each ride that is leaving.
        for ride in contents.rides.sorted(by: { $0.revision > $1.revision }) where !ids.contains(ride.id) { archive.add(ride) }
        if archive != (contents.archive ?? Archive()) { contents.archive = archive }
        contents.rides = kept
    }

    func add(_ fix: LocationFix, now: Date) {
        guard let last = recording?.lastFlush else { return }
        recording?.accumulator.add(fix)
        let anchor = recording?.lastFlushFix ?? fix.observedAt
        recording?.lastFlushFix = anchor
        if now.timeIntervalSince(last) >= Self.draftInterval || fix.observedAt.duration(since: anchor) >= .seconds(Self.draftInterval) {
            flushDraft(now: now)
            recording?.lastFlushFix = fix.observedAt
        }
    }

    /// Saves the current totals now (e.g. on reaching a stop), so a restart there loses nothing.
    func checkpoint(now: Date) {
        flushDraft(now: now)
    }

    /// Leg change, reroute or pause: distance is not bridged across it.
    func breakSegment() {
        recording?.accumulator.breakSegment()
    }

    func finish(_ outcome: RideSummary.Outcome, now: Date) {
        guard let recording else { return }
        upsert(summary(recording, outcome: outcome, now: now), now: now)
        contents.draft = nil
        self.recording = nil
        if !save() {
            defaults.set("\(recording.id)|\(outcome.rawValue)|\(now.timeIntervalSince1970)", forKey: Self.finishPendingKey)
        }
    }

    /// False (and nothing changed) when the deletion couldn't be stored.
    @discardableResult
    func delete(_ id: RideID) -> Bool {
        let before = contents
        contents.rides.removeAll { $0.id == id }
        if contents.draft?.id == id { contents.draft = nil }
        contents.deleted.append(id)
        contents.deleted = Array(contents.deleted.suffix(50))
        guard save() else {
            contents = before
            publish()
            return false
        }
        if recording?.id == id { recording = nil }
        return true
    }

    @discardableResult
    func deleteAll() -> Bool {
        let before = contents
        // The newest last, because only a recent ride can still be resumed.
        contents.deleted.append(contentsOf: contents.rides.reversed().map(\.id))
        if let id = recording?.id { contents.deleted.append(id) }
        contents.deleted = Array(contents.deleted.suffix(50))
        contents.rides = []
        contents.draft = nil
        contents.archive = nil
        guard save() else {
            contents = before
            publish()
            return false
        }
        recording = nil
        return true
    }

    /// Summary fields only, for the rider to share.
    func exportJSON() -> String {
        struct Row: Encodable {
            let title: String
            let startedAt: Date
            let endedAt: Date
            let activeMinutes: Int
            let estimatedKilometres: Double
            let outcome: String
            let destination: String?
        }
        let rows = contents.rides.map {
            Row(title: $0.title, startedAt: $0.startedAt, endedAt: $0.lastObservedAt,
                activeMinutes: Int(exactly: ($0.activeSeconds / 60).rounded()) ?? 0,
                estimatedKilometres: ($0.estimatedMetres / 100).rounded() / 10, outcome: $0.outcome.rawValue,
                destination: $0.about?.title)
        }
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        encoder.dateEncodingStrategy = .iso8601
        return (try? encoder.encode(rows)).map { String(decoding: $0, as: UTF8.self) } ?? "[]"
    }

    private func flushDraft(now: Date) {
        guard var recording else { return }
        recording.revision += 1
        recording.lastFlush = now
        recording.lastFlushFix = nil
        self.recording = recording
        contents.draft = summary(recording, outcome: .interrupted, now: now)
        save()
    }

    private func summary(_ r: Recording, outcome: RideSummary.Outcome, now: Date) -> RideSummary {
        RideSummary(id: r.id, startedAt: r.startedAt, lastObservedAt: now, activeSeconds: r.accumulator.activeSeconds,
                    estimatedMetres: r.accumulator.estimatedMetres, outcome: outcome, revision: r.revision + 1,
                    consentEpoch: r.epoch, about: r.about)
    }

    private func upsert(_ summary: RideSummary, now: Date) {
        guard !contents.deleted.contains(summary.id) else { return }
        contents.rides.removeAll { $0.id == summary.id }
        contents.rides.append(summary)
        prune(now: now)
    }

    private func publish() {
        rides = contents.rides
        archive = contents.archive ?? Archive()
    }

    @discardableResult
    private func save() -> Bool {
        publish()
        guard !isBlocked else { return false }
        do {
            try file.save(contents)
            needsNameSave = false
            defaults.removeObject(forKey: Self.finishPendingKey)
            problem = file.backupExclusionFailed ? "Ride history may be included in phone backups." : nil
            return true
        } catch {
            problem = "Ride history couldn't be saved. The change was not kept."
            return false
        }
    }
}
