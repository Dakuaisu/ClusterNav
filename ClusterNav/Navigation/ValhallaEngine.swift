#if canImport(Valhalla) && canImport(ValhallaConfigModels)
import Foundation
import Valhalla
import ValhallaConfigModels

/// The Valhalla library, and the only file that imports it. Unchecked, because its one engine is only ever touched on the
/// queue of `OnDeviceRouter`.
///
/// A tile archive is never set: when one exists that can't be mapped into memory, the library ends the process, and no
/// Swift code can catch that. Nor is an address for tiles, so the library never uses the network.
final class ValhallaEngine: RawRouteEngine, @unchecked Sendable {
    private var engine: Valhalla?

    func open(tileDirectory: URL, cacheBytes: Int) throws {
        dispatchPrecondition(condition: .notOnQueue(.main))
        close()
        try Self.translated {
            var config = try ValhallaConfig(tilesDir: tileDirectory)
            config.mjolnir?.tileExtract = nil
            config.mjolnir?.trafficExtract = nil
            config.mjolnir?.tileUrl = nil
            config.mjolnir?.maxCacheSize = cacheBytes
            config.mjolnir?.useLruMemCache = true
            config.mjolnir?.lruMemCacheHardControl = true
            // Metres in a straight line. The library's own limit is 500 km.
            config.serviceLimits?.motorcycle?.maxDistance = 5_000_000
            // Less memory held ready, and given back after a long route.
            config.thor?.maxReservedLabelsCountBidirAstar = 250_000
            config.thor?.clearReservedMemory = true
            engine = try Valhalla(config)
        }
        Self.keepOutOfBackups()
    }

    func route(_ request: String) throws -> String {
        dispatchPrecondition(condition: .notOnQueue(.main))
        guard let engine else { throw OnDeviceEngineFailure.notReady }
        return try Self.translated { try engine.route(rawRequest: request) }
    }

    func close() {
        dispatchPrecondition(condition: .notOnQueue(.main))
        engine?.close()
        engine = nil
    }

    private static func translated<T>(_ call: () throws -> T) throws -> T {
        do {
            return try call()
        } catch ValhallaError.valhallaError(let code, _) {
            throw OnDeviceEngineFailure.engine(code: code)
        } catch {
            throw OnDeviceEngineFailure.engine(code: -1)
        }
    }

    /// The library writes these two by itself, and makes them again when they are gone.
    private static func keepOutOfBackups() {
        let written = [URL.applicationSupportDirectory.appending(path: "valhalla-config.json"), URL.libraryDirectory.appending(path: "tzdata")]
        for var url in written where FileManager.default.fileExists(atPath: url.path) {
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            try? url.setResourceValues(values)
        }
    }
}
#endif
