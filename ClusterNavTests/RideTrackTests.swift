import Foundation
import MapKit
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct RideTrackTests {
    let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    let defaults = UserDefaults(suiteName: "RideTrackTests-\(UUID())")!
    let point = Coordinate(latitude: 12.97, longitude: 77.59)!
    let start = Date(timeIntervalSince1970: 1_700_000_000)

    @Test func segmentedRoutePersistsAndExportsOriginalMeasurements() async throws {
        let store = RideTrackStore(directory: directory, defaults: defaults)
        let id = RideID()
        store.setEnabled(true)
        store.begin(id, startedAt: start)
        store.add(LocationSample(coordinate: point, horizontalAccuracy: 4.5, timestamp: start), now: start)
        store.pause()
        store.add(LocationSample(coordinate: point, horizontalAccuracy: 8, timestamp: start), now: start)
        store.resume(id, at: start.addingTimeInterval(10))
        store.add(LocationSample(coordinate: point, horizontalAccuracy: 7, timestamp: start.addingTimeInterval(11)),
                  now: start.addingTimeInterval(11))
        store.finish(id, now: start.addingTimeInterval(12))
        await store.settle()
        let reloaded = RideTrackStore(directory: directory, defaults: defaults)
        let route = try #require(reloaded.route(id))
        #expect(route.complete)
        #expect(route.segments.map(\.count) == [1, 1])
        #expect(route.segments[0][0].timestamp == start)
        #expect(route.segments[0][0].horizontalAccuracy == 4.5)
        let gpx = try #require(reloaded.exportGPX(id))
        #expect(gpx.components(separatedBy: "<trkseg>").count == 3)
        #expect(gpx.contains("<pv:horizontalAccuracy>4.5</pv:horizontalAccuracy>"))
        #expect(reloaded.delete(id))
        #expect(reloaded.route(id) == nil)
    }

    @Test func sensorMeasurementsPersistAndInvalidValuesAreDiscarded() async throws {
        let store = RideTrackStore(directory: directory, defaults: defaults)
        let id = RideID()
        store.setEnabled(true)
        store.begin(id, startedAt: start)
        var sample = LocationSample(coordinate: point, horizontalAccuracy: 4, timestamp: start,
                                    altitude: -12, verticalAccuracy: 3, speed: 6, speedAccuracy: 1,
                                    course: 90, courseAccuracy: 2)
        sample.speed = .nan
        store.add(sample, now: start)
        store.finish(id, now: start.addingTimeInterval(1))
        await store.settle()
        let saved = try #require(RideTrackStore(directory: directory, defaults: defaults).route(id)?.segments.first?.first)
        #expect(saved.altitude == -12 && saved.verticalAccuracy == 3)
        #expect(saved.speed == nil && saved.speedAccuracy == nil)
        #expect(saved.course == 90 && saved.courseAccuracy == 2)
    }

    @Test func optOutPreservesButCannotResumeOldJourney() throws {
        let store = RideTrackStore(directory: directory, defaults: defaults)
        let id = RideID()
        store.setEnabled(true)
        store.begin(id, startedAt: start)
        store.add(LocationSample(coordinate: point, horizontalAccuracy: 1, timestamp: start), now: start)
        store.setEnabled(false)
        store.setEnabled(true)
        store.resume(id, at: start)
        store.add(LocationSample(coordinate: point, horizontalAccuracy: 2, timestamp: start), now: start)
        let route = try #require(store.route(id))
        #expect(!route.complete)
        #expect(route.pointCount == 1)
    }

    @Test func interruptedRecoveryStaysIncomplete() throws {
        let id = RideID()
        let first = RideTrackStore(directory: directory, defaults: defaults)
        first.setEnabled(true)
        first.begin(id, startedAt: start)
        first.add(LocationSample(coordinate: point, horizontalAccuracy: 3, timestamp: start), now: start)
        first.flush()
        let second = RideTrackStore(directory: directory, defaults: defaults)
        second.resume(id, at: start.addingTimeInterval(5))
        second.finish(id, now: start.addingTimeInterval(6))
        #expect(try #require(second.route(id)).complete == false)
    }

    @Test func sourceTimesRejectOldFixesAndSplitOnlyUnexpectedGaps() async throws {
        let store = RideTrackStore(directory: directory, defaults: defaults)
        let id = RideID()
        store.setEnabled(true)
        store.begin(id, startedAt: start)
        func add(_ seconds: TimeInterval, accuracy: Double = 1) {
            store.add(LocationSample(coordinate: point, horizontalAccuracy: accuracy,
                                     timestamp: start.addingTimeInterval(seconds)), now: start)
        }
        add(-1)
        add(0)
        add(0, accuracy: 2)
        add(5)
        add(4)
        add(11)
        store.pause()
        store.resume(id, at: start.addingTimeInterval(30))
        add(11, accuracy: 2)
        add(29)
        add(30)
        store.finish(id, now: start.addingTimeInterval(31))
        await store.settle()
        let route = try #require(RideTrackStore(directory: directory, defaults: defaults).route(id))
        #expect(route.segments.map(\.count) == [2, 1, 1])
        #expect(!route.complete)
    }

    @Test func backupExclusionFailurePreventsWritingCoordinates() throws {
        let writes = TrackWriteCounter()
        let io = RecordIO(write: { _, _ in writes.increment() }, excludeFromBackup: { _ in
            throw CocoaError(.fileWriteNoPermission)
        })
        let store = RideTrackStore(directory: directory, defaults: defaults, io: io)
        store.setEnabled(true)
        store.begin(RideID(), startedAt: start)
        #expect(store.problem != nil)
        #expect(writes.count == 0)
        #expect(storedFiles().isEmpty)
    }

    @Test func singleFileLayoutIsSplitPerTrackAndDeletionIsDurable() throws {
        let id = RideID()
        let original = RideTrack(id: id, startedAt: start, consentEpoch: "legacy", endedAt: start,
                                 complete: true, segments: [[RideTrackPoint(coordinate: point, timestamp: start,
                                                                             horizontalAccuracy: 1)]])
        let legacy = RecordFile<[RideTrack]>(directory: directory, name: "ride-tracks.json", schemaVersion: 1,
                                              maxBytes: 8 * 1_024 * 1_024)
        try legacy.save([original])
        let store = RideTrackStore(directory: directory, defaults: defaults)
        #expect(store.route(id) == original)
        #expect(!FileManager.default.fileExists(atPath: legacy.url.path))
        #expect(storedFiles().contains("\(id).json"))
        #expect(store.delete(id))
        #expect(RideTrackStore(directory: directory, defaults: defaults).route(id) == nil)
    }

    @Test func deletionIsDurableEvenWhenNothingCanBeWritten() async throws {
        let id = RideID()
        let store = RideTrackStore(directory: directory, defaults: defaults)
        store.setEnabled(true)
        store.begin(id, startedAt: start)
        store.finish(id, now: start)
        await store.settle()
        let io = RecordIO(write: { _, _ in throw CocoaError(.fileWriteNoPermission) },
                          excludeFromBackup: RecordIO.real.excludeFromBackup)
        let failing = RideTrackStore(directory: directory, defaults: defaults, io: io)
        #expect(failing.delete(id))
        #expect(failing.tracks.isEmpty)
        let reloaded = RideTrackStore(directory: directory, defaults: defaults)
        #expect(reloaded.route(id) == nil && reloaded.tracks.isEmpty, "a stale index entry is dropped at launch")
    }

    @Test func exclusionFailureDuringSaveDoesNotReplacePriorFile() throws {
        let state = TrackIOState()
        let io = RecordIO(write: { data, url in
            state.recordWrite()
            try RecordIO.real.write(data, url)
        }, excludeFromBackup: { url in
            if state.shouldFail { throw CocoaError(.fileWriteNoPermission) }
            try RecordIO.real.excludeFromBackup(url)
        })
        let id = RideID()
        let store = RideTrackStore(directory: directory, defaults: defaults, io: io)
        store.setEnabled(true)
        store.begin(id, startedAt: start)
        let writesBeforeFailure = state.writes
        #expect(writesBeforeFailure > 0)
        state.failExclusion()
        store.add(LocationSample(coordinate: point, horizontalAccuracy: 1, timestamp: start), now: start)
        store.flush()
        #expect(state.writes == writesBeforeFailure)
        #expect(store.problem != nil)
        let reloaded = RideTrackStore(directory: directory, defaults: defaults)
        #expect(try #require(reloaded.route(id)).pointCount == 0)
    }

    private func storedFiles() -> [String] {
        (try? FileManager.default.contentsOfDirectory(
            atPath: directory.appendingPathComponent("PrivateRideTracks").path)) ?? []
    }

    private func sample(_ seconds: TimeInterval) -> LocationSample {
        LocationSample(coordinate: point, horizontalAccuracy: 5, timestamp: start.addingTimeInterval(seconds))
    }

    @Test func aFullLengthTrackSavesAndTheNextPointMarksItIncomplete() async throws {
        let store = RideTrackStore(directory: directory, defaults: defaults)
        let id = RideID()
        store.setEnabled(true)
        store.begin(id, startedAt: start)
        for second in 0..<RideTrackStore.maxPoints { store.add(sample(Double(second)), now: start) }
        store.flush()
        #expect(store.problem == nil, "the documented point cap fits in the track's file")
        store.add(sample(Double(RideTrackStore.maxPoints)), now: start)
        store.finish(id, now: start.addingTimeInterval(Double(RideTrackStore.maxPoints)))
        await store.settle()
        let saved = try #require(RideTrackStore(directory: directory, defaults: defaults).route(id))
        #expect(saved.pointCount == RideTrackStore.maxPoints && !saved.complete)
    }

    @Test func anEndingThatCouldNotBeSavedIsFinishedByTheNextRide() async throws {
        let state = TrackIOState()
        let io = RecordIO(write: { data, url in
            if state.shouldFail { throw CocoaError(.fileWriteOutOfSpace) }
            try RecordIO.real.write(data, url)
        }, excludeFromBackup: RecordIO.real.excludeFromBackup)
        let store = RideTrackStore(directory: directory, defaults: defaults, io: io)
        let id = RideID()
        store.setEnabled(true)
        store.begin(id, startedAt: start)
        for second in 0..<3 { store.add(sample(Double(second)), now: start) }
        store.flush()
        state.failExclusion()
        store.finish(id, now: start.addingTimeInterval(60))
        await store.settle()
        #expect(store.problem != nil && store.tracks.first?.endedAt == nil && store.route(id)?.endedAt == nil)
        state.recover()
        store.begin(RideID(), startedAt: start.addingTimeInterval(100))
        await store.settle()
        let closed = try #require(RideTrackStore(directory: directory, defaults: defaults).route(id))
        #expect(closed.endedAt == start.addingTimeInterval(2) && !closed.complete)
        #expect(store.route(id) == closed, "also in what is shown without reading the file again")
    }

    @Test func theLastPointThatFitsIsSavedAtOnce() async throws {
        let store = RideTrackStore(directory: directory, defaults: defaults)
        let id = RideID()
        store.setEnabled(true)
        store.begin(id, startedAt: start)
        for second in 0..<RideTrackStore.maxPoints { store.add(sample(Double(second)), now: start) }
        await store.settle()
        #expect(RideTrackStore(directory: directory, defaults: defaults).route(id)?.pointCount == RideTrackStore.maxPoints)
        store.add(sample(Double(RideTrackStore.maxPoints)), now: start)
        store.flush()
        #expect(store.problem?.contains("limit") == true, "the reason isn't replaced by a vaguer one")
    }

    @Test func aRideCutOffDoesNotAddToTheMostThatIsKept() async throws {
        let store = RideTrackStore(directory: directory, defaults: defaults)
        store.setEnabled(true)
        for ride in 0..<RideTrackStore.maxTracks {
            let began = start.addingTimeInterval(Double(ride) * 60), id = RideID()
            store.begin(id, startedAt: began)
            store.finish(id, now: began.addingTimeInterval(30))
            await store.settle()
        }
        let interrupted = RideID()
        store.begin(interrupted, startedAt: start.addingTimeInterval(100_000))
        let reopened = RideTrackStore(directory: directory, defaults: defaults)
        #expect(reopened.tracks.count == RideTrackStore.maxTracks + 1, "it may still be resumed")
        reopened.closeAbandonedDrafts()
        await reopened.settle()
        #expect(reopened.tracks.count == RideTrackStore.maxTracks && reopened.tracks.first?.id == interrupted)
    }

    private func completedTracksBeyondTheLimit() throws -> [RideID] {
        let folder = directory.appendingPathComponent("PrivateRideTracks", isDirectory: true)
        return try (0...RideTrackStore.maxTracks).map { number in
            let id = RideID(), began = start.addingTimeInterval(Double(number) * 60)
            let track = RideTrack(id: id, startedAt: began, consentEpoch: "test", endedAt: began.addingTimeInterval(30),
                                  complete: true, segments: [])
            try RecordFile<RideTrack>(directory: folder, name: "\(id).json", schemaVersion: 1, maxBytes: 32 * 1_024 * 1_024).save(track)
            return id
        }
    }

    /// A rebuilt index can contain more completed tracks than the retention limit.
    @Test func openingTracksMakesRoomForTheNewest() throws {
        let ids = try completedTracksBeyondTheLimit()
        let opened = RideTrackStore(directory: directory, defaults: defaults)
        #expect(opened.tracks.count == RideTrackStore.maxTracks)
        #expect(opened.route(ids[0]) == nil && opened.route(ids[ids.count - 1]) != nil)
    }

    /// An incomplete index must not be used to decide which track to delete.
    @Test func openingUnavailableTracksDoesNotDeleteUntilReopened() throws {
        let ids = try completedTracksBeyondTheLimit()
        let folder = directory.appendingPathComponent("PrivateRideTracks", isDirectory: true)
        let locked = folder.appendingPathComponent("\(ids[ids.count - 1]).json")
        try FileManager.default.setAttributes([.posixPermissions: 0o000], ofItemAtPath: locked.path)
        defer { try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: locked.path) }
        let opened = RideTrackStore(directory: directory, defaults: defaults)
        #expect(opened.isUnavailable)
        #expect(FileManager.default.fileExists(atPath: folder.appendingPathComponent("\(ids[0]).json").path))
        try FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: locked.path)
        opened.reopen()
        #expect(!opened.isUnavailable && opened.tracks.count == RideTrackStore.maxTracks)
        #expect(opened.route(ids[0]) == nil && opened.route(ids[ids.count - 1]) != nil)
    }

    @Test func finishingARideDeletesNothingWhileTheListIsIncomplete() async throws {
        let ids = try completedTracksBeyondTheLimit()
        let folder = directory.appendingPathComponent("PrivateRideTracks", isDirectory: true)
        let locked = folder.appendingPathComponent("\(ids[ids.count - 1]).json")
        try FileManager.default.setAttributes([.posixPermissions: 0o000], ofItemAtPath: locked.path)
        defer { try? FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: locked.path) }
        let opened = RideTrackStore(directory: directory, defaults: defaults)
        opened.setEnabled(true)
        let ride = RideID(), began = start.addingTimeInterval(1_000_000)
        opened.begin(ride, startedAt: began)
        opened.finish(ride, now: began.addingTimeInterval(120))
        await opened.settle()
        #expect(opened.isUnavailable)
        #expect(FileManager.default.fileExists(atPath: folder.appendingPathComponent("\(ids[0]).json").path))
    }

    @Test func fiveHoursOfOneSecondFixesFitInOneCheckpoint() throws {
        defer { try? FileManager.default.removeItem(at: directory) }
        let file = RecordFile<RideTrack>(directory: directory, name: "track.json", schemaVersion: 1, maxBytes: 32 * 1_024 * 1_024)
        let navigation = try #require(TrackNavigation.capture(unsupportedSnapshot(session: SessionID(), at: ManualClock().now, sequence: 1),
                                                            intent: .clear(.unsupportedManeuver), delivery: .linkDown, linkReady: false))
        for guided in [false, true] {
            let points = (1...18_000).map { second in
                RideTrackPoint(coordinate: north(Double(second) * 12.5), timestamp: start.addingTimeInterval(Double(second)),
                               horizontalAccuracy: 4.5, altitude: 900.25, verticalAccuracy: 3.5, speed: 12.5,
                               speedAccuracy: 0.25, course: 0, courseAccuracy: 2.5, navigation: guided ? navigation : nil)
            }
            let track = RideTrack(id: RideID(), startedAt: start, consentEpoch: UUID().uuidString, complete: false, segments: [points])
            try file.save(track)
            let bytes = try Data(contentsOf: file.url).count
            print("Five-hour checkpoint guided=\(guided): \(bytes) bytes")
            #expect(try file.load()?.pointCount == 18_000)
        }
    }

    @Test func theLongestRecordingCanBeReadBackAsARoute() throws {
        let long = 1.0 / 3
        let navigation = TrackNavigation(state: "active", sequence: 1_000, generation: 100, maneuver: "roundaboutCounterClockwise", stepMetres: 100_000,
                                         roundaboutExit: 12, roundaboutDirection: "sharpRight", roundaboutAngleDegrees: 300 + long, roundaboutPhase: "entry",
                                         remainingMetres: 1_000_000, remainingSeconds: 100_000, dashboardIntent: "guidance", dashboardIcon: 100,
                                         dashboardExit: 12, delivery: "clearHandedOffWithoutResponse", linkReady: false)
        let one = RideTrackPoint(coordinate: Coordinate(latitude: -12 - long, longitude: -177 - long)!, timestamp: start, horizontalAccuracy: 40 + long,
                                 altitude: 5_000 + long, verticalAccuracy: 20 + long, speed: 40 + long, speedAccuracy: 1 + long, course: 300 + long,
                                 courseAccuracy: 100 + long, navigation: navigation)
        func size(_ points: Int) -> Int {
            RideTrack(id: RideID(), startedAt: start, consentEpoch: "x", complete: true, segments: [Array(repeating: one, count: points)]).gpx.utf8.count
        }
        #expect(size(1) + (size(2) - size(1)) * RideTrackStore.maxPoints < GPXFile.maxBytes)
    }

    @Test func theOldestRecapMakesRoomForANewRide() async throws {
        let store = RideTrackStore(directory: directory, defaults: defaults)
        store.setEnabled(true)
        var ids: [RideID] = []
        for ride in 0...RideTrackStore.maxTracks {
            let id = RideID()
            ids.append(id)
            let began = start.addingTimeInterval(Double(ride) * 60)
            store.begin(id, startedAt: began)
            store.add(LocationSample(coordinate: point, horizontalAccuracy: 5, timestamp: began), now: began)
            store.finish(id, now: began.addingTimeInterval(30))
            await store.settle()
        }
        #expect(store.problem == nil)
        let short = RideID()
        store.begin(short, startedAt: start.addingTimeInterval(10_000))
        #expect(store.delete(short) && store.tracks.count == RideTrackStore.maxTracks, "a ride that isn't kept costs no other")
        let reloaded = RideTrackStore(directory: directory, defaults: defaults)
        #expect(reloaded.tracks.count == RideTrackStore.maxTracks)
        #expect(reloaded.route(ids[0]) == nil, "the oldest recap was removed")
        #expect(reloaded.route(ids[1])?.pointCount == 1 && reloaded.tracks.first?.id == ids.last)
    }

    @Test func aGapIsReportedOnlyWhileItsRideIsRecording() throws {
        let store = RideTrackStore(directory: directory, defaults: defaults)
        let id = RideID()
        store.setEnabled(true)
        store.begin(id, startedAt: start)
        store.add(sample(0), now: start)
        store.add(sample(60), now: start)
        #expect(store.problem != nil)
        store.finish(id, now: start.addingTimeInterval(61))
        #expect(store.problem == nil, "a finished ride leaves no banner behind")
        #expect(store.tracks.first?.complete == false && store.tracks.first?.segmentCount == 2)
    }

    @Test func aDraftThatCanNoLongerContinueIsClosedAtItsLastPoint() async throws {
        let id = RideID()
        let first = RideTrackStore(directory: directory, defaults: defaults)
        first.setEnabled(true)
        first.begin(id, startedAt: start)
        first.add(sample(3), now: start)
        first.flush()
        let relaunched = RideTrackStore(directory: directory, defaults: defaults)
        #expect(relaunched.tracks.first?.endedAt == nil)
        relaunched.closeAbandonedDrafts()
        await relaunched.settle()
        let closed = try #require(RideTrackStore(directory: directory, defaults: defaults).route(id))
        #expect(closed.endedAt == start.addingTimeInterval(3) && !closed.complete)
        relaunched.resume(id, at: start.addingTimeInterval(10))
        relaunched.add(sample(11), now: start)
        #expect(relaunched.route(id)?.pointCount == 1, "a closed draft is never continued")
    }

    @Test func aDamagedIndexIsRebuiltFromTheTrackFiles() async throws {
        let id = RideID()
        let store = RideTrackStore(directory: directory, defaults: defaults)
        store.setEnabled(true)
        store.begin(id, startedAt: start)
        store.add(sample(0), now: start)
        store.finish(id, now: start.addingTimeInterval(1))
        await store.settle()
        let index = directory.appendingPathComponent("PrivateRideTracks/index.json")
        try Data("not json".utf8).write(to: index)
        let damaged = RideTrackStore(directory: directory, defaults: defaults)
        #expect(damaged.tracks.map(\.id) == [id] && damaged.tracks.first?.pointCount == 1 && damaged.problem == nil)
        try FileManager.default.removeItem(at: index)
        #expect(RideTrackStore(directory: directory, defaults: defaults).tracks.map(\.id) == [id])
    }

    @Test func anUnreadableTrackIsReportedKeptAndDiscardedOnlyByDeleteAll() throws {
        let folder = directory.appendingPathComponent("PrivateRideTracks")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let file = folder.appendingPathComponent("\(RideID()).json")
        try Data(#"{"schemaVersion":99,"payload":{}}"#.utf8).write(to: file)
        let store = RideTrackStore(directory: directory, defaults: defaults)
        #expect(store.tracks.isEmpty && store.problem != nil)
        #expect(FileManager.default.fileExists(atPath: file.path))
        store.setEnabled(true)
        let id = RideID()
        store.begin(id, startedAt: start)
        for second in 0..<3 { store.add(sample(Double(second)), now: start) }
        store.finish(id, now: start.addingTimeInterval(3))
        #expect(store.delete(id) && store.problem != nil, "or nothing would offer to delete it")
        #expect(store.deleteAll())
        #expect(store.problem == nil && !FileManager.default.fileExists(atPath: file.path))
    }

    @Test func exportedGPXIsWellFormedAndKeepsSegments() throws {
        let store = RideTrackStore(directory: directory, defaults: defaults)
        let id = RideID()
        store.setEnabled(true)
        store.begin(id, startedAt: start)
        store.add(sample(0), now: start)
        store.add(sample(1), now: start)
        store.add(sample(60), now: start)
        store.finish(id, now: start.addingTimeInterval(61))
        let gpx = try #require(store.exportGPX(id))
        let counter = GPXElementCounter()
        let parser = XMLParser(data: Data(gpx.utf8))
        parser.shouldProcessNamespaces = true
        parser.delegate = counter
        #expect(parser.parse(), "\(String(describing: parser.parserError))")
        #expect(counter.counts["trkseg"] == 2 && counter.counts["trkpt"] == 3 && counter.counts["time"] == 3)
        #expect(counter.counts["horizontalAccuracy"] == 3)
    }

    @Test func exportedGPXNormalizesNegativeZero() throws {
        let points = try [-0.0, 0.0, -12.5].map { value in
            let coordinate = try #require(Coordinate(latitude: value, longitude: value))
            return RideTrackPoint(coordinate: coordinate, timestamp: start, horizontalAccuracy: value, altitude: value)
        }
        let track = RideTrack(id: RideID(), startedAt: start, consentEpoch: "e", endedAt: start,
                              complete: true, segments: [points])
        let exported = try parsedTrack(track.gpx)
        let exportedPoints = exported.elements(at: "trkseg/trkpt")
        #expect(exportedPoints.map { $0.attributes["lat"] } == ["0.0", "0.0", "-12.5"])
        #expect(exportedPoints.map { $0.attributes["lon"] } == ["0.0", "0.0", "-12.5"])
        #expect(exported.values(at: "trkseg/trkpt/ele") == ["0.0", "0.0", "-12.5"])
        #expect(exported.values(at: "trkseg/trkpt/extensions/horizontalAccuracy") == ["0.0", "0.0"])
    }

    @Test func speedSummaryIsMissingWhenNoSpeedWasRecorded() {
        let empty = speedTrack([]).speedSummary
        #expect(empty.averageKmh == nil && empty.maximumKmh == nil)
        let unmeasured = speedTrack([[nil]]).speedSummary
        #expect(unmeasured.averageKmh == nil && unmeasured.maximumKmh == nil)
    }

    @Test func speedSummaryReportsZeroForRecordedStops() {
        let summary = speedTrack([[0, nil, 0]]).speedSummary
        #expect(summary.averageKmh == 0 && summary.maximumKmh == 0)
    }

    @Test func speedSummaryIgnoresInvalidSamplesButIncludesStopsInTheMean() throws {
        let track = speedTrack([[nil, .nan, .infinity, -.infinity, -1, 5, 0, 10]])
        #expect(track.speedSummary.averageKmh == 18)
        #expect(track.speedSummary.maximumKmh == 36)

        let summary = try trackSummary(parsedTrack(track.gpx))
        expectNumbers(["averageSpeedMetresPerSecond": 5, "maxSpeedMetresPerSecond": 10], in: summary)
    }

    @Test func speedSummaryWeightsSamplesEquallyAcrossSegments() {
        let summary = speedTrack([[10, 20, 0], [], [30]]).speedSummary
        #expect(summary.averageKmh == 54)
        #expect(summary.maximumKmh == 108)
    }

    @Test func richGPXExportsSensorValuesAndSummarizesWithinSegmentsAfterReload() async throws {
        let store = RideTrackStore(directory: directory, defaults: defaults)
        let id = RideID()
        store.setEnabled(true)
        store.begin(id, startedAt: start)
        let fixes = [
            LocationSample(coordinate: point, horizontalAccuracy: 4.5, timestamp: start,
                           altitude: -12, verticalAccuracy: 3, speed: 4, speedAccuracy: 0.5,
                           course: 90.5, courseAccuracy: 2),
            LocationSample(coordinate: north(100), horizontalAccuracy: 5, timestamp: start.addingTimeInterval(2),
                           altitude: 8, verticalAccuracy: 3, speed: 8),
            LocationSample(coordinate: north(200), horizontalAccuracy: 5, timestamp: start.addingTimeInterval(4),
                           altitude: 2, verticalAccuracy: 3),
            LocationSample(coordinate: north(2_000), horizontalAccuracy: 5, timestamp: start.addingTimeInterval(20),
                           altitude: 300, verticalAccuracy: 3, speed: 12)
        ]
        for fix in fixes { try #require(store.add(fix, now: fix.timestamp)) }
        store.finish(id, now: start.addingTimeInterval(21))
        await store.settle()

        let reloaded = RideTrackStore(directory: directory, defaults: defaults)
        let track = try exportedTrack(reloaded, id: id)
        let segments = track.elements(at: "trkseg")
        #expect(segments.map { $0.elements(at: "trkpt").count } == [3, 1])
        let first = try #require(track.elements(at: "trkseg/trkpt").first)
        let elevation = try #require(first.elements(at: "ele").first)
        #expect(elevation.namespace == GPXElement.standardNamespace && Double(elevation.text) == -12)
        let extensions = try #require(first.elements(at: "extensions").first)
        #expect(extensions.children.allSatisfy { $0.namespace == GPXElement.telemetryNamespace })
        expectNumbers(["horizontalAccuracy": 4.5, "verticalAccuracyMetres": 3, "speedMetresPerSecond": 4,
                       "speedAccuracyMetresPerSecond": 0.5, "courseDegrees": 90.5, "courseAccuracyDegrees": 2],
                      in: extensions)
        let speeds = track.values(at: "trkseg/trkpt/extensions/speedMetresPerSecond")
        #expect(speeds.map { Double($0) } == [4, 8, 12])

        let summary = try trackSummary(track)
        expectNumbers(["pointCount": 4, "segmentCount": 2, "elapsedSeconds": 20, "recordedSeconds": 4,
                       "averageSpeedMetresPerSecond": 8, "maxSpeedMetresPerSecond": 12,
                       "minElevationMetres": -12, "maxElevationMetres": 300,
                       "elevationGainMetres": 20, "elevationLossMetres": 6], in: summary)
        let distance = try #require(summary.values(at: "distanceMetres").first.flatMap { Double($0) })
        let withinSegments = point.distance(to: north(100)) + north(100).distance(to: north(200))
        #expect(abs(distance - withinSegments) < 0.001)
    }

    @Test func unsupportedDashboardClearIsCapturedOnlyForTheMatchingFixAndSurvivesReload() async throws {
        let spy = SpyProvider()
        let timers = ManualRideTimers(clock: ManualClock(wallNow: start))
        let model = AppModel(configuration: AppConfiguration(navigationProvider: .apple, googleAPIKey: nil,
                                                             liveNavigationAuthorized: false, provenStatusProfile: nil),
                             defaults: defaults, provider: spy, dependencies: .virtual(timers, storage: directory))
        model.locationAuthorization = { .authorizedWhenInUse }
        model.tracks.setEnabled(true)
        model.propose(point)
        model.confirmDestination(label: "", saveAsFavourite: false)
        spy.pendingRoute?(.success(spy.options))
        model.startNavigation()
        let session = try #require(spy.requests.first?.session)
        let id = try #require(model.ride?.id)
        let sendFix = try #require(spy.onFix)
        let sendSnapshot = try #require(spy.onSnapshot)

        for index in 0..<3 {
            timers.advance(by: .seconds(1))
            let measured = timers.clock.now
            let fix = sample(Double(index + 1))
            let admitted = AdmittedFix(sample: fix, measuredAt: measured, expiresAt: measured + .seconds(5))
            spy.lastFix = admitted
            sendFix(admitted)
            var snapshot = unsupportedSnapshot(session: session, at: measured, sequence: 7 + index)
            if index == 1 { snapshot.measurementAt = measured + .milliseconds(-250) }
            if index == 2 {
                timers.advance(by: .milliseconds(250))
                snapshot.observedAt = timers.clock.now
            }
            sendSnapshot(snapshot)
            #expect(model.intent == .clear(.unsupportedManeuver))
        }
        timers.advance(by: .seconds(60))
        model.stopNavigation()
        await model.tracks.settle()

        let reloaded = RideTrackStore(directory: directory, defaults: defaults)
        let recorded = try #require(reloaded.route(id)).segments.flatMap { $0 }
        #expect(recorded.map(\.timestamp) == [sample(1).timestamp, sample(2).timestamp, sample(3).timestamp])
        #expect(recorded.map { $0.navigation?.sequence } == [7, nil, nil])
        let track = try exportedTrack(reloaded, id: id)
        let points = track.elements(at: "trkseg/trkpt")
        #expect(gpxTimes(points) == recorded.map { Optional($0.timestamp) })
        #expect(points.map { $0.elements(at: "extensions/navigation").count } == [1, 0, 0])
        let navigation = try #require(points.first?.elements(at: "extensions/navigation").first)
        #expect(navigation.namespace == GPXElement.telemetryNamespace)
        #expect(navigation.children.allSatisfy { $0.namespace == GPXElement.telemetryNamespace })
        #expect(navigation.values(at: "state") == ["active"])
        #expect(navigation.values(at: "maneuver") == ["unsupported"])
        #expect(navigation.values(at: "dashboardIntent") == ["clear"])
        #expect(navigation.values(at: "clearReason") == ["unsupportedManeuver"])
        #expect(navigation.values(at: "delivery") == ["linkDown"])
        #expect(navigation.values(at: "linkReady") == ["false"])
        #expect(navigation.elements(at: "dashboardIcon").isEmpty && navigation.elements(at: "dashboardExit").isEmpty)
        expectNumbers(["generation": 0, "sequence": 7, "stepMetres": 123,
                       "remainingMetres": 4_200, "remainingSeconds": 600], in: navigation)
    }

    @Test func legacySchemaOneTrackExportsWithoutInventingTelemetry() throws {
        let id = RideID()
        let timestamp = start.timeIntervalSinceReferenceDate
        let folder = directory.appendingPathComponent("PrivateRideTracks")
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let legacyJSON = """
        {"schemaVersion":1,"payload":{"id":{"raw":"\(id)"},"startedAt":\(timestamp),"consentEpoch":"legacy",
        "endedAt":\(timestamp),"complete":true,"segments":[[{"coordinate":{"latitude":12.97,"longitude":77.59},
        "timestamp":\(timestamp),"horizontalAccuracy":4.5}]]}}
        """
        try Data(legacyJSON.utf8).write(to: folder.appendingPathComponent("\(id).json"))

        let store = RideTrackStore(directory: directory, defaults: defaults)
        let saved = try #require(store.route(id))
        #expect(store.problem == nil && saved.complete && saved.pointCount == 1)
        #expect(saved.segments.first?.first == RideTrackPoint(coordinate: point, timestamp: start, horizontalAccuracy: 4.5))
        let track = try exportedTrack(store, id: id)
        let points = track.elements(at: "trkseg/trkpt")
        try #require(points.count == 1)
        #expect(gpxTimes(points) == [start])
        #expect(points[0].elements(at: "ele").isEmpty)
        let extensions = try #require(points[0].elements(at: "extensions").first)
        #expect(extensions.children.map(\.name) == ["horizontalAccuracy"])
        expectNumbers(["horizontalAccuracy": 4.5], in: extensions)
        let summary = try trackSummary(track)
        #expect(Set(summary.children.map(\.name)) == ["pointCount", "segmentCount", "elapsedSeconds",
                                                     "recordedSeconds", "distanceMetres"])
        expectNumbers(["pointCount": 1, "segmentCount": 1, "elapsedSeconds": 0,
                       "recordedSeconds": 0, "distanceMetres": 0], in: summary)
    }

    @Test func richGPXOmitsAllSensorDataWhenPrivacyTrimHidesEveryPoint() throws {
        let store = RideTrackStore(directory: directory, defaults: defaults)
        let id = RideID()
        store.setEnabled(true)
        store.begin(id, startedAt: start)
        let end = start.addingTimeInterval(2)
        let first = LocationSample(coordinate: point, horizontalAccuracy: 5, timestamp: start,
                                   altitude: 50, verticalAccuracy: 3, speed: 4)
        let second = LocationSample(coordinate: north(200), horizontalAccuracy: 5, timestamp: end,
                                    altitude: 70, verticalAccuracy: 3, speed: 8)
        try #require(store.add(first, now: start))
        try #require(store.add(second, now: end))
        store.finish(id, now: end)

        let full = try trackSummary(exportedTrack(store, id: id))
        expectNumbers(["pointCount": 2, "maxSpeedMetresPerSecond": 8, "maxElevationMetres": 70], in: full)
        let hidden = try exportedTrack(store, id: id, hidingEnds: true)
        #expect(hidden.elements(at: "trkseg").isEmpty)
        let summary = try trackSummary(hidden)
        #expect(Set(summary.children.map(\.name)) == ["pointCount", "segmentCount", "elapsedSeconds",
                                                     "recordedSeconds", "distanceMetres"])
        expectNumbers(["pointCount": 0, "segmentCount": 0, "elapsedSeconds": 0,
                       "recordedSeconds": 0, "distanceMetres": 0], in: summary)
    }

    @Test func richGPXPrivacyTrimRedactsProgressAndSummarizesOnlyVisiblePoints() throws {
        let store = RideTrackStore(directory: directory, defaults: defaults)
        let id = plain
        store.setEnabled(true)
        store.begin(id, startedAt: start)
        let session = SessionID()
        let fixes: [(north: Double, altitude: Double, speed: Double)] = [
            (0, -800, 44), (800, 10, 4), (1_000, 16, 6), (200, 900, 55), (1_600, 14, 8), (2_400, 400, 66)
        ]
        for (index, fix) in fixes.enumerated() {
            let timestamp = start.addingTimeInterval(Double(index))
            let location = LocationSample(coordinate: north(fix.north), horizontalAccuracy: 5, timestamp: timestamp,
                                          altitude: fix.altitude, verticalAccuracy: 3, speed: fix.speed)
            try #require(store.add(location, now: timestamp))
            let snapshot = unsupportedSnapshot(session: session, at: MonotonicInstant(offset: .seconds(index)),
                                               sequence: index)
            let navigation = try #require(TrackNavigation.capture(snapshot, intent: .clear(.unsupportedManeuver),
                                                                  delivery: .linkDown, linkReady: false))
            store.attachNavigation(navigation, timestamp: timestamp)
        }
        store.finish(id, now: start.addingTimeInterval(10))
        let full = try exportedTrack(store, id: id)
        let fullSummary = try trackSummary(full)
        expectNumbers(["pointCount": 6, "maxSpeedMetresPerSecond": 66,
                       "minElevationMetres": -800, "maxElevationMetres": 900], in: fullSummary)
        let fullNavigation = full.elements(at: "trkseg/trkpt/extensions/navigation")
        #expect(fullNavigation.count == 6)
        let visibleBeforeTrim = try #require(fullNavigation.dropFirst().first)
        let redacted = ["sequence": 1.0, "stepMetres": 123, "remainingMetres": 4_200, "remainingSeconds": 600]
        expectNumbers(redacted, in: visibleBeforeTrim)

        let shared = try exportedTrack(store, id: id, hidingEnds: true)
        #expect(shared.elements(at: "trkseg").map { $0.elements(at: "trkpt").count } == [2, 1])
        let points = shared.elements(at: "trkseg/trkpt")
        #expect(gpxTimes(points) == [sample(1).timestamp, sample(2).timestamp, sample(4).timestamp])
        #expect(points.map { $0.attributes["lat"].flatMap { Double($0) } } == [800, 1_000, 1_600].map { north($0).latitude })
        #expect(shared.values(at: "trkseg/trkpt/ele").map { Double($0) } == [10, 16, 14])
        #expect(shared.values(at: "trkseg/trkpt/extensions/speedMetresPerSecond").map { Double($0) } == [4, 6, 8])
        #expect(points.map { $0.elements(at: "extensions/navigation").count } == [1, 1, 1])
        for navigation in shared.elements(at: "trkseg/trkpt/extensions/navigation") {
            #expect(redacted.keys.allSatisfy { navigation.elements(at: $0).isEmpty })
            #expect(navigation.values(at: "maneuver") == ["unsupported"])
            #expect(navigation.values(at: "clearReason") == ["unsupportedManeuver"])
        }
        let summary = try trackSummary(shared)
        expectNumbers(["pointCount": 3, "segmentCount": 2, "elapsedSeconds": 3, "recordedSeconds": 1,
                       "averageSpeedMetresPerSecond": 6, "maxSpeedMetresPerSecond": 8,
                       "minElevationMetres": 10, "maxElevationMetres": 16,
                       "elevationGainMetres": 6, "elevationLossMetres": 0], in: summary)
        let distance = try #require(summary.values(at: "distanceMetres").first.flatMap { Double($0) })
        #expect(abs(distance - north(800).distance(to: north(1_000))) < 0.001)
        let stillFull = try exportedTrack(store, id: id)
        #expect(stillFull.values(at: "trkseg/trkpt/extensions/navigation/sequence") == ["0", "1", "2", "3", "4", "5"])
    }

    @Test func sharingCanLeaveOutEverythingNearTheStartAndEnd() throws {
        // 3 km north in 100 m steps, with a detour back past the start in the middle.
        func north(_ metres: Double) -> RideTrackPoint {
            RideTrackPoint(coordinate: Coordinate(latitude: 12.97 + metres / 110_574, longitude: 77.59)!,
                           timestamp: start.addingTimeInterval(metres), horizontalAccuracy: 5)
        }
        let out = stride(from: 0.0, through: 1_500, by: 100).map(north)
        let back = [north(300), north(900)]
        let onward = stride(from: 1_600.0, through: 3_000, by: 100).map(north)
        let track = RideTrack(id: plain, startedAt: start, consentEpoch: "e", endedAt: start, complete: true,
                              segments: [out + back + onward])
        let shared = track.hidingEnds()
        let home = track.segments[0][0].coordinate, destination = track.segments[0].last!.coordinate
        #expect(shared.segments.flatMap { $0 }.allSatisfy {
            $0.coordinate.distance(to: home) > 500 && $0.coordinate.distance(to: destination) > 500
        })
        #expect(shared.segments.map(\.count) == [10, 10], "the pass back near the start is removed and leaves a gap")
        #expect(shared.pointCount < track.pointCount && track.pointCount == 33, "the stored track is untouched")
        #expect(!shared.gpx.contains("lat=\"12.97\""), "the starting point is not in the file")
        #expect(shared.gpx.components(separatedBy: "<trkseg>").count == 3)

        let short = RideTrack(id: RideID(), startedAt: start, consentEpoch: "e", endedAt: start, complete: true,
                              segments: [[north(0), north(200), north(400)]])
        #expect(short.hidingEnds().pointCount == 0, "a ride that never left the area shares nothing")
    }

    @Test func privacyTrimUsesAccurateAnchorsAndOmitsAmbiguousEndpoints() throws {
        func north(_ metres: Double, accuracy: Double = 5) -> RideTrackPoint {
            RideTrackPoint(coordinate: Coordinate(latitude: 12.97 + metres / 110_574, longitude: 77.59)!,
                           timestamp: start.addingTimeInterval(metres), horizontalAccuracy: accuracy)
        }
        let first = north(0), last = north(4_000)
        let before = north(-900, accuracy: 1_000), after = north(4_900, accuracy: 1_000)
        let accurate = stride(from: 0.0, through: 4_000, by: 100).map { north($0) }
        let track = RideTrack(id: RideID(), startedAt: start, consentEpoch: "synthetic", endedAt: start,
                              complete: true, segments: [[before], accurate, [after]])
        let visible = track.hidingEnds().segments.flatMap { $0 }
        #expect(!visible.isEmpty && !visible.contains(before) && !visible.contains(after))
        #expect(visible.allSatisfy { point in
            point.coordinate.distance(to: first.coordinate) > 500 && point.coordinate.distance(to: last.coordinate) > 500
        })
        var untrusted = track
        untrusted.segments = [[before, after]]
        #expect(untrusted.hidingEnds().pointCount == 0)
        // Somewhere within 400 m of 850 m from the start, so perhaps too near to it.
        var vague = track
        vague.segments = [accurate.prefix(20) + [north(850, accuracy: 400), north(2_000, accuracy: 400)] + accurate.dropFirst(20)]
        #expect(vague.hidingEnds().segments.flatMap { $0 }.filter { $0.horizontalAccuracy == 400 } == [north(2_000, accuracy: 400)])
    }

    /// Readings wander by a metre or two each second.
    @Test func standingStillIsNoClimb() throws {
        func reading(_ second: Int, height: Int, accuracy: Double = 4) -> RideTrackPoint {
            RideTrackPoint(coordinate: point, timestamp: start.addingTimeInterval(TimeInterval(second)), horizontalAccuracy: 5,
                           altitude: Double(height), verticalAccuracy: accuracy)
        }
        var points: [RideTrackPoint] = (0..<600).map { reading($0, height: 900 + $0 % 3) }
        points[300] = reading(300, height: 1_300, accuracy: 80)
        let climbing: [RideTrackPoint] = (0..<100).map { reading(1_000 + $0, height: 900 + $0) }
        func summary(_ segments: [[RideTrackPoint]]) throws -> GPXElement {
            try trackSummary(parsedTrack(RideTrack(id: RideID(), startedAt: start, consentEpoch: "e", endedAt: start, complete: true, segments: segments).gpx))
        }
        expectNumbers(["elevationGainMetres": 0, "elevationLossMetres": 0, "maxElevationMetres": 902], in: try summary([points]))
        expectNumbers(["elevationGainMetres": 95, "elevationLossMetres": 0], in: try summary([points, climbing]))
    }

    @Test func theGPXDocumentExportsThePreviewSnapshotWhileTheRecordingChanges() throws {
        let store = RideTrackStore(directory: directory, defaults: defaults)
        let id = plain
        store.setEnabled(true)
        store.begin(id, startedAt: start)
        func add(_ north: Double, at elapsed: TimeInterval) {
            let time = start.addingTimeInterval(elapsed)
            store.add(LocationSample(coordinate: Coordinate(latitude: 12.97 + north / 110_574, longitude: 77.59)!,
                                     horizontalAccuracy: 5, timestamp: time), now: time)
        }
        add(0, at: 0)
        add(1_000, at: 1)
        add(2_000, at: 2)
        let preview = try #require(store.route(id)).hidingEnds()
        #expect(preview.pointCount == 1)
        add(3_000, at: 3)
        let latest = try #require(store.route(id)).hidingEnds()
        #expect(latest.pointCount == 2)
        let document = RideRecapGPXDocument(track: preview)
        #expect(document.data == Data(preview.gpx.utf8) && document.data != Data(latest.gpx.utf8))
    }

    /// The drawing can be smaller without changing the recorded distance or point count.
    @Test func recapDrawingKeepsTheShapeAndBoundsItsWork() throws {
        let coordinates = (0...5_000).map { index in
            Coordinate(latitude: point.latitude + Double(index) / 1_000_000,
                       longitude: point.longitude + (index == 2_500 ? 0.002 : 0))!
        }
        let points = coordinates.map { RideTrackPoint(coordinate: $0, timestamp: start, horizontalAccuracy: 5) }
        let singles = (0..<70).map { _ in [RideTrackPoint(coordinate: point, timestamp: start, horizontalAccuracy: 5)] }
        let track = RideTrack(id: RideID(), startedAt: start, consentEpoch: "e", endedAt: start, complete: true,
                              segments: [points] + singles)
        let geometry = RideRecapGeometry(track: track), drawn = try #require(geometry.drawingSegments.first)
        let distance = zip(coordinates, coordinates.dropFirst()).reduce(0.0) { $0 + $1.0.distance(to: $1.1) }
        #expect(geometry.segments.first?.count == points.count)
        #expect(drawn.count <= 2_000)
        #expect(drawn.first?.latitude == coordinates.first?.latitude && drawn.last?.latitude == coordinates.last?.latitude)
        #expect(drawn.contains { $0.latitude == coordinates[2_500].latitude && $0.longitude == coordinates[2_500].longitude })
        #expect(geometry.isolatedPoints.count + 1 <= 50, "the final singleton also has an endpoint marker")
        #expect(abs((geometry.distance ?? 0) - distance) < 0.001)
    }

    /// A long line crossing the date line must not be simplified as a trip around the world.
    @Test func recapDrawingKeepsBendsAcrossTheDateLine() throws {
        let coordinates = (0...3_000).map { index in
            Coordinate(latitude: -16.8 + (index == 1_500 ? 0.005 : 0),
                       longitude: (179.99 + Double(index) / 100_000).remainder(dividingBy: 360))!
        }
        let points = coordinates.map { RideTrackPoint(coordinate: $0, timestamp: start, horizontalAccuracy: 5) }
        let track = RideTrack(id: RideID(), startedAt: start, consentEpoch: "e", endedAt: start, complete: true, segments: [points])
        let geometry = RideRecapGeometry(track: track), drawn = try #require(geometry.drawingSegments.first)
        #expect(drawn.count <= 2_000)
        #expect(drawn.contains { $0.latitude == coordinates[1_500].latitude && $0.longitude == coordinates[1_500].longitude })
        #expect(try #require(geometry.region).span.longitudeDelta < 0.1)
    }

    @Test func recapGeometryMeasuresWithinSegmentsAndFitsEveryPoint() throws {
        let north = try #require(Coordinate(latitude: 12.98, longitude: 77.59))
        let east = try #require(Coordinate(latitude: 12.98, longitude: 77.61))
        func points(_ coordinates: [Coordinate]) -> [RideTrackPoint] {
            coordinates.map { RideTrackPoint(coordinate: $0, timestamp: start, horizontalAccuracy: 5) }
        }
        let track = RideTrack(id: RideID(), startedAt: start, consentEpoch: "e", endedAt: start, complete: false,
                              segments: [points([point, north]), [], points([east])])
        let geometry = RideRecapGeometry(track: track)
        #expect(geometry.segments.map(\.count) == [2, 1])
        let distance = try #require(geometry.distance)
        #expect(abs(distance - point.distance(to: north)) < 0.001, "the gap to the last segment is not counted")
        let region = try #require(geometry.region)
        #expect(abs(region.center.latitude - 12.975) < 1e-9 && abs(region.center.longitude - 77.60) < 1e-9)
        #expect(region.span.latitudeDelta >= 0.01 && region.span.longitudeDelta >= 0.02)
        let single = RideRecapGeometry(track: RideTrack(id: RideID(), startedAt: start, consentEpoch: "e", endedAt: nil,
                                                        complete: false, segments: [points([point])]))
        #expect(single.distance == nil && single.region?.span.latitudeDelta == 0.01)
        #expect(RideRecapGeometry(track: RideTrack(id: RideID(), startedAt: start, consentEpoch: "e", endedAt: nil,
                                                   complete: false, segments: [[]])).region == nil)
    }

    /// Fiji lies on it.
    @Test func aRideAcrossTheDateLineIsShownInOnePiece() throws {
        let places = [Coordinate(latitude: -16.8, longitude: 179.98)!, Coordinate(latitude: -16.8, longitude: 179.99)!,
                      Coordinate(latitude: -16.79, longitude: -179.99)!]
        let points = places.enumerated().map { second, place in
            RideTrackPoint(coordinate: place, timestamp: start.addingTimeInterval(Double(second)), horizontalAccuracy: 5)
        }
        let track = RideTrack(id: RideID(), startedAt: start, consentEpoch: "e", endedAt: start.addingTimeInterval(-60), complete: true, segments: [points])
        let region = try #require(RideRecapGeometry(track: track).region)
        #expect(region.span.longitudeDelta < 0.1 && abs(abs(region.center.longitude) - 179.995) < 1e-6)
        let card = RideCard(track, hidingEnds: false), across = try #require(card.shape.first).map(\.x)
        #expect(abs(across[1] - across[0] - 1.0 / 3) < 0.01 && abs(across[2] - across[0] - 1) < 0.01, "in proportion")
        #expect(card.time == "--", "the phone's clock was set back during it")
    }

    @Test func modelOnlyRecordsAfterLiveStart() throws {
        let spy = SpyProvider()
        let timers = ManualRideTimers(clock: ManualClock())
        let model = AppModel(configuration: AppConfiguration(navigationProvider: .apple, googleAPIKey: nil,
                                                            liveNavigationAuthorized: false, provenStatusProfile: nil),
                             defaults: defaults, provider: spy, dependencies: .virtual(timers))
        model.locationAuthorization = { .authorizedWhenInUse }
        model.tracks.setEnabled(true)
        model.propose(point)
        model.confirmDestination(label: "", saveAsFavourite: false)
        spy.pendingRoute?(.success(spy.options))
        let sample = LocationSample(coordinate: point, horizontalAccuracy: 5, timestamp: timers.clock.wallNow)
        let fix = AdmittedFix(sample: sample, measuredAt: timers.clock.now, expiresAt: timers.clock.now + .seconds(5))
        spy.onFix?(fix)
        #expect(model.tracks.tracks.isEmpty)
        model.startNavigation()
        spy.onFix?(fix)
        #expect(model.tracks.tracks.first?.pointCount == 1)
        timers.advance(by: .seconds(60))
        model.stopNavigation()
        spy.onFix?(fix)
        #expect(model.tracks.tracks.first?.pointCount == 1)
    }

    private func speedTrack(_ speedSegments: [[Double?]]) -> RideTrack {
        let segments = speedSegments.map { speeds in
            speeds.map { RideTrackPoint(coordinate: point, timestamp: start, horizontalAccuracy: 5, speed: $0) }
        }
        return RideTrack(id: RideID(), startedAt: start, consentEpoch: "e", endedAt: start,
                         complete: true, segments: segments)
    }

    /// Hides exactly 500 m at both ends.
    private let plain = RideID(UUID(uuidString: "00000000-0000-4000-8000-000000000000")!)

    private func north(_ metres: Double) -> Coordinate {
        Coordinate(latitude: point.latitude + metres / 110_574, longitude: point.longitude)!
    }

    private func unsupportedSnapshot(session: SessionID, at measured: MonotonicInstant, sequence: Int) -> NavigationSnapshot {
        NavigationSnapshot(session: session, generation: RouteGeneration(0), observedAt: measured, state: .active,
                           step: GuidanceStep(maneuver: .unsupported, distanceMetres: 123, sequence: sequence),
                           remainingMetres: 4_200, remainingSeconds: 600, measurementAt: measured)
    }

    private func exportedTrack(_ store: RideTrackStore, id: RideID, hidingEnds: Bool = false) throws -> GPXElement {
        let gpx = try #require(store.exportGPX(id, hidingEnds: hidingEnds))
        return try parsedTrack(gpx)
    }

    private func parsedTrack(_ gpx: String) throws -> GPXElement {
        let reader = GPXReader()
        let parser = XMLParser(data: Data(gpx.utf8))
        parser.shouldProcessNamespaces = true
        parser.delegate = reader
        let parsed = parser.parse()
        try #require(parsed, "\(String(describing: parser.parserError))")
        let root = try #require(reader.root)
        #expect(root.name == "gpx" && root.namespace == GPXElement.standardNamespace)
        #expect(root.attributes["version"] == "1.1")
        let tracks = root.elements(at: "trk")
        try #require(tracks.count == 1)
        return tracks[0]
    }

    private func trackSummary(_ track: GPXElement) throws -> GPXElement {
        let summaries = track.elements(at: "extensions/summary")
        try #require(summaries.count == 1)
        let summary = summaries[0]
        #expect(summary.namespace == GPXElement.telemetryNamespace)
        #expect(summary.children.allSatisfy { $0.namespace == GPXElement.telemetryNamespace })
        return summary
    }

    private func expectNumbers(_ expected: [String: Double], in element: GPXElement) {
        for (name, number) in expected {
            let values = element.values(at: name)
            #expect(values.count == 1 && values.first.flatMap { Double($0) } == number,
                    "\(name): expected \(number), got \(values)")
        }
    }

    private func gpxTimes(_ points: [GPXElement]) -> [Date?] {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return points.map { point in
            let times = point.values(at: "time")
            return times.count == 1 ? formatter.date(from: times[0]) : nil
        }
    }
}

private final class GPXElementCounter: NSObject, XMLParserDelegate {
    var counts: [String: Int] = [:]

    func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?,
                qualifiedName qName: String?, attributes attributeDict: [String: String] = [:]) {
        counts[elementName, default: 0] += 1
    }
}

private struct GPXElement {
    static let standardNamespace = "http://www.topografix.com/GPX/1/1"
    static let telemetryNamespace = "urn:clusternav:gpx:1"

    let name: String
    let namespace: String?
    let attributes: [String: String]
    var text = ""
    var children: [GPXElement] = []

    func elements(at path: String) -> [GPXElement] {
        path.split(separator: "/").reduce([self]) { parents, name in
            parents.flatMap { $0.children.filter { $0.name == name } }
        }
    }

    func values(at path: String) -> [String] { elements(at: path).map(\.text) }
}

private final class GPXReader: NSObject, XMLParserDelegate {
    private var stack: [GPXElement] = []
    private(set) var root: GPXElement?

    func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?,
                qualifiedName qName: String?, attributes attributeDict: [String: String]) {
        stack.append(GPXElement(name: elementName, namespace: namespaceURI, attributes: attributeDict))
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        if !stack.isEmpty { stack[stack.count - 1].text += string }
    }

    func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName qName: String?) {
        guard let element = stack.popLast() else { return }
        if stack.isEmpty { root = element } else { stack[stack.count - 1].children.append(element) }
    }
}

private final class TrackWriteCounter: @unchecked Sendable {
    private let lock = NSLock()
    private var value = 0
    var count: Int { lock.lock(); defer { lock.unlock() }; return value }
    func increment() { lock.lock(); defer { lock.unlock() }; value += 1 }
}

private final class TrackIOState: @unchecked Sendable {
    private let lock = NSLock()
    private var failure = false
    private var count = 0
    var shouldFail: Bool { lock.lock(); defer { lock.unlock() }; return failure }
    var writes: Int { lock.lock(); defer { lock.unlock() }; return count }
    func recordWrite() { lock.lock(); defer { lock.unlock() }; count += 1 }
    func failExclusion() { lock.lock(); defer { lock.unlock() }; failure = true }
    func recover() { lock.lock(); defer { lock.unlock() }; failure = false }
}
