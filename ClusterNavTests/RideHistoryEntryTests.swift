import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct RideHistoryEntryTests {
    let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    let defaults = UserDefaults(suiteName: "RideHistoryEntryTests-\(UUID())")!
    let start = Date(timeIntervalSince1970: 1_700_000_000)

    private func summary(_ id: RideID, at date: Date) -> RideSummary {
        RideSummary(id: id, startedAt: date, lastObservedAt: date, activeSeconds: 0,
                    estimatedMetres: 0, outcome: .completed, revision: 1, consentEpoch: UUID())
    }

    private func track(_ id: RideID, at date: Date) -> RideTrack {
        RideTrack(id: id, startedAt: date, consentEpoch: "epoch", endedAt: date, complete: true, segments: [])
    }

    @Test func unionIncludesOrphansAndSortsTiesByID() throws {
        let a = RideID(UUID(uuidString: "00000000-0000-0000-0000-000000000001")!)
        let b = RideID(UUID(uuidString: "00000000-0000-0000-0000-000000000002")!)
        let c = RideID(UUID(uuidString: "00000000-0000-0000-0000-000000000003")!)
        let rows = RideHistoryEntry.merged(summaries: [summary(b, at: start), summary(a, at: start)],
                                           tracks: [RideTrackMetadata(track(b, at: start.addingTimeInterval(10))),
                                                    RideTrackMetadata(track(c, at: start.addingTimeInterval(20)))])
        #expect(rows.map(\.id) == [c, a, b])
        #expect(rows[0].summary == nil && rows[0].track != nil)
        #expect(rows[1].summary != nil && rows[1].track == nil)
        #expect(rows[2].summary != nil && rows[2].track != nil && rows[2].startedAt == start)
    }

    @Test func independentlyDeletedSourcesLeaveTheOtherRow() throws {
        let history = RideHistoryStore(directory: directory, now: start, defaults: defaults)
        let tracks = RideTrackStore(directory: directory, defaults: defaults)
        history.setEnabled(true)
        tracks.setEnabled(true)
        let first = RideID(), second = RideID()
        for id in [first, second] {
            history.begin(id, startedAt: start, now: start)
            history.finish(.completed, now: start)
            tracks.begin(id, startedAt: start)
            tracks.finish(id, now: start)
        }
        #expect(history.delete(first))
        #expect(tracks.delete(second))
        let rows = RideHistoryEntry.merged(summaries: history.rides, tracks: tracks.tracks)
        #expect(rows.count == 2)
        #expect(rows.first { $0.id == first }?.summary == nil)
        #expect(rows.first { $0.id == first }?.track != nil)
        #expect(rows.first { $0.id == second }?.summary != nil)
        #expect(rows.first { $0.id == second }?.track == nil)
    }

    @Test func checkpointsRestoreMetricsAndRebuildWithoutBridgingGaps() async throws {
        let store = RideTrackStore(directory: directory, defaults: defaults)
        let id = RideID()
        let coordinates = [12.97, 12.971, 13.0, 13.001].map { Coordinate(latitude: $0, longitude: 77.59)! }
        store.setEnabled(true)
        store.begin(id, startedAt: start)
        for (index, seconds) in [0.0, 1, 10, 11].enumerated() {
            let time = start.addingTimeInterval(seconds)
            #expect(store.add(LocationSample(coordinate: coordinates[index], horizontalAccuracy: 5,
                                             timestamp: time, speed: Double(index) * 2), now: time))
        }
        store.flush()
        let expected = coordinates[0].distance(to: coordinates[1]) + coordinates[2].distance(to: coordinates[3])
        func check(_ metadata: RideTrackMetadata?) throws {
            let row = try #require(metadata)
            #expect(abs(try #require(row.distanceMetres) - expected) < 0.001)
            #expect(row.averageKmh == 10.8 && row.maximumKmh == 21.6)
        }
        try check(RideTrackStore(directory: directory, defaults: defaults).tracks.first)
        store.finish(id, now: start.addingTimeInterval(12))
        await store.settle()
        try check(RideTrackStore(directory: directory, defaults: defaults).tracks.first)
        let index = directory.appendingPathComponent("PrivateRideTracks/index.json")
        try FileManager.default.removeItem(at: index)
        try check(RideTrackStore(directory: directory, defaults: defaults).tracks.first)
    }

    @Test func fixesPreserveCheckpointMetricsUntilNextFlush() throws {
        let store = RideTrackStore(directory: directory, defaults: defaults)
        let id = RideID()
        let coordinates = [12.97, 12.971, 12.972].map { Coordinate(latitude: $0, longitude: 77.59)! }
        store.setEnabled(true)
        store.begin(id, startedAt: start)
        for index in 0..<2 {
            let time = start.addingTimeInterval(Double(index))
            #expect(store.add(LocationSample(coordinate: coordinates[index], horizontalAccuracy: 5,
                                             timestamp: time, speed: Double(index + 1)), now: time))
        }
        store.flush()
        let checkpoint = try #require(store.tracks.first)
        let distance = try #require(checkpoint.distanceMetres)
        #expect(checkpoint.averageKmh == 5.4 && checkpoint.maximumKmh == 7.2)

        let time = start.addingTimeInterval(2)
        #expect(store.add(LocationSample(coordinate: coordinates[2], horizontalAccuracy: 5,
                                         timestamp: time, speed: 6), now: time))
        let pending = try #require(store.tracks.first)
        #expect(pending.pointCount == 3)
        #expect(pending.distanceMetres == checkpoint.distanceMetres)
        #expect(pending.averageKmh == checkpoint.averageKmh && pending.maximumKmh == checkpoint.maximumKmh)

        store.flush()
        let updated = try #require(store.tracks.first)
        #expect(abs(try #require(updated.distanceMetres) - distance - coordinates[1].distance(to: coordinates[2])) < 0.001)
        #expect(updated.averageKmh == 10.8 && updated.maximumKmh == 21.6)
    }

    @Test func legacyMetadataDecodesWithoutInventingMetrics() throws {
        let id = RideID()
        let json = """
        {"id":{"raw":"\(id)"},"startedAt":0,"complete":true,"pointCount":1,"segmentCount":1}
        """
        let metadata = try JSONDecoder().decode(RideTrackMetadata.self, from: Data(json.utf8))
        #expect(metadata.id == id && metadata.distanceMetres == nil)
        #expect(metadata.averageKmh == nil && metadata.maximumKmh == nil)
        let empty = RideTrackMetadata(track(id, at: start))
        #expect(empty.distanceMetres == nil && empty.averageKmh == nil && empty.maximumKmh == nil)
    }

    @Test func legacyIndexBackfillsMetricsOnceIncludingUnavailableValues() throws {
        defer { try? FileManager.default.removeItem(at: directory) }
        let measured = RideID(), sparse = RideID()
        let first = try #require(Coordinate(latitude: 12.97, longitude: 77.59))
        let last = try #require(Coordinate(latitude: 12.971, longitude: 77.59))
        let points = [RideTrackPoint(coordinate: first, timestamp: start, horizontalAccuracy: 5, speed: 2),
                      RideTrackPoint(coordinate: last, timestamp: start.addingTimeInterval(1), horizontalAccuracy: 5, speed: 4)]
        var measuredTrack = track(measured, at: start)
        measuredTrack.segments = [points]
        var sparseTrack = track(sparse, at: start)
        sparseTrack.segments = points.map { [RideTrackPoint(coordinate: $0.coordinate, timestamp: $0.timestamp,
                                                           horizontalAccuracy: $0.horizontalAccuracy)] }
        try writeLegacyIndex([(measured, 1), (sparse, 2)])
        for payload in [measuredTrack, sparseTrack] {
            try RecordFile<RideTrack>(directory: trackDirectory, name: "\(payload.id).json", schemaVersion: 1,
                                      maxBytes: 4096).save(payload)
        }

        let store = RideTrackStore(directory: directory, defaults: defaults)
        let matched = try #require(store.tracks.first { $0.id == measured })
        #expect(abs(try #require(matched.distanceMetres) - first.distance(to: last)) < 0.001)
        #expect(matched.averageKmh == 10.8 && matched.maximumKmh == 14.4)
        let unmatched = try #require(store.tracks.first { $0.id == sparse })
        #expect(unmatched.distanceMetres == nil && unmatched.averageKmh == nil && unmatched.maximumKmh == nil)

        // A reread would now derive metrics for the sparse row. Its cached nils must survive relaunch.
        sparseTrack.segments = [points]
        try RecordFile<RideTrack>(directory: trackDirectory, name: "\(sparse).json", schemaVersion: 1,
                                  maxBytes: 4096).save(sparseTrack)
        let reloaded = RideTrackStore(directory: directory, defaults: defaults)
        #expect(reloaded.tracks.first { $0.id == measured } == matched)
        #expect(reloaded.tracks.first { $0.id == sparse } == unmatched)
    }

    @Test func completedTrackMetricsWaitForHistoryAndSurviveRelaunch() async throws {
        defer { try? FileManager.default.removeItem(at: directory) }
        let id = RideID()
        try writeLegacyIndex([(id, 1)])
        let url = trackDirectory.appendingPathComponent("index.json")
        let text = try String(contentsOf: url, encoding: .utf8)
        let ended = start.timeIntervalSinceReferenceDate + 60
        try text.replacingOccurrences(of: "\"complete\":true", with: "\"endedAt\":\(ended),\"complete\":true")
            .write(to: url, atomically: true, encoding: .utf8)
        var payload = track(id, at: start)
        let coordinate = try #require(Coordinate(latitude: 12, longitude: 77))
        payload.segments = [[RideTrackPoint(coordinate: coordinate, timestamp: start, horizontalAccuracy: 5, speed: 5)]]
        try RecordFile<RideTrack>(directory: trackDirectory, name: "\(id).json", schemaVersion: 1, maxBytes: 4096).save(payload)
        let store = RideTrackStore(directory: directory, defaults: defaults)
        #expect(store.tracks.first?.maximumKmh == nil)
        await store.findHighestPoints()
        #expect(store.tracks.first?.maximumKmh == 18)
        #expect(RideTrackStore(directory: directory, defaults: defaults).tracks.first?.maximumKmh == 18)
    }

    @Test func legacyIndexKeepsMetadataAndPayloadWhenTrackCannotBeDecoded() throws {
        defer { try? FileManager.default.removeItem(at: directory) }
        let id = RideID()
        try writeLegacyIndex([(id, 2)])
        let url = trackDirectory.appendingPathComponent("\(id).json")
        let unsupported = Data(#"{"schemaVersion":99,"payload":{}}"#.utf8)
        try unsupported.write(to: url)

        for _ in 0..<2 {
            let store = RideTrackStore(directory: directory, defaults: defaults)
            let metadata = try #require(store.tracks.first)
            #expect(metadata.id == id && metadata.startedAt == start && metadata.complete)
            #expect(metadata.pointCount == 2 && metadata.segmentCount == 2)
            #expect(metadata.distanceMetres == nil && metadata.averageKmh == nil && metadata.maximumKmh == nil)
            #expect(try Data(contentsOf: url) == unsupported)
        }
    }

    private var trackDirectory: URL { directory.appendingPathComponent("PrivateRideTracks", isDirectory: true) }

    private func writeLegacyIndex(_ entries: [(RideID, Int)]) throws {
        try FileManager.default.createDirectory(at: trackDirectory, withIntermediateDirectories: true)
        let rows = entries.map { id, segments in
            """
            {"id":{"raw":"\(id)"},"startedAt":\(start.timeIntervalSinceReferenceDate),"complete":true,
            "pointCount":2,"segmentCount":\(segments)}
            """
        }.joined(separator: ",")
        try Data("{\"schemaVersion\":1,\"payload\":[\(rows)]}".utf8)
            .write(to: trackDirectory.appendingPathComponent("index.json"))
    }
}
