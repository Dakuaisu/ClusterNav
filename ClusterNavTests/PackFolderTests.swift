import Foundation
import RideCore
import Testing
@testable import ClusterNav

struct PackFolderTests {
    private let folder = PackFolder(storage: TestStorage.directory())
    private let shared = TileArchive.Tile(path: "0/002/314.gph", bytes: 1)
    private let extra = TileArchive.Tile(path: "1/036/977.gph", bytes: 1)

    private func stage(_ tile: TileArchive.Tile, for region: String) throws {
        let path = folder.staging(region, "build").appending(path: tile.path)
        try folder.make(path.deletingLastPathComponent())
        try Data([1]).write(to: path)
    }

    @Test(arguments: [Data([255]), Data("broken".utf8)])
    func anUnreadableNeighbourPreventsRemoval(_ badList: Data) throws {
        try stage(shared, for: "a")
        try folder.install([shared], of: "a", "build")
        try badList.write(to: folder.list("b", "build"))
        folder.remove("a", "build")
        #expect(folder.readList("a", "build") != nil)
        #expect(PackFolder.size(folder.tiles("build").appending(path: shared.path)) == 1)
        #expect(PackFolder.size(folder.list("b", "build")) == badList.count)
    }

    @Test func aFailedInstallRollsBackOnlyItsOwnTiles() throws {
        try stage(shared, for: "a")
        try folder.install([shared], of: "a", "build")
        try stage(extra, for: "b")
        let missing = TileArchive.Tile(path: "1/036/978.gph", bytes: 1)
        #expect(throws: (any Error).self) { try folder.install([shared, extra, missing], of: "b", "build") }
        #expect(PackFolder.size(folder.tiles("build").appending(path: shared.path)) == 1)
        #expect(PackFolder.size(folder.tiles("build").appending(path: extra.path)) == nil)
        #expect(!FileManager.default.fileExists(atPath: folder.staging("b", "build").path))
    }
}
