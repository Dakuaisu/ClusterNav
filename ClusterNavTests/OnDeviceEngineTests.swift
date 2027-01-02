import Foundation
import RideCore
import Testing
@testable import ClusterNav

/// The real engine, on the simulator, with the tiles of Gozo. One at a time: the library keeps one settings file.
@MainActor
@Suite(.serialized)
struct OnDeviceEngineTests {
    private nonisolated static let isThere = OnDeviceEngineFactory.make() != nil

    private struct Setup {
        let router: OnDeviceRouter
        let packs: FakePacks
        let tiles: URL
    }

    private func setup(_ folder: URL? = nil) throws -> Setup {
        let engine = try #require(OnDeviceEngineFactory.make()), tiles = try folder ?? Fixtures.routingTiles()
        let packs = FakePacks(RoutingTiles(directory: tiles, buildID: "gozo", probe: RouteProbe(from: Self.place(36.0282, 14.2905), to: Self.place(36.0300, 14.2795)),
                                           largestTileBytes: 1_500_000))
        return Setup(router: OnDeviceRouter(engine: engine, packs: packs), packs: packs, tiles: tiles)
    }

    private static func place(_ latitude: Double, _ longitude: Double) -> Coordinate { Coordinate(latitude: latitude, longitude: longitude)! }

    private func route(_ router: OnDeviceRouter, to destination: Coordinate = place(36.0378, 14.2945), avoiding: [BlockedRoad] = []) async -> Result<[PlannedCandidate], RouteRequestFailure> {
        let query = DirectionsQuery(origin: Self.place(36.0440, 14.2395), destination: destination, avoidTolls: false, avoidHighways: false, alternatives: false, avoiding: avoiding)
        let client = OnDeviceDirectionsClient(router: router)
        return await withCheckedContinuation { done in client.calculate(query) { [client] in _ = client; done.resume(returning: $0) } }
    }

    @Test func theDefaultBuildCanRouteOnThePhone() { #expect(Self.isThere) }

    @Test(.enabled(if: isThere)) func aRealRouteComesBackAndCanBeGuided() async throws {
        let setup = try setup()
        defer { try? FileManager.default.removeItem(at: setup.tiles) }
        let found = try #require(try await route(setup.router).get().first)
        #expect(setup.router.state == .ready && found.option.source == .onDevice && (5_000..<7_000).contains(found.option.distanceMetres))
        let steps = RouteRehearsal.steps(for: found.route)
        #expect(GuidanceEngine(route: found.route, session: SessionID(), generation: RouteGeneration(0)) != nil && steps.last?.maneuver == .arrival)
        #expect(steps.contains { $0.roundaboutExit != nil } && !steps.contains { $0.maneuver == .unsupported })
    }

    @Test(.enabled(if: isThere)) func aBlockedRoadIsKeptAwayFrom() async throws {
        let setup = try setup()
        defer { try? FileManager.default.removeItem(at: setup.tiles) }
        let first = try #require(try await route(setup.router).get().first), line = try #require(RouteLine(points: first.line))
        let blocked = try #require(BlockedRoad(on: line, from: line.length / 2, metres: 500, speed: 0))
        let round = try #require(try await route(setup.router, avoiding: [blocked]).get().first)
        #expect(blocked.isUsed(by: first.line) && !blocked.isUsed(by: round.line))
    }

    @Test(.enabled(if: isThere)) func aPlaceWithNoRoadNearIsUnreachable() async throws {
        let setup = try setup()
        defer { try? FileManager.default.removeItem(at: setup.tiles) }
        // More than 35 km off: anything nearer is moved to the nearest road.
        guard case .failure(let failure) = await route(setup.router, to: Self.place(34.5, 14.4)) else { Issue.record("a road was found"); return }
        #expect(failure == .unreachable("The offline map has no road near the start or the end of this trip."), "\(failure)")
        #expect(setup.router.state == .ready)
    }

    @Test(.enabled(if: isThere)) func anEmptyTileDirectoryFailsTheCheck() async throws {
        let empty = TestStorage.directory(), setup = try setup(empty)
        guard case .failure(.noOfflineMap) = await route(setup.router) else { Issue.record("an answer from nothing"); return }
        #expect(setup.router.state == .broken(code: 171), "\(setup.router.state)")
    }

    @Test(.enabled(if: isThere)) func afterTilesAreTakenAwayAndPutBackRoutesWorkAgain() async throws {
        let setup = try setup(), aside = setup.tiles.appendingPathExtension("aside"), tiles = setup.tiles, had = setup.packs.routingTiles
        defer { [tiles, aside].forEach { try? FileManager.default.removeItem(at: $0) } }
        #expect(!(try await route(setup.router).get()).isEmpty)
        func change(_ now: RoutingTiles?, _ move: @escaping @Sendable () -> Void) async {
            await withCheckedContinuation { done in
                setup.router.changeTiles(move) {
                    setup.packs.routingTiles = now
                    done.resume()
                }
            }
        }
        await change(nil) { try? FileManager.default.moveItem(at: tiles, to: aside) }
        guard case .failure(.noOfflineMap) = await route(setup.router) else { Issue.record("an answer without tiles"); return }
        #expect(setup.router.state == .empty)
        await change(had) { try? FileManager.default.moveItem(at: aside, to: tiles) }
        #expect(!(try await route(setup.router).get()).isEmpty)
    }

    /// An archive that can't be mapped would end the app, and an address would have the library use the network.
    @Test(.enabled(if: isThere)) func theConfigNamesNoArchiveAndNoAddress() async throws {
        let setup = try setup()
        defer { try? FileManager.default.removeItem(at: setup.tiles) }
        _ = await route(setup.router)
        let config = try #require(try JSONSerialization.jsonObject(with: Data(contentsOf: .applicationSupportDirectory.appending(path: "valhalla-config.json"))) as? NSDictionary)
        let mjolnir = try #require(config["mjolnir"] as? NSDictionary)
        for key in ["tile_extract", "traffic_extract", "tile_url"] { #expect(mjolnir[key] == nil, "\(key): \(String(describing: mjolnir[key]))") }
        #expect(mjolnir["tile_dir"] as? String == setup.tiles.path && mjolnir["max_cache_size"] as? Int == 200_000_000)
        #expect(config.value(forKeyPath: "service_limits.motorcycle.max_distance") as? Double == 5_000_000)
        #expect(config.value(forKeyPath: "thor.max_reserved_labels_count_bidir_astar") as? Int == 250_000)
    }

    @Test(.enabled(if: isThere)) func theLibrarysOwnFilesStayOutOfBackups() async throws {
        let setup = try setup()
        defer { try? FileManager.default.removeItem(at: setup.tiles) }
        _ = await route(setup.router)
        for url in [URL.applicationSupportDirectory.appending(path: "valhalla-config.json"), .libraryDirectory.appending(path: "tzdata")] {
            #expect(try url.resourceValues(forKeys: [.isExcludedFromBackupKey]).isExcludedFromBackup == true, "\(url.lastPathComponent)")
        }
    }
}
