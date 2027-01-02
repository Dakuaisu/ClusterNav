import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct HistoryMetricsTests {
    private var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "America/Los_Angeles")!
        return calendar
    }

    private func summary(_ id: RideID, at date: Date, distance: Double, seconds: Double,
                         revision: Int = 1) -> RideSummary {
        RideSummary(id: id, startedAt: date, lastObservedAt: date, activeSeconds: seconds,
                    estimatedMetres: distance, outcome: .completed, revision: revision, consentEpoch: UUID())
    }

    private func metadata(_ id: RideID, at date: Date, end: Date?, distance: Double?,
                          complete: Bool = true) -> RideTrackMetadata {
        let track = RideTrack(id: id, startedAt: date, consentEpoch: "epoch", endedAt: end,
                              complete: complete, segments: [])
        var metadata = RideTrackMetadata(track, calculatingMetrics: false)
        metadata.distanceMetres = distance
        return metadata
    }

    @Test func calendarWindowIncludesThirtyLocalDaysAcrossDaylightSaving() throws {
        let now = try #require(calendar.date(from: DateComponents(year: 2024, month: 3, day: 20, hour: 12)))
        let today = calendar.startOfDay(for: now)
        let firstDay = try #require(calendar.date(byAdding: .day, value: -29, to: today))
        let before = firstDay.addingTimeInterval(-1)
        let rides = [firstDay, before, now, now.addingTimeInterval(1)].map {
            summary(RideID(), at: $0, distance: 100, seconds: 60)
        }
        let metrics = HistoryMetrics(entries: RideHistoryEntry.merged(summaries: rides, tracks: []),
                                     now: now, calendar: calendar)
        #expect(metrics.rideCount == 2)
        #expect(metrics.distanceMetres == 200)
        #expect(metrics.durationSeconds == 120)
    }

    @Test func mergedRidesAreCountedOnceAndPreferCachedMetrics() {
        let now = Date(timeIntervalSince1970: 1_710_000_000)
        let id = RideID()
        let summaries = [summary(id, at: now, distance: 800, seconds: 120),
                         summary(id, at: now, distance: 900, seconds: 180, revision: 2)]
        let track = metadata(id, at: now, end: now.addingTimeInterval(300), distance: 1_250)
        let entries = RideHistoryEntry.merged(summaries: summaries, tracks: [track])
        let metrics = HistoryMetrics(entries: entries, now: now, calendar: calendar)
        #expect(metrics.rideCount == 1)
        #expect(metrics.distanceMetres == 1_250)
        #expect(metrics.durationSeconds == 180)
        #expect(metrics.elapsedTimeCount == 0)
        #expect(metrics.missingDistanceCount == 0 && metrics.missingTimeCount == 0)
    }

    @Test func missingInvalidAndIncompleteValuesAreQualified() {
        let now = Date(timeIntervalSince1970: 1_710_000_000)
        let first = RideID(), second = RideID(), third = RideID()
        let summaries = [summary(first, at: now, distance: 350, seconds: 90),
                         summary(third, at: now, distance: .nan, seconds: -.infinity)]
        let tracks = [metadata(first, at: now, end: now, distance: -.infinity),
                      metadata(second, at: now.addingTimeInterval(-100), end: now, distance: nil, complete: false),
                      metadata(third, at: now, end: nil, distance: nil)]
        let metrics = HistoryMetrics(entries: RideHistoryEntry.merged(summaries: summaries, tracks: tracks),
                                     now: now, calendar: calendar)
        #expect(metrics.rideCount == 3)
        #expect(metrics.distanceMetres == 350 && metrics.missingDistanceCount == 2)
        #expect(metrics.durationSeconds == 190 && metrics.missingTimeCount == 1)
        #expect(metrics.elapsedTimeCount == 1 && metrics.incompleteTrackCount == 2)
    }

    @Test func emptyAndZeroValuesRemainDistinct() {
        let now = Date(timeIntervalSince1970: 1_710_000_000)
        let empty = HistoryMetrics(entries: [], now: now, calendar: calendar)
        #expect(empty.rideCount == 0 && empty.distanceMetres == nil && empty.durationSeconds == nil)
        let ride = summary(RideID(), at: now, distance: 0, seconds: 0)
        let metrics = HistoryMetrics(entries: RideHistoryEntry.merged(summaries: [ride], tracks: []),
                                     now: now, calendar: calendar)
        #expect(metrics.distanceMetres == 0 && metrics.durationSeconds == 0)
    }

    @Test func chartReadingsBreakAtSensorAndRecordingGaps() {
        let start = Date(timeIntervalSince1970: 1_710_000_000)
        let coordinate = Coordinate(latitude: 12.97, longitude: 77.59)!
        func point(_ seconds: Double, speed: Double?, altitude: Double?, accuracy: Double?) -> RideTrackPoint {
            RideTrackPoint(coordinate: coordinate, timestamp: start.addingTimeInterval(seconds),
                           horizontalAccuracy: 5, altitude: altitude, verticalAccuracy: accuracy, speed: speed)
        }
        let segments = [[point(0, speed: 0, altitude: -5, accuracy: 3),
                         point(1, speed: 5, altitude: 0, accuracy: 2),
                         point(2, speed: nil, altitude: 1, accuracy: nil),
                         point(3, speed: 10, altitude: 2, accuracy: 1),
                         point(10, speed: 12, altitude: 3, accuracy: 1)],
                        [point(11, speed: 15, altitude: 4, accuracy: 1)]]
        let speed = RideChartSeries(segments: segments, metric: .speed)
        let elevation = RideChartSeries(segments: segments, metric: .elevation)
        #expect(zip(speed.samples.map(\.value), [0, 18, 36, 43.2, 54]).allSatisfy { abs($0 - $1) < 0.000_001 })
        #expect(elevation.samples.map(\.value) == [-5, 0, 2, 3, 4])
        #expect(speed.samples[0].segment == speed.samples[1].segment)
        #expect(speed.samples[1].segment != speed.samples[2].segment)
        #expect(speed.samples[2].segment != speed.samples[3].segment)
        #expect(speed.samples[3].segment != speed.samples[4].segment)
        #expect(elevation.samples[1].segment != elevation.samples[2].segment)
        #expect(speed.nearestIndex(to: start.addingTimeInterval(0.5)) != nil)
        #expect(speed.nearestIndex(to: start.addingTimeInterval(2)) == nil, "a missing speed reading is a gap")
        #expect(speed.nearestIndex(to: start.addingTimeInterval(6)) == nil, "a recording gap has no reading")
        #expect(speed.nearestIndex(to: start.addingTimeInterval(3)) != nil, "an actual reading remains selectable")
        let gap = speed.gap(at: start.addingTimeInterval(2))
        #expect(gap?.previous.timestamp == start.addingTimeInterval(1))
        #expect(gap?.next.timestamp == start.addingTimeInterval(3))
        #expect(speed.gap(at: start.addingTimeInterval(1)) == nil)
        #expect(speed.gap(at: start.addingTimeInterval(3)) == nil)
    }

    @Test func denseChartsBoundMarksButScrubEveryOriginalReading() throws {
        let start = Date(timeIntervalSince1970: 1_710_000_000)
        let coordinate = Coordinate(latitude: 12.97, longitude: 77.59)!
        let points = (0..<20_000).map { index in
            RideTrackPoint(coordinate: coordinate, timestamp: start.addingTimeInterval(Double(index)),
                           horizontalAccuracy: 5, speed: index == 10_001 ? 100 : 5)
        }
        let series = RideChartSeries(segments: [points], metric: .speed)
        #expect(series.samples.count == 20_000)
        #expect(series.plotPoints.count <= RideChartSeries.maximumPlotPoints)
        #expect(series.plotPoints.contains { $0.value == 360 })
        let time = start.addingTimeInterval(12_345.2)
        let index = try #require(series.nearestIndex(to: time))
        #expect(series.samples[index].timestamp == start.addingTimeInterval(12_345))
    }

    @Test func sparseReadingsRemainUnconnectedWhenDownsampled() {
        let start = Date(timeIntervalSince1970: 1_710_000_000)
        let coordinate = Coordinate(latitude: 12.97, longitude: 77.59)!
        let points = (0..<20_000).map { index in
            RideTrackPoint(coordinate: coordinate, timestamp: start.addingTimeInterval(Double(index)),
                           horizontalAccuracy: 5, speed: index.isMultiple(of: 2) ? 1 : nil)
        }
        let series = RideChartSeries(segments: [points], metric: .speed)
        #expect(series.samples.count == 10_000)
        #expect(series.plotPoints.count <= RideChartSeries.maximumPlotPoints)
        #expect(series.plotPoints.allSatisfy { $0.isolated })
        #expect(Set(series.plotPoints.map(\.segment)).count == series.plotPoints.count)
    }

    @Test func shortStretchesAreDrawnFromEndToEndInALongChart() {
        let start = Date(timeIntervalSince1970: 1_710_000_000)
        let coordinate = Coordinate(latitude: 12.97, longitude: 77.59)!
        // A recording of five hours with a break every twenty minutes, and a few seconds between two of them.
        let points = (0..<18_000).filter { $0 % 1_200 > 60 || (20..<25).contains($0 % 1_200) }.map { second in
            RideTrackPoint(coordinate: coordinate, timestamp: start.addingTimeInterval(Double(second)), horizontalAccuracy: 5, speed: 10)
        }
        let series = RideChartSeries(segments: [points], metric: .speed)
        #expect(series.plotPoints.count <= RideChartSeries.maximumPlotPoints)
        let recorded = Dictionary(grouping: series.samples, by: \.segment), drawn = Dictionary(grouping: series.plotPoints, by: \.segment)
        #expect(recorded.count == 30 && drawn.count == 30)
        for (segment, samples) in recorded {
            #expect(drawn[segment]?.first?.id == samples.first?.id && drawn[segment]?.last?.id == samples.last?.id)
        }
    }

    @Test func aVagueHeightIsNotDrawn() {
        let coordinate = Coordinate(latitude: 12.97, longitude: 77.59)!
        let points = [4.0, 0, 80, 30].enumerated().map { second, accuracy in
            RideTrackPoint(coordinate: coordinate, timestamp: Date(timeIntervalSince1970: 1_710_000_000 + Double(second)), horizontalAccuracy: 5,
                           altitude: 900, verticalAccuracy: accuracy)
        }
        #expect(RideChartSeries(segments: [points], metric: .elevation).samples.map(\.id) == [0, 3])
    }

    @Test func cancelledChartPreparationStopsBeforeProcessingPoints() async {
        let coordinate = Coordinate(latitude: 12.97, longitude: 77.59)!
        let point = RideTrackPoint(coordinate: coordinate, timestamp: Date(), horizontalAccuracy: 5, speed: 1)
        let task = Task.detached {
            while !Task.isCancelled { await Task.yield() }
            return RideChartSeries(segments: [[point]], metric: .speed)
        }
        task.cancel()
        let series = await task.value
        #expect(series.samples.isEmpty && series.plotPoints.isEmpty)
    }

    // MARK: Finding rides and all-time totals

    private func entry(_ title: String?, free: Bool = false, group: Bool = false, at date: Date) -> RideHistoryEntry {
        var ride = summary(RideID(), at: date, distance: 100, seconds: 60)
        ride.about = RideAbout(title: title, isFree: free, inGroup: group)
        return RideHistoryEntry(id: ride.id, startedAt: date, summary: ride, track: nil)
    }

    @Test func ridesAreFoundByDestinationDateAndKind() {
        let december = Date(timeIntervalSince1970: 1_798_000_000)
        let nandi = entry("Nandi Hills", group: true, at: december), free = entry(nil, free: true, at: december)
        let old = RideHistoryEntry(id: RideID(), startedAt: december, summary: summary(RideID(), at: december, distance: 1, seconds: 1), track: nil)
        #expect(nandi.matches("nandi") && nandi.matches("hills december") && nandi.matches("group ride") && !free.matches("group") && nandi.matches(" ") && !nandi.matches("ooty"))
        #expect(nandi.matches(.group) && nandi.matches(.routes) && !nandi.matches(.free))
        #expect(free.matches(.free) && !free.matches(.routes) && free.matches("just ride"))
        #expect(old.matches(.all) && !old.matches(.routes) && !old.matches(.free) && old.matches("december"))
    }

    @Test func invalidArchivedMetricsCannotContaminateValidTotals() {
        let date = Date(timeIntervalSince1970: 1_790_000_000)
        let id = RideID()
        let recent = RideHistoryEntry(id: id, startedAt: date,
                                      summary: summary(id, at: date, distance: 100, seconds: 60), track: nil)
        let archive = RideHistoryStore.Archive(rides: 1, metres: -.infinity, seconds: -10, longestMetres: .infinity)
        let all = HistoryMetrics(entries: [recent], period: .allTime, archive: archive, now: date)
        #expect(all.rideCount == 2 && all.distanceMetres == 100 && all.durationSeconds == 60 && all.longestMetres == 100)
    }

    @Test func ridesTooOldToKeepStayInTheTotals() throws {
        let directory = TestStorage.directory(), defaults = UserDefaults(suiteName: UUID().uuidString)!
        let start = Date(timeIntervalSince1970: 1_790_000_000)
        let store = RideHistoryStore(directory: directory, now: start, defaults: defaults)
        store.setEnabled(true)
        let id = RideID()
        store.begin(id, startedAt: start, now: start)
        store.describe(id, RideAbout(title: "Ooty"))
        for i in 0..<20 {
            store.add(LocationFix(coordinate: FakeDirections.point(Coordinate(latitude: 12.97, longitude: 77.59)!, x: 0, y: Double(i) * 100),
                                  horizontalAccuracy: 5, observedAt: MonotonicInstant(offset: .seconds(i * 10))), now: start.addingTimeInterval(Double(i) * 10))
        }
        store.finish(.completed, now: start.addingTimeInterval(200))
        let metres = try #require(store.rides.first?.estimatedMetres)
        #expect(metres > 1_500 && store.rides.first?.about?.title == "Ooty")
        let later = start.addingTimeInterval(40 * 86_400)
        for _ in 0..<2 {
            let reopened = RideHistoryStore(directory: directory, now: later, defaults: defaults)
            #expect(reopened.rides.isEmpty && reopened.archive.rides == 1)
            let track = metadata(id, at: start, end: start, distance: metres)
            let all = HistoryMetrics(entries: RideHistoryEntry.merged(summaries: [], tracks: [track]), period: .allTime, archive: reopened.archive, now: later)
            #expect(all.rideCount == 1 && abs((all.distanceMetres ?? 0) - metres) < 1 && all.longestMetres == metres, "its track is not a second ride")
        }
        let full = RideHistoryStore(directory: directory, now: later, defaults: defaults, io: ReviewRegressionTests.failingIO())
        #expect(!full.deleteAll() && full.archive.rides == 1, "nothing was deleted, so nothing disappears")
        let last = RideHistoryStore(directory: directory, now: later, defaults: defaults)
        #expect(last.deleteAll() && last.archive.rides == 0)
    }

    @Test func historyFromOlderVersionsStillOpens() throws {
        let old = #"{"id":{"raw":"\(UUID())"},"title":"Ride","startedAt":0,"lastObservedAt":0,"activeSeconds":1,"estimatedMetres":2,"outcome":"completed","revision":1,"consentEpoch":"\(UUID())"}"#
            .replacingOccurrences(of: "\\(UUID())", with: UUID().uuidString)
        #expect(try JSONDecoder().decode(RideSummary.self, from: Data(old.utf8)).about == nil)
    }

    @Test func aRideRemembersWhereItWentUnlessToldNotTo() {
        let h = RideHarness()
        h.model.history.setEnabled(true)
        h.model.tracks.setEnabled(true)
        h.model.group.name = "Asha"
        h.startRide()
        h.model.startGroup()
        h.wait(61)
        h.model.stopNavigation()
        #expect(h.model.history.rides.first?.about == RideAbout(title: "Office", inGroup: true))
        #expect(h.model.tracks.tracks.first?.about == RideAbout(title: "Office", inGroup: true))
        let reopened = RideHarness(storage: h.storage, defaults: h.defaults)
        #expect(reopened.model.tracks.tracks.first?.about?.title == "Office")
        reopened.model.keepsDestinations = false
        #expect(reopened.model.history.rides.first?.about == RideAbout(inGroup: true))
        #expect(reopened.model.tracks.tracks.first?.about == RideAbout(inGroup: true))
    }

    @Test func theHighestPointOfOlderTracksIsFoundLater() async throws {
        let directory = TestStorage.directory(), defaults = UserDefaults(suiteName: UUID().uuidString)!
        let start = Date(timeIntervalSince1970: 1_790_000_000), id = RideID()
        let store = RideTrackStore(directory: directory, defaults: defaults)
        store.setEnabled(true)
        store.begin(id, startedAt: start)
        for (i, height) in [900.0, 1_478, 2_500].enumerated() {
            store.add(LocationSample(coordinate: Coordinate(latitude: 13.37, longitude: 77.68)!, horizontalAccuracy: 5,
                                     timestamp: start.addingTimeInterval(Double(i + 1)), altitude: height, verticalAccuracy: i == 2 ? 80 : 5),
                      now: start.addingTimeInterval(Double(i + 1)))
        }
        store.finish(id, now: start.addingTimeInterval(4))
        await store.settle()
        #expect(store.tracks.first?.highestMetres == 1_478, "the vague reading doesn't count")
        // As an older version would have left it.
        let file = directory.appendingPathComponent("PrivateRideTracks/index.json")
        let text = try String(contentsOf: file, encoding: .utf8)
        let stripped = text.replacingOccurrences(of: #""(highestMetres|knowsHighest)"\s*:\s*[^,}]+,?"#, with: "", options: .regularExpression)
            .replacingOccurrences(of: #",\s*\}"#, with: "}", options: .regularExpression)
        try stripped.write(to: file, atomically: true, encoding: .utf8)
        let older = RideTrackStore(directory: directory, defaults: defaults)
        #expect(older.tracks.count == 1 && older.tracks.first?.highestMetres == nil)
        await older.findHighestPoints()
        #expect(older.tracks.first?.highestMetres == 1_478)
        // One that can't be read is looked at once, not each time History is opened.
        try stripped.write(to: file, atomically: true, encoding: .utf8)
        try Data("not json".utf8).write(to: directory.appendingPathComponent("PrivateRideTracks/\(id).json"))
        await RideTrackStore(directory: directory, defaults: defaults).findHighestPoints()
        #expect(try String(contentsOf: file, encoding: .utf8).contains(#""knowsHighest":true"#))
    }
}
