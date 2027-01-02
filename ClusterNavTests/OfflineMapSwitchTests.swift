import Foundation
import RideCore
import Testing
import UIKit
@testable import ClusterNav

@MainActor
private final class FakeMapPacks: MapPackSource {
    var onMapPacksChange: (() -> Void)?
    var found: (Coordinate) -> OfflineMapPack?
    init(_ found: @escaping (Coordinate) -> OfflineMapPack?) { self.found = found }
    func mapPack(covering place: Coordinate) -> OfflineMapPack? { found(place) }
}

@MainActor
private final class FakeSurface: OfflineMapSurface {
    let view = UIView()
    var onLongPress: ((Coordinate) -> Void)?
    var onRiderMovedMap: (() -> Void)?
    var onFailure: (() -> Void)?
    var onAppearanceChange: ((Bool) -> Void)?
    var scenes: [OfflineMapScene] = []
    var styles: [String]
    var takesStyles = true
    init(_ style: String) { styles = [style] }
    func show(_ scene: OfflineMapScene) { scenes.append(scene) }
    func setStyle(_ json: String) -> Bool {
        styles.append(json)
        return takesStyles
    }
}

@MainActor
struct OfflineMapSwitchTests {
    private final class World {
        var online = false
        var inBackground = false
        var makes = true
        var surfaces: [FakeSurface] = []
    }

    private let world = World()
    private let timers = ManualRideTimers(clock: ManualClock())
    private let packs: FakeMapPacks
    private let controller: OfflineMapController
    private let inside = Coordinate(latitude: 12.97, longitude: 77.59)!, nextDoor = Coordinate(latitude: 12.97, longitude: 77.80)!, outside = Coordinate(latitude: 28.6, longitude: 77.2)!

    init() throws {
        let one = OfflineMapPack(id: "one", fileURL: try Fixtures.pack("zz-20260101.pmtiles")), two = OfflineMapPack(id: "two", fileURL: try Fixtures.pack("zy-20260101.pmtiles"))
        packs = FakeMapPacks { $0.latitude > 20 ? nil : $0.longitude < 77.75 ? one : two }
        controller = OfflineMapController(packs: packs, timers: timers, isOnline: { [world] in world.online }, makeSurface: { [world] style in
            guard world.makes else { return nil }
            let surface = FakeSurface(style)
            world.surfaces.append(surface)
            return surface
        })
        controller.isInBackground = { [world] in world.inBackground }
    }

    private func rider(at place: Coordinate?) {
        var scene = OfflineMapScene()
        scene.rider = place.map { .init(at: $0, course: nil) }
        controller.show(scene)
    }

    @Test func onlineTheAppleMapStays() {
        world.online = true
        controller.rideMapAppeared()
        rider(at: inside)
        #expect(!controller.isShown && world.surfaces.isEmpty && !controller.wouldShow)
    }

    @Test func offlineInsideAPackTheOfflineMapIsShown() throws {
        var told: [Bool] = []
        controller.onShownChange = { told.append($0) }
        controller.rideMapAppeared()
        rider(at: inside)
        let surface = try #require(world.surfaces.first)
        #expect(controller.isShown && controller.hostView === surface.view && told == [true] && surface.scenes.last?.rider?.at == inside)
        let first = try Fixtures.pack("zz-20260101.pmtiles"), second = try Fixtures.pack("zy-20260101.pmtiles")
        #expect(surface.styles[0].contains("zz-20260101.pmtiles") && controller.hasOpened(first) && !controller.hasOpened(second))
        rider(at: inside)
        #expect(world.surfaces.count == 1 && surface.styles.count == 1, "made once")
        rider(at: nextDoor)
        #expect(controller.isShown && surface.styles.count == 2 && surface.styles[1].contains("zy-20260101.pmtiles"), "into another pack: that one at once")
    }

    @Test func offlineOutsideEveryPackTheAppleMapStays() {
        controller.rideMapAppeared()
        rider(at: outside)
        #expect(!controller.isShown && world.surfaces.isEmpty)
        #expect(controller.unavailable == .coverage)
    }

    @Test func withoutAPositionTheAppleMapStays() {
        controller.rideMapAppeared()
        rider(at: nil)
        #expect(!controller.isShown)
        #expect(controller.unavailable == .position)
        rider(at: inside)
        #expect(controller.isShown && controller.unavailable == nil)
    }

    @Test func aMovedMapIsNotFollowingUntilItsSceneReturnsToTheRider() {
        var scene = OfflineMapScene()
        scene.framing = .free
        controller.show(scene)
        #expect(controller.mapNotFollowing)
        scene.framing = .rider
        controller.show(scene)
        #expect(!controller.mapNotFollowing)
    }

    @Test func aPositionThatIsNoLongerFreshStillChoosesTheMap() {
        controller.rideMapAppeared()
        var scene = OfflineMapScene()
        scene.place = inside
        controller.show(scene)
        #expect(controller.isShown)
        rider(at: outside)
        timers.advance(by: .seconds(4))
        #expect(!controller.isShown)
    }

    @Test func aHiddenMapWaitsUntilItIsVisibleBeforeChangingBack() {
        controller.rideMapAppeared()
        rider(at: inside)
        world.online = true
        controller.connectivityChanged()
        controller.rideMapDisappeared()
        timers.advance(by: .seconds(5))
        #expect(controller.isShown)
        controller.rideMapAppeared()
        timers.advance(by: .seconds(4))
        #expect(!controller.isShown)
    }

    @Test func appleMapComesBackThreeSecondsAfterTheConnection() {
        controller.rideMapAppeared()
        rider(at: inside)
        world.online = true
        controller.connectivityChanged()
        timers.advance(by: .seconds(2))
        #expect(controller.isShown)
        timers.advance(by: .seconds(2))
        #expect(!controller.isShown)
        timers.advance(by: .seconds(61))
        world.online = false
        controller.connectivityChanged()
        world.online = true
        controller.connectivityChanged()
        timers.advance(by: .seconds(4))
        #expect(!controller.isShown, "the signal had been good for a minute")
    }

    /// With a weak signal the two would take turns.
    @Test func withAWeakSignalTheOfflineMapStaysHalfAMinute() {
        controller.rideMapAppeared()
        rider(at: inside)
        world.online = true
        controller.connectivityChanged()
        timers.advance(by: .seconds(4))
        world.online = false
        controller.connectivityChanged()
        #expect(controller.isShown)
        world.online = true
        controller.connectivityChanged()
        timers.advance(by: .seconds(20))
        world.online = false
        controller.connectivityChanged()
        timers.advance(by: .seconds(60))
        #expect(controller.isShown, "gone again after 20 seconds")
        world.online = true
        controller.connectivityChanged()
        timers.advance(by: .seconds(15))
        rider(at: inside)
        timers.advance(by: .seconds(14))
        #expect(controller.isShown, "29 seconds")
        timers.advance(by: .seconds(2))
        #expect(!controller.isShown)
        world.online = false
        controller.connectivityChanged()
        #expect(controller.isShown && world.surfaces.count == 1, "the map is kept for the next time")
    }

    @Test func leavingThePackBringsTheAppleMapBack() {
        controller.rideMapAppeared()
        rider(at: inside)
        rider(at: outside)
        timers.advance(by: .seconds(2))
        #expect(controller.isShown)
        timers.advance(by: .seconds(2))
        #expect(!controller.isShown)
    }

    @Test func noMapIsMadeBeforeTheRideMapIsOnScreen() {
        rider(at: inside)
        #expect(world.surfaces.isEmpty && !controller.isShown && controller.wouldShow)
        controller.rideMapAppeared()
        #expect(controller.isShown)
        controller.rideMapDisappeared()
        world.online = true
        controller.connectivityChanged()
        timers.advance(by: .seconds(60))
        #expect(controller.isShown, "nothing changes behind another tab")
        controller.rideMapAppeared()
        timers.advance(by: .seconds(31))
        #expect(!controller.isShown)
    }

    @Test func noMapIsMadeInTheBackground() {
        world.inBackground = true
        controller.rideMapAppeared()
        rider(at: inside)
        #expect(world.surfaces.isEmpty && !controller.isShown)
        world.inBackground = false
        controller.evaluate()
        #expect(controller.isShown)
    }

    @Test func aMapThatCannotBeMadeLeavesTheAppleMap() {
        world.makes = false
        controller.rideMapAppeared()
        rider(at: inside)
        #expect(!controller.isShown && controller.hostView == nil && !controller.wouldShow)
        #expect(controller.unavailable == .unreadable)
    }

    /// The library draws nothing for one and says nothing, so the file is looked at first.
    @Test func aPackThatFailedIsNotTriedAgainUntilThePacksChange() throws {
        let broken = FileManager.default.temporaryDirectory.appending(path: "broken-\(UUID()).pmtiles")
        try Data("not a map".utf8).write(to: broken)
        let good = packs.found
        var asked = 0
        packs.found = { _ in asked += 1; return OfflineMapPack(id: "broken", fileURL: broken) }
        controller.rideMapAppeared()
        rider(at: inside)
        rider(at: inside)
        #expect(!controller.isShown && world.surfaces.isEmpty && asked > 1)
        packs.found = good
        packs.onMapPacksChange?()
        #expect(controller.isShown)
        let surface = try #require(world.surfaces.first)
        surface.onFailure?()
        #expect(!controller.isShown && controller.hostView == nil, "it failed later on")
        rider(at: inside)
        #expect(!controller.isShown)
        rider(at: nextDoor)
        #expect(controller.isShown && world.surfaces.count == 2, "the pack next door is still good")
    }

    @Test func theMapFollowsTheAppearance() throws {
        controller.rideMapAppeared()
        rider(at: inside)
        let surface = try #require(world.surfaces.first), first = surface.styles[0].contains("ride-dark")
        surface.onAppearanceChange?(!first)
        #expect(surface.styles.count == 2 && surface.styles[1].contains("ride-dark") == !first)
        surface.onAppearanceChange?(!first)
        #expect(surface.styles.count == 2, "nothing new")
        surface.takesStyles = false
        surface.onAppearanceChange?(first)
        #expect(!controller.isShown)
    }

    // MARK: In the app

    /// On a route from `source`, without signal, inside a pack, on the Ride tab.
    private func riding(on source: RouteSource) -> (RideHarness, FakeMapPacks) {
        let packs = packs, h = RideHarness(onDeviceRouter: OnDeviceRouter(engine: FakeRouteEngine(), packs: FakePacks(), executor: .immediate), mapPacks: packs, makeMapSurface: { FakeSurface($0) })
        var held = FakeDirections.route(from: h.spy.origin)
        held.option.source = source
        h.spy.heldRoute = held
        h.model.isInBackground = { false }
        h.startRide()
        h.emit()
        h.wait()
        h.emit()
        return (h, packs)
    }

    private func scene(_ h: RideHarness, withheld: Bool) {
        var scene = OfflineMapScene()
        scene.rider = .init(at: h.office, course: nil)
        scene.lineWithheld = withheld
        h.spy.onOfflineSceneChange?(scene)
    }

    @Test func losingSignalOnAnAppleRouteAsksThePhonesRouterOnce() {
        let (h, _) = riding(on: .apple), before = h.spy.requests.count
        h.model.offlineMap.rideMapAppeared()
        scene(h, withheld: true)
        #expect(h.spy.requests.count == before)
        h.connectivity.set(false)
        #expect(h.model.offlineMap.isShown && h.spy.requests.count == before + 1 && h.spy.requests.last?.reason == .manual)
        h.spy.pendingReroute?(.failure(.noRoute))
        h.wait(20)
        #expect(h.spy.requests.count == before + 1, "it isn't asked again by itself")
    }

    /// The signal went before the map could come up, so losing it was no reason to ask yet.
    @Test func ridingIntoAPackWithoutSignalAsksThePhonesRouter() {
        let (h, packs) = riding(on: .apple), before = h.spy.requests.count, all = packs.found
        packs.found = { _ in nil }
        h.model.offlineMap.rideMapAppeared()
        h.connectivity.set(false)
        scene(h, withheld: true)
        #expect(!h.model.offlineMap.isShown && h.spy.requests.count == before)
        packs.found = all
        scene(h, withheld: true)
        #expect(h.model.offlineMap.isShown && h.spy.requests.count == before + 1 && h.spy.requests.last?.reason == .manual)
    }

    @Test func aRouteThePhoneMadeIsLeftAlone() {
        let (h, _) = riding(on: .onDevice), before = h.spy.requests.count
        h.model.offlineMap.rideMapAppeared()
        h.connectivity.set(false)
        scene(h, withheld: false)
        #expect(h.model.offlineMap.isShown && h.spy.requests.count == before)
    }

    @Test func theHintSaysWhenARouteIsNotDrawn() {
        let (h, _) = riding(on: .apple)
        #expect(RideMap.hint(for: h.model) == nil)
        h.model.offlineMap.rideMapAppeared()
        h.connectivity.set(false)
        scene(h, withheld: true)
        #expect(RideMap.hint(for: h.model) == "Apple route - not drawn on the offline map")
        #expect(RideMap.hint(for: h.model, groupActive: true) == "Apple route - not drawn on the offline map")
        scene(h, withheld: false)
        #expect(RideMap.hint(for: h.model) == nil)
    }

    @Test func reCentringGoesToTheMapThatIsUp() {
        let (h, _) = riding(on: .onDevice)
        h.model.recenterMap()
        #expect(h.spy.recentres == 1 && h.spy.offlineRecentres == 0)
        h.model.offlineMap.rideMapAppeared()
        h.connectivity.set(false)
        scene(h, withheld: false)
        h.model.recenterMap()
        h.model.handlebar.keyboard(HandlebarEvent(.key("c"), .press(.short)))
        #expect(h.spy.recentres == 1 && h.spy.offlineRecentres == 2)
    }

    /// Two of them: the map would only be deleted by the next launch otherwise.
    @Test func aMapThatIsDrawnIsNotDeletedUnderTheLibrary() throws {
        let transfers = FakePackTransfers(), list = URL(string: "https://packs.example.org/v1/catalog.json")!
        let store = OfflinePackStore(directory: TestStorage.directory(), defaults: UserDefaults(suiteName: UUID().uuidString)!, transfers: transfers, work: .immediate,
                                     fetch: { _, answer in answer(try? Data(contentsOf: Fixtures.pack("catalog.json"))) })
        let connectivity = FakeConnectivity(), spy = SpyProvider()
        let model = AppModel(configuration: AppConfiguration(navigationProvider: .apple, googleAPIKey: nil, liveNavigationAuthorized: false, provenStatusProfile: nil),
                             defaults: UserDefaults(suiteName: UUID().uuidString)!, provider: spy, dependencies: .virtual(timers, connectivity: connectivity, packs: store, makeMapSurface: { FakeSurface($0) }))
        model.isInBackground = { false }
        store.catalogueAddress = list
        store.refreshCatalogue()
        _ = store.download("zz")
        model.offlineMap.rideMapAppeared()
        connectivity.set(false)
        var scene = OfflineMapScene()
        scene.rider = .init(at: inside, course: nil)
        spy.onOfflineSceneChange?(scene)
        #expect(!model.offlineMap.isShown)
        try transfers.deliver("zz-20260101.pmtiles")
        #expect(model.offlineMap.isShown, "as soon as it is installed")
        let file = try #require(store.installedMap(covering: inside)?.file)
        store.remove("zz")
        #expect(FileManager.default.fileExists(atPath: file.path) && model.offlineMap.isShown, "for a moment it is still drawn")
        timers.advance(by: .seconds(31))
        #expect(!model.offlineMap.isShown)
    }
}
