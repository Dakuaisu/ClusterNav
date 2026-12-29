import Foundation
import RideCore
import Testing
@testable import ClusterNav

@MainActor
struct OnDeviceRouterTests {
    private let engine = FakeRouteEngine()
    private let packs = FakePacks()
    private let router: OnDeviceRouter

    init() { router = OnDeviceRouter(engine: engine, packs: packs, executor: .immediate) }

    /// "ok", or why not.
    private func ask() -> String {
        var said = "nothing"
        router.route("{}", transform: { result in
            switch result {
            case .success: "ok"
            case .failure(let failure): "\(failure)"
            }
        }, completion: { said = $0 })
        return said
    }

    @Test func nothingIsOpenedUntilARouteIsAskedFor() {
        #expect(router.state == .idle && router.canAnswer && engine.events.isEmpty)
        #expect(ask() == "ok" && router.state == .ready)
        let events = engine.events
        router.warmUp()
        #expect(engine.events == events, "it is warm")
    }

    @Test func theEngineIsCheckedWithAKnownRouteBeforeItIsTrusted() {
        _ = ask()
        _ = ask()
        #expect(engine.events == ["open one 200", "check", "route", "route"], "opened and checked once")
    }

    @Test func aFailedCheckLeavesThePhoneUnableToAnswer() {
        engine.check = .failure(.engine(code: 171))
        #expect(ask() == "notReady" && router.state == .broken(code: 171) && !router.canAnswer)
        #expect(engine.events == ["open one 200", "check", "close"])
        #expect(ask() == "notReady" && engine.events.count == 3, "not tried again with the same tiles")
        engine.check = .success("{}")
        packs.routingTiles = FakePacks.tiles("two")
        router.changeTiles({}, completion: {})
        #expect(router.state == .idle && ask() == "ok")
    }

    @Test func anEngineThatFindsNoWayIsStillReady() {
        engine.answer = .failure(.engine(code: 442))
        #expect(ask() == "engine(code: 442)" && router.state == .ready)
    }

    @Test func aChangeOfTilesClosesTheEngineAndOpensItAfresh() {
        _ = ask()
        var told = false
        router.changeTiles({ [engine] in engine.note("change") }, completion: { [packs] in
            packs.routingTiles = FakePacks.tiles("two", largest: 90_000_000)
            told = true
        })
        #expect(told && router.state == .idle)
        #expect(ask() == "ok")
        #expect(engine.events == ["open one 200", "check", "route", "close", "change", "open two 360", "check", "route"])
    }

    /// Whatever is asked while tiles are moved gets its answer from the new ones.
    @Test func aRouteAskedForDuringAChangeWaitsForIt() {
        var said: [String] = []
        router.changeTiles({}, completion: { [router, packs] in
            router.route("{}", transform: { _ in "answered" }, completion: { said.append($0) })
            #expect(said.isEmpty)
            packs.routingTiles = FakePacks.tiles("two")
        })
        #expect(said == ["answered"] && engine.events.first == "open two 200")
    }

    @Test func withoutTilesNothingCanBeAnswered() {
        let empty = OnDeviceRouter(engine: engine, packs: NoRoutingPacks(), executor: .immediate)
        let here = packs.routingTiles!.probe.from
        #expect(empty.state == .empty && !empty.canAnswer && !empty.covers(here, here))
        var failed = false
        empty.route("{}", transform: { $0 == .failure(.notReady) }, completion: { failed = $0 })
        empty.warmUp()
        empty.release()
        #expect(failed && engine.events.isEmpty)
        packs.routingTiles = nil
        router.changeTiles({}, completion: {})
        #expect(router.state == .empty, "the last map was removed")
    }

    @Test func coverageNeedsBothEndsInsideInstalledMaps() {
        let inside = Coordinate(latitude: 12.97, longitude: 77.59)!, outside = Coordinate(latitude: 28.6, longitude: 77.2)!
        packs.reach = { $0.latitude < 20 }
        #expect(router.covers(inside, inside) && !router.covers(inside, outside) && !router.covers(outside, inside))
        engine.check = .failure(.engine(code: -1))
        router.warmUp()
        #expect(!router.covers(inside, inside), "tiles that can't be used cover nothing")
    }

    @Test func releasingCostsOnlyTheNextOpen() {
        router.release()
        #expect(engine.events.isEmpty)
        router.warmUp()
        router.release()
        #expect(router.state == .idle && router.canAnswer && ask() == "ok")
        #expect(engine.events == ["open one 200", "check", "close", "open one 200", "check", "route"])
    }

    @Test func theCacheHoldsTheLargestTileAndIsBounded() {
        #expect([0, 6_000_000, 90_000_000, 300_000_000].map { FakePacks.tiles("x", largest: $0).cacheBytes } == [200_000_000, 200_000_000, 360_000_000, 400_000_000])
    }

    @Test func engineWorkNeverRunsOnTheMainThread() async {
        let live = OnDeviceRouter(engine: engine, packs: packs)
        let onMain = await withCheckedContinuation { done in
            live.route("{}", transform: { _ in Thread.isMainThread }, completion: { done.resume(returning: $0) })
        }
        await withCheckedContinuation { done in live.changeTiles({ [engine] in engine.note("change") }, completion: { done.resume() }) }
        #expect(!onMain && !engine.wasOnTheMainThread && engine.events == ["open one 200", "check", "route", "close", "change"])
    }
}
