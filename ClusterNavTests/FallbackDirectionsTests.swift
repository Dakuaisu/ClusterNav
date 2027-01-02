import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct FallbackDirectionsTests {
    private typealias Answer = Result<[PlannedCandidate], RouteRequestFailure>

    /// What the phone knows at the moment.
    private final class Phone {
        var isOnline = true
        var canAnswer = true
        var covers = true
    }

    /// Everything a calculation has answered. It keeps the client, as the provider does.
    private final class Heard {
        var answers: [Answer] = []
        let client: FallbackDirectionsClient
        init(_ client: FallbackDirectionsClient) { self.client = client }
    }

    private let timers = ManualRideTimers(clock: ManualClock())
    private let apple = FakeDirections()
    private let local = FakeDirections()
    private let phone = Phone()
    private let origin = Coordinate(latitude: 12.97, longitude: 77.59)!

    private func client(_ mode: FallbackDirectionsClient.Mode = .onFailure) -> FallbackDirectionsClient {
        FallbackDirectionsClient(online: apple, onDevice: local, mode: mode, timers: timers, isOnline: { [phone] in phone.isOnline },
                                 canAnswer: { [phone] in phone.canAnswer }, covers: { [phone] _ in phone.covers })
    }

    private func ask(_ client: FallbackDirectionsClient) -> Heard {
        let heard = Heard(client)
        client.calculate(DirectionsQuery(origin: origin, destination: FakeDirections.point(origin, x: 900, y: 900), avoidTolls: false, avoidHighways: false,
                                         alternatives: true)) { heard.answers.append($0) }
        return heard
    }

    private func route(_ source: RouteSource) -> Answer {
        var candidate = FakeDirections.route(from: origin)
        candidate.option.source = source
        return .success([candidate])
    }

    private func said(_ heard: Heard) -> [String] {
        heard.answers.map { answer in
            switch answer {
            case .success(let found): found.first?.option.source?.rawValue ?? "?"
            case .failure(let failure): "\(failure)"
            }
        }
    }

    private var asked: [Int] { [apple.queries.count, local.queries.count] }

    @Test func withAConnectionApplesAnswerIsUsed() {
        let heard = ask(client())
        #expect(asked == [1, 0])
        timers.advance(by: .seconds(4))
        apple.answer(route(.apple))
        timers.advance(by: .seconds(60))
        #expect(said(heard) == ["apple"] && asked == [1, 0], "and the phone isn't asked afterwards")
    }

    @Test func withoutAConnectionTheRouteIsFoundOnThePhone() {
        phone.isOnline = false
        let heard = ask(client())
        #expect(asked == [0, 1])
        local.answer(route(.onDevice))
        #expect(said(heard) == ["onDevice"])
        let refused = ask(client())
        local.answer(.failure(.noRoute))
        #expect(said(refused) == ["noRoute"], "its own reason, because nobody else was asked")
    }

    @Test func withoutAConnectionOrACoveringMapTheFailureSaysSo() {
        (phone.isOnline, phone.covers) = (false, false)
        #expect(said(ask(client())) == ["noOfflineMap"] && asked == [0, 0])
    }

    @Test func withNoOfflineMapsOnlyAnOnlineRequestAsksApple() {
        phone.canAnswer = false
        for isOnline in [true, false] {
            phone.isOnline = isOnline
            let heard = ask(client())
            timers.advance(by: .seconds(30))
            #expect(apple.isWaiting == isOnline)
            if isOnline { apple.answer(.failure(.network)) }
            #expect(said(heard) == ["network"])
        }
        #expect(asked == [1, 0])
    }

    @Test func aNetworkFailureFallsBackToThePhone() {
        let heard = ask(client())
        apple.answer(.failure(.network))
        #expect(heard.answers.isEmpty && asked == [1, 1])
        local.answer(route(.onDevice))
        timers.advance(by: .seconds(30))
        #expect(said(heard) == ["onDevice"] && asked == [1, 1])
    }

    @Test func aDetourAfterFallbackDoesNotSpendAnotherAppleRequest() throws {
        let client = client(), heard = ask(client)
        apple.answer(.failure(.throttled))
        local.answer(route(.onDevice))
        var detour = try #require(apple.queries.first)
        detour.localOnly = client.usedPhone
        client.calculate(detour) { heard.answers.append($0) }
        local.answer(route(.onDevice))
        #expect(asked == [1, 2] && said(heard) == ["onDevice", "onDevice"])
    }

    @Test(arguments: [RouteRequestFailure.throttled, .timedOut]) func aTemporaryRefusalOnlyAsksThePhone(_ failure: RouteRequestFailure) {
        let heard = ask(client())
        apple.answer(.failure(failure))
        timers.advance(by: .seconds(6))
        #expect(asked == [1, 1])
        if local.isWaiting { local.answer(route(.onDevice)) }
        #expect(said(heard) == ["onDevice"])
    }

    @Test(arguments: [RouteRequestFailure.noRoute, .unreachable("closed"), .other("x")]) func anyOtherRefusalFromAppleStands(_ failure: RouteRequestFailure) {
        let heard = ask(client())
        apple.answer(.failure(failure))
        #expect(said(heard) == ["\(failure)"] && asked == [1, 0])
    }

    @Test func aSlowAnswerFallsBackAfterFiveSeconds() {
        let heard = ask(client())
        timers.advance(by: .milliseconds(4_900))
        #expect(asked == [1, 0])
        timers.advance(by: .milliseconds(200))
        #expect(asked == [1, 1] && !apple.isWaiting, "Apple's late answer is no longer wanted")
        local.answer(route(.onDevice))
        #expect(said(heard) == ["onDevice"])
    }

    @Test func aSlowAnswerIsWaitedForWhenNoMapCoversTheTrip() {
        phone.covers = false
        let heard = ask(client())
        timers.advance(by: .seconds(20))
        #expect(asked == [1, 0] && apple.isWaiting)
        apple.answer(route(.apple))
        #expect(said(heard) == ["apple"])
    }

    @Test func aLocalFailureIsNotBlamedOnTheNetwork() {
        let heard = ask(client())
        apple.answer(.failure(.network))
        local.answer(.failure(.noOfflineMap))
        #expect(said(heard) == ["noOfflineMap"])
    }

    @Test func aCancelledCalculationNeverAnswers() {
        for falls in [false, true] {
            let client = client(), heard = ask(client)
            if falls { timers.advance(by: .seconds(6)) }
            client.cancel()
            #expect(!apple.isWaiting && !local.isWaiting)
            timers.advance(by: .seconds(30))
            #expect(heard.answers.isEmpty)
        }
        #expect(asked == [2, 1], "nor does it go on asking")
    }

    @Test func aNewCalculationDropsTheOneBefore() {
        let client = client(), first = ask(client)
        timers.advance(by: .seconds(3))
        let second = ask(client)
        timers.advance(by: .seconds(3))
        #expect(asked == [2, 0], "the second has its own five seconds")
        apple.answer(route(.apple))
        #expect(first.answers.isEmpty && said(second) == ["apple"])
    }

    /// Its question is about traffic, which the phone knows nothing of.
    @Test func theCheckClientWaitsForApple() {
        let client = client(.offlineOnly), heard = ask(client)
        timers.advance(by: .seconds(30))
        apple.answer(.failure(.network))
        #expect(said(heard) == ["network"] && asked == [1, 0])
        phone.isOnline = false
        _ = ask(client)
        #expect(asked == [1, 1], "a twistier road can be looked for without a connection")
    }
}
