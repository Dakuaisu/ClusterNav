import Foundation
import RideCore
import Testing
@testable import ClusterNav

private final class LegTravelAnswers: @unchecked Sendable {
    private let lock = NSLock()
    private var received: [LegTravel?] = []

    func append(_ value: LegTravel?) { lock.lock(); defer { lock.unlock() }; received.append(value) }
    var values: [LegTravel?] { lock.lock(); defer { lock.unlock() }; return received }
}

@MainActor
final class FakeStopFinder: StopFinderClient {
    var found: [StopCandidate]? = []
    /// By way of each stop; `direct` is without one.
    var seconds: [String: Double] = [:]
    var direct: Double?
    var placeSearches = 0
    var timings = 0
    var cancels = 0
    var holdPlaces = false
    var heldPlaces: (@MainActor ([StopCandidate]?) -> Void)?
    var lastPreferences: RoutePreferences?
    var searchedAround: [Coordinate] = []

    static func key(_ place: Coordinate) -> String { "\(place.latitude),\(place.longitude)" }

    func places(_ kind: StopKind, near points: [Coordinate], radius: Double,
                completion: @escaping @MainActor ([StopCandidate]?) -> Void) {
        placeSearches += 1
        searchedAround = points
        if holdPlaces { heldPlaces = completion } else { completion(found) }
    }

    func travelSeconds(from origin: Coordinate, to destination: Coordinate, preferences: RoutePreferences,
                       completion: @escaping @MainActor (Double?) -> Void) {
        timings += 1
        lastPreferences = preferences
        let stops = Set((found ?? []).map { Self.key($0.coordinate) })
        if stops.contains(Self.key(origin)) { return completion(0) }
        completion(stops.contains(Self.key(destination)) ? seconds[Self.key(destination)] : direct)
    }

    func cancel() { cancels += 1 }
}

@MainActor
struct StopSuggestionTests {
    let h = RideHarness()
    let finder = FakeStopFinder()
    let near = Coordinate(latitude: 12.9601, longitude: 77.5946)!
    let far = Coordinate(latitude: 12.9650, longitude: 77.5990)!

    init() {
        h.model.stopSearcher.finder = finder
        h.spy.line = [Coordinate(latitude: 12.95, longitude: 77.5946)!, h.office]
        finder.found = [StopCandidate(name: "Near pump", coordinate: near), StopCandidate(name: "Far pump", coordinate: far)]
        finder.seconds = ["\(near.latitude),\(near.longitude)": 900, "\(far.latitude),\(far.longitude)": 250]
    }

    @Test func shortDetoursAreDescribedAsEstimates() {
        #expect(StopSuggestionsView.added(0) == "Adds less than 1 min, estimated")
        #expect(StopSuggestionsView.added(59) == "Adds less than 1 min, estimated")
        #expect(StopSuggestionsView.added(60) == "Adds 1 min, estimated")
    }

    @Test func savedLineDetoursAreNotDescribedAsAppleRoadEstimates() {
        #expect(StopSuggestionsView.source(followsSavedLine: true).contains("approximation"))
        #expect(StopSuggestionsView.source(followsSavedLine: false).contains("Apple Maps road estimates"))
    }

    /// Cancellation can arrive before the continuation is installed.
    @Test func aCancelledLegAnswersOnceEvenBeforeTheWaitIsInstalled() {
        let reply = LegTravelReply(), answers = LegTravelAnswers()
        reply.answer(nil)
        reply.install { answers.append($0) }
        #expect(answers.values == [nil])
        reply.answer(LegTravel(seconds: 10, metres: 100))
        #expect(answers.values == [nil], "a late MapKit result cannot answer again")
    }

    /// MapKit may answer after cancellation has already released the waiter.
    @Test func aCancelledWaitingLegIgnoresALateEstimate() {
        let reply = LegTravelReply(), answers = LegTravelAnswers()
        reply.install { answers.append($0) }
        reply.answer(nil)
        #expect(answers.values == [nil])
        reply.answer(LegTravel(seconds: 10, metres: 100))
        #expect(answers.values == [nil])
    }

    /// A late cancellation cannot replace a completed estimate either.
    @Test func aCompletedLegIgnoresLaterAnswers() {
        let reply = LegTravelReply(), answers = LegTravelAnswers()
        let estimate = LegTravel(seconds: 10, metres: 100)
        reply.install { answers.append($0) }
        reply.answer(estimate)
        reply.answer(nil)
        #expect(answers.values == [estimate])
    }

    private func preview(stop: Favourite? = nil) {
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: false, stops: [stop].compactMap { $0 }.map {
            RideDestination(coordinate: $0.coordinate, label: $0.label, provenance: .saved)
        })
        h.spy.pendingRoute?(.success(h.spy.options))
    }

    @Test func suggestionsAreRankedByAddedTimeAndChoosingOnePlansThroughIt() throws {
        #expect(!h.model.canSuggestStops)
        h.model.routePreferences.avoidHighways = true
        preview()
        #expect(h.model.canSuggestStops)
        // A slower route may be the one chosen, so what counts is the quickest way without the stop.
        let base = 900.0
        finder.direct = base
        finder.seconds["\(far.latitude),\(far.longitude)"] = base + 120
        finder.seconds["\(near.latitude),\(near.longitude)"] = base + 600
        h.model.findStops(.fuel)
        guard case .results(.fuel, let stops) = h.model.stopSearch else {
            Issue.record("expected results, got \(h.model.stopSearch)")
            return
        }
        #expect(stops.map(\.name) == ["Far pump", "Near pump"], "the smaller detour wins, not the nearer place")
        #expect(stops.map(\.addedSeconds) == [120, 600])
        #expect(finder.lastPreferences?.avoidHighways == true, "detours are timed with the ride's route choices")
        #expect(h.spy.routeRequests == 1 && h.spy.started == 0, "suggesting stops requests no route and starts nothing")

        h.wait()
        h.model.chooseStop(stops[0])
        let request = try #require(h.spy.requests.last)
        #expect(h.spy.routeRequests == 2 && request.target == far, "the ride is planned again, to the stop first")
        #expect(h.model.stopSearch == .idle)
        h.spy.pendingRoute?(.success(h.spy.options))
        guard case .preview(let pending) = h.model.stage else {
            Issue.record("expected a preview, got \(h.model.stage)")
            return
        }
        #expect(pending.label == "Office" && pending.stop?.label == "Far pump")
        #expect(h.model.canSuggestStops, "there is room for more")
        #expect(h.spy.started == 0 && h.spy.committed.isEmpty)
    }

    @Test func failuresAndEmptySearchesAreReportedAsSuch() {
        preview()
        finder.found = nil
        h.model.findStops(.rest)
        guard case .failed = h.model.stopSearch else {
            Issue.record("a failed search is not an empty result: \(h.model.stopSearch)")
            return
        }
        finder.found = []
        h.model.findStops(.rest)
        #expect(h.model.stopSearch == .results(.rest, []))
        finder.found = [StopCandidate(name: "Untimed", coordinate: near)]
        finder.seconds = [:]
        h.model.findStops(.rest)
        guard case .failed = h.model.stopSearch else {
            Issue.record("places that couldn't be timed are not offered: \(h.model.stopSearch)")
            return
        }
        #expect(h.spy.routeRequests == 1)
    }

    @Test func reworkingAPreviewEndsItsSearch() {
        preview()
        finder.holdPlaces = true
        h.model.findStops(.fuel)
        h.model.recalculatePreview()
        #expect(h.model.stopSearch == .idle)
        finder.heldPlaces?([])
        #expect(h.model.stopSearch == .idle)
    }

    @Test func aLateAnswerForAClosedPreviewIsIgnored() {
        preview()
        finder.holdPlaces = true
        h.model.findStops(.fuel)
        #expect(h.model.stopSearch == .searching(.fuel))
        h.model.cancelPreview()
        finder.heldPlaces?(finder.found)
        #expect(h.model.stopSearch == .idle && finder.timings == 0, "nothing for a preview that is gone")
    }

    private func ride(stop: Favourite? = nil) throws {
        h.startRide(stop: stop)
        h.spy.riddenLine = (try #require(RouteLine(points: h.spy.line)), 0)
        h.emit()
    }

    /// Siri can start a search too, so nobody may be looking when the route changes.
    @Test func aSearchGoesOnAlongANewRoute() throws {
        try ride()
        finder.holdPlaces = true
        h.model.findStops(.fuel)
        let old = try #require(finder.heldPlaces), before = finder.searchedAround
        h.wait()
        h.model.requestReroute()
        h.spy.riddenLine = (try #require(RouteLine(points: [FakeDirections.point(h.office, x: 9_000, y: 0), h.office])), 0)
        h.spy.pendingReroute?(.success(()))
        #expect(h.model.stopSearch == .searching(.fuel) && finder.placeSearches == 2 && finder.searchedAround != before)
        old(finder.found)
        #expect(h.model.stopSearch == .searching(.fuel), "what lies along the old route is not shown")
        finder.found = []
        finder.heldPlaces?([])
        #expect(h.model.stopSearch == .results(.fuel, []))
    }

    @Test(arguments: ["stop", "arrival", "end"]) func aSearchEndsWithItsLeg(_ ending: String) throws {
        try ride(stop: ending == "stop" ? h.fuel : nil)
        finder.holdPlaces = true
        h.model.findStops(.fuel)
        #expect(h.model.stopSearch == .searching(.fuel))
        if ending == "end" { h.model.stopNavigation() } else { h.emit(.arrived) }
        #expect(h.model.stopSearch == .idle)
        finder.heldPlaces?(finder.found)
        #expect(h.model.stopSearch == .idle && finder.timings == 0)
    }

    @Test func withoutATimeForTheDirectWayNoDetourIsMadeUp() {
        preview()
        finder.direct = nil
        h.model.findStops(.fuel)
        guard case .failed = h.model.stopSearch else { Issue.record("\(h.model.stopSearch)"); return }
    }

    /// Apple refuses requests that come too fast.
    @Test func onlyAFewRequestsRunAtOnce() {
        let line = RequestLine(atOnce: 3)
        var started: [Int] = [], ended: [Int: () -> Void] = [:], cancelled: [Int] = []
        for number in 0..<7 {
            line.add { done in
                started.append(number)
                ended[number] = done
                return { cancelled.append(number) }
            }
        }
        #expect(started == [0, 1, 2])
        ended[1]?()
        ended[1]?()
        #expect(started == [0, 1, 2, 3], "one place became free, not two")
        line.cancel()
        #expect(cancelled.sorted() == [0, 2, 3])
        ended[0]?()
        #expect(started.count == 4, "nothing that waited comes after that")
        line.add { _ in started.append(9); return {} }
        #expect(started.last == 9)
    }

    @Test func aFullTripIsNotOfferedAnotherStop() {
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: nil, stops: (0..<Itinerary.maxStops).map {
            RideDestination(coordinate: h.fuel.coordinate, label: "\($0)", provenance: .saved)
        })
        h.spy.pendingRoute?(.success(h.spy.options))
        #expect(!h.model.canSuggestStops)
        h.model.findStops(.fuel)
        guard case .failed = h.model.stopSearch else {
            Issue.record("expected a refusal, got \(h.model.stopSearch)")
            return
        }
        #expect(finder.placeSearches == 0)
    }
}
