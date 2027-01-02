import Foundation
import MapKit
import RideCore
import Testing
@testable import ClusterNav

private final class ScriptedManager: CLLocationManager {
    nonisolated(unsafe) var status = CLAuthorizationStatus.authorizedWhenInUse
    nonisolated(unsafe) private(set) var starts = 0
    nonisolated(unsafe) private(set) var stops = 0
    override var authorizationStatus: CLAuthorizationStatus { status }
    nonisolated(unsafe) var precision = CLAccuracyAuthorization.fullAccuracy
    override var accuracyAuthorization: CLAccuracyAuthorization { precision }
    override func startUpdatingLocation() { starts += 1 }
    override func stopUpdatingLocation() { stops += 1 }
}

@MainActor
struct NavigationAdapterAuditTests {
    @Test func stoppingTurnsEverythingOff() {
        let manager = ScriptedManager(), client = CoreLocationClient(manager: manager)
        client.start(background: true, precise: true)
        #expect(manager.allowsBackgroundLocationUpdates && manager.showsBackgroundLocationIndicator)
        #expect(manager.desiredAccuracy == kCLLocationAccuracyBestForNavigation && manager.starts == 1)
        client.start(background: false, precise: false)
        #expect(!manager.allowsBackgroundLocationUpdates && manager.desiredAccuracy == kCLLocationAccuracyNearestTenMeters)
        #expect(manager.starts == 1, "it was running already")
        client.start(background: true, precise: true)
        client.stop()
        #expect(!manager.allowsBackgroundLocationUpdates && !manager.showsBackgroundLocationIndicator && manager.stops == 1)
    }

    @Test func onlyARefusalEndsTheWait() {
        let manager = ScriptedManager(), client = CoreLocationClient(manager: manager)
        var refusals = 0
        client.onAuthorizationDenied = { refusals += 1 }
        client.start(background: false, precise: true)
        for code in [CLError.locationUnknown, .network] { client.locationManager(manager, didFailWithError: CLError(code)) }
        manager.status = .notDetermined
        client.locationManager(manager, didFailWithError: CLError(.denied))
        #expect(refusals == 0, "nobody has been asked yet")
        manager.status = .denied
        client.locationManager(manager, didFailWithError: CLError(.denied))
        client.locationManagerDidChangeAuthorization(manager)
        #expect(refusals == 2)
        manager.status = .authorizedWhenInUse
        client.locationManagerDidChangeAuthorization(manager)
        #expect(manager.starts == 2 && refusals == 2, "allowed again in the middle of a ride")
        manager.precision = .reducedAccuracy
        client.locationManagerDidChangeAuthorization(manager)
        #expect(manager.starts == 2 && refusals == 3)
        client.stop()
        client.locationManagerDidChangeAuthorization(manager)
        #expect(manager.starts == 2)
    }

    @Test(arguments: [false, true])
    func replacedSelectionCannotDeliverOrEndTheLatestSearch(staleSuccess: Bool) {
        let search = PlaceSearch()
        let first = ScriptedSearch()
        let second = ScriptedSearch()
        var selections: [String] = []

        search.resolve(title: "First", start: first.start, cancel: first.cancel) { _, name in selections.append(name) }
        search.resolve(title: "Second", start: second.start, cancel: second.cancel) { _, name in selections.append(name) }
        #expect(first.cancelCount == 1)

        first.reply?(staleSuccess ? mapItem(named: "First") : nil)
        #expect(search.isResolving)
        #expect(search.errorMessage == nil)
        #expect(selections.isEmpty)

        second.reply?(mapItem(named: "Second"))
        #expect(selections == ["Second"])
        #expect(!search.isResolving)
        #expect(search.errorMessage == nil)
    }

    @Test(arguments: [false, true])
    func clearingSearchCancelsResolutionAndIgnoresItsCallback(useClear: Bool) {
        let search = PlaceSearch()
        let pending = ScriptedSearch()
        search.query = "x"
        search.resolve(title: "Pending", start: pending.start, cancel: pending.cancel) { _, _ in
            Issue.record("A cleared search must not select a destination")
        }

        if useClear { search.clear() } else { search.query = "" }
        #expect(pending.cancelCount == 1)
        #expect(!search.isResolving)

        pending.reply?(useClear ? mapItem(named: "Pending") : nil)
        #expect(!search.isResolving)
        #expect(search.errorMessage == nil)
    }

    @Test func negativeAndUnrecognizedMapKitCodesUseTheFallback() {
        #expect(MapKitDirectionsClient.failure(NSError(domain: MKErrorDomain, code: -1)) == .other("MapKit -1"))
        #expect(MapKitDirectionsClient.failure(NSError(domain: MKErrorDomain, code: Int.max)) == .other("MapKit \(Int.max)"))
    }

    @Test func recognizedMapKitCodesKeepTheirSpecificFailures() {
        #expect(MapKitDirectionsClient.failure(MKError(.loadingThrottled)) == .throttled)
        #expect(MapKitDirectionsClient.failure(MKError(.directionsNotFound)) == .noRoute)
        #expect(MapKitDirectionsClient.failure(MKError(.serverFailure)) == .network)
    }

    @Test func typingOnDropsThePlaceChosenBefore() {
        let search = PlaceSearch()
        let pending = ScriptedSearch()
        search.query = "Cubbon"
        search.resolve(title: "Cubbon Park", start: pending.start, cancel: pending.cancel) { _, _ in
            Issue.record("the rider is already looking for something else")
        }
        search.query = "Cubbon Road"
        #expect(pending.cancelCount == 1 && !search.isResolving)
        pending.reply?(mapItem(named: "Cubbon Park"))
        #expect(search.query == "Cubbon Road")
    }

    @Test func theSameTextAgainKeepsThePlaceBeingLookedUp() {
        let search = PlaceSearch()
        let pending = ScriptedSearch()
        var chosen: [String] = []
        search.query = "Cubbon Park"
        search.resolve(title: "Cubbon Park", start: pending.start, cancel: pending.cancel) { _, name in chosen.append(name) }
        search.query = "Cubbon Park"
        pending.reply?(mapItem(named: "Cubbon Park"))
        #expect(pending.cancelCount == 0 && chosen == ["Cubbon Park"])
    }

    /// MapKit gives no results for the same text twice in a row, even after `cancel()`.
    @Test func clearedTextCanBeSearchedForAgain() {
        let timers = ManualRideTimers(clock: ManualClock())
        let search = PlaceSearch(timers: timers)
        let first = search.completer
        search.query = "Cubbon"
        timers.advance(by: .milliseconds(200))
        search.query = "Cubbon Park"
        timers.advance(by: .milliseconds(200))
        #expect(search.completer === first && first.queryFragment.isEmpty)
        timers.advance(by: .milliseconds(50))
        #expect(search.completer.queryFragment == "Cubbon Park")
        search.clear()
        #expect(search.completer.queryFragment.isEmpty)
    }

    @Test func completionStatesKeepTheQueryAndIgnoreSupersededAnswers() {
        let timers = ManualRideTimers(clock: ManualClock())
        let search = PlaceSearch(timers: timers)
        search.query = "Unlikely place name"
        timers.advance(by: .milliseconds(250))
        let first = search.completer
        #expect(search.isSearching && !search.hasCompletedSearch)
        first.cancel()
        search.completerDidUpdateResults(first)
        #expect(!search.isSearching && search.hasCompletedSearch && search.suggestions.isEmpty)
        #expect(search.query == "Unlikely place name")

        search.query = "Another place"
        timers.advance(by: .milliseconds(250))
        let second = search.completer
        #expect(first !== second && search.isSearching && !search.hasCompletedSearch)
        search.completer(first, didFailWithError: URLError(.notConnectedToInternet))
        #expect(search.errorMessage == nil && search.isSearching)
        search.completer(second, didFailWithError: URLError(.notConnectedToInternet))
        #expect(!search.isSearching && search.errorMessage?.contains("connection") == true)
        search.retry()
        timers.advance(by: .milliseconds(250))
        #expect(search.query == "Another place" && search.isSearching && search.errorMessage == nil)
        #expect(search.completer !== second)
        search.clear()
        #expect(!search.isSearching && !search.hasCompletedSearch && search.query.isEmpty)
    }

    /// Two petrol stations of one chain can have the same name and the same town under it.
    @Test func theTappedOneOfTwoEqualNamesIsOpened() {
        let shown = [("Shell", "Bengaluru"), ("Shell", "Bengaluru"), ("Café", "")].enumerated().map {
            PlaceSearch.Suggestion(id: $0.offset, title: $0.element.0, subtitle: $0.element.1)
        }
        func index(_ tapped: Int, of now: [(String, String)]) -> Int? { PlaceSearch.index(of: shown[tapped], in: now) }
        let same = [("Shell", "Bengaluru"), ("Shell", "Bengaluru"), ("Café", "")]
        #expect(index(0, of: same) == 0 && index(1, of: same) == 1 && index(2, of: same) == 2)
        #expect(index(2, of: [("Café", "")]) == 0, "newer results may have moved it")
        #expect(index(1, of: [("Shell", "Mysuru")]) == nil)
    }

    @Test func nothingFoundIsNotCalledALostConnection() {
        #expect(PlaceSearch.message(for: MKError(.placemarkNotFound))?.contains("Nothing") == true)
        #expect(PlaceSearch.message(for: MKError(.loadingThrottled))?.contains("connection") == false)
        #expect(PlaceSearch.message(for: URLError(.cancelled)) == nil, "the next text is being searched for already")
        #expect(PlaceSearch.message(for: URLError(.notConnectedToInternet))?.contains("connection") == true)
        #expect(PlaceSearch.message(for: MKError(.serverFailure))?.contains("connection") == true)
    }

    @Test func anOldOrInvalidPositionDoesNotNarrowTheSearch() {
        let now = Date(timeIntervalSince1970: 1_800_000_000)
        func at(_ age: TimeInterval, accuracy: Double = 20, _ latitude: Double = 12.97) -> CLLocation {
            CLLocation(coordinate: .init(latitude: latitude, longitude: 77.59), altitude: 0, horizontalAccuracy: accuracy, verticalAccuracy: -1,
                       timestamp: now.addingTimeInterval(-age))
        }
        #expect(PlaceSearch.region(around: at(60), now: now) != nil && PlaceSearch.region(around: at(6 * 3_600 + 1), now: now) == nil)
        #expect(PlaceSearch.region(around: at(60, accuracy: -1), now: now) == nil && PlaceSearch.region(around: at(60, accuracy: 200_000), now: now) == nil)
        #expect(PlaceSearch.region(around: at(60, 200), now: now) == nil && PlaceSearch.region(around: nil, now: now) == nil)
    }

    @Test func clearingTheTextIsNoFailedSearch() {
        let timers = ManualRideTimers(clock: ManualClock())
        let search = PlaceSearch(timers: timers)
        search.query = "Cubbon Park"
        timers.advance(by: .milliseconds(250))
        search.completer(search.completer, didFailWithError: URLError(.cancelled))
        #expect(search.errorMessage == nil)
        search.retry()
        timers.advance(by: .milliseconds(250))
        search.completer(search.completer, didFailWithError: URLError(.notConnectedToInternet))
        #expect(search.errorMessage != nil)
        search.clear()
        search.completer(search.completer, didFailWithError: MKError(.directionsNotFound))
        #expect(search.errorMessage == nil, "as MapKit answers when its text is emptied")
    }

    @Test func aStretchWithoutFuelIsAnAnswerAndALostConnectionIsNot() {
        #expect(MapKitStopFinder.found(nil, MKError(.placemarkNotFound)) == [])
        #expect(MapKitStopFinder.found([mapItem(named: "Pump")], nil)?.map(\.name) == ["Pump"])
        #expect(MapKitStopFinder.found(nil, URLError(.notConnectedToInternet)) == nil && MapKitStopFinder.found(nil, MKError(.loadingThrottled)) == nil)
    }

    @Test func throttlingStopsTheRemainingRequestsInABatch() {
        let finder = MapKitStopFinder()
        finder.record(MKError(.loadingThrottled))
        let here = Coordinate(latitude: 12, longitude: 77)!
        var answers = 0
        finder.travelSeconds(from: here, to: here, preferences: RoutePreferences()) { if $0 == nil { answers += 1 } }
        #expect(answers == 1)
    }

    @Test func aSilentSearchFreesItsSlotAndIgnoresLateReplies() {
        let timers = ManualRideTimers(clock: ManualClock())
        let line = RequestLine(atOnce: 1)
        var events: [String] = []
        var late: (@MainActor () -> Void)?
        line.timed(timers: timers, expired: { events.append("expired") }) { finish in
            late = { finish { events.append("late") } }
            return { events.append("cancel") }
        }
        line.add { _ in events.append("next"); return {} }
        timers.advance(by: .seconds(15))
        late?()
        #expect(events == ["cancel", "expired", "next"])
    }

    @Test func aDirectionIsNamedWhateverTheBearing() {
        func name(_ bearing: Double) -> String { RouteApproach(metres: 1, bearing: bearing).compass }
        #expect(name(-90) == "west" && name(-1) == "north" && name(359) == "north" && name(765) == "north-east")
        for bearing in [Double.nan, .infinity, -.infinity, 1e300] { #expect(!name(bearing).isEmpty) }
    }

    @Test func beingOnlineFromTheStartIsNoNews() {
        let paths = PathConnectivity(watching: false)
        var news: [Bool] = []
        paths.onChange = { news.append($0) }
        paths.update(true, "en0")
        #expect(news.isEmpty)
        paths.update(true, "pdp_ip0")
        paths.update(true, "pdp_ip0")
        paths.update(false, nil)
        #expect(news == [true, false], "another network, then none")
        let offline = PathConnectivity(watching: false)
        offline.onChange = { news.append($0) }
        offline.update(false, nil)
        #expect(news == [true, false, false] && !offline.isOnline)
    }

    @Test func networkPolicyChangesAreNewsOnTheSameInterface() {
        let paths = PathConnectivity(watching: false)
        var news: [Bool] = []
        paths.onChange = { news.append($0) }
        paths.update(true, "en0", expensive: true)
        paths.update(true, "en0", expensive: true, constrained: true)
        paths.update(true, "en0", expensive: true, constrained: true)
        #expect(news == [true, true] && paths.isConstrained && paths.isExpensive)
        #expect(MobileNetwork.technology(for: "missing", lines: ["other": "LTE"]) == "LTE")
    }

    /// As Apple answered for a pass closed in winter, an island and the open sea.
    @Test func aPlaceWithoutRoadsIsNotANetworkProblem() {
        let reason = "Directions are not available between these locations."
        func failure(_ code: Int?) -> RouteRequestFailure {
            var info: [String: Any] = [NSLocalizedFailureReasonErrorKey: reason]
            info["MKDirectionsErrorCode"] = code
            return MapKitDirectionsClient.failure(NSError(domain: MKErrorDomain, code: Int(MKError.Code.serverFailure.rawValue), userInfo: info))
        }
        for code in [6, 7, 9, 14, 16] { #expect(failure(code) == .unreachable(reason), "\(code)") }
        #expect(failure(nil) == .network && failure(2) == .network, "not at this moment")
        #expect(MapKitDirectionsClient.failure(NSError(domain: MKErrorDomain, code: 1, userInfo: [NSUnderlyingErrorKey: URLError(.timedOut)])) == .network)
    }

    @Test func aRefusedRedirectIsNotReadAsThePlace() throws {
        func end(_ link: String, _ status: Int) throws -> URL? {
            let url = try #require(URL(string: link))
            return LinkExpander.end(of: try #require(HTTPURLResponse(url: url, statusCode: status, httpVersion: nil, headerFields: nil)))
        }
        #expect(try end("https://www.google.com/url?q=https://elsewhere.example/@12.97,77.59", 302) == nil)
        #expect(try end("https://www.google.com/maps/@12.97,77.59,15z", 200) != nil)
        #expect(try end("https://consent.google.com/m?continue=https://www.google.com/maps/@12.97,77.59,15z", 200)?.host == "www.google.com")
        #expect(try end("https://elsewhere.example/@12.97,77.59", 200) == nil)
    }

    /// The page that asks about cookies carries the address it came from, which may be anybody's.
    @Test(arguments: ["https://consent.google.com/m?continue=https://elsewhere.example/@12.97,77.59", "https://consent.google.com/m?hl=en&q=12.97,77.59",
                      "https://CONSENT.google.com/m?continue=http://www.google.com/maps/@12.97,77.59,15z",
                      "https://consent.google.com/m?continue=https://consent.google.com/m?continue=https://elsewhere.example/@12.97,77.59"])
    func aConsentPageIsNeverThePlace(_ link: String) throws {
        let url = try #require(URL(string: link))
        let answer = try #require(HTTPURLResponse(url: url, statusCode: 200, httpVersion: nil, headerFields: nil))
        #expect(LinkExpander.end(of: answer) == nil)
    }

    private func mapItem(named name: String) -> MKMapItem {
        let location = CLLocation(latitude: 12.97, longitude: 77.59)
        let item: MKMapItem
        if #available(iOS 26, macOS 26, *) {
            item = MKMapItem(location: location, address: nil)
        } else {
            item = MKMapItem(placemark: MKPlacemark(coordinate: location.coordinate))
        }
        item.name = name
        return item
    }
}

@MainActor
private final class ScriptedSearch {
    var reply: (@MainActor (MKMapItem?) -> Void)?
    private(set) var cancelCount = 0

    func start(_ reply: @escaping @MainActor (MKMapItem?) -> Void) { self.reply = reply }
    func cancel() { cancelCount += 1 }
}
