package com.clusternav.android.navigation

import com.clusternav.android.packs.RoutingPackSource
import com.clusternav.android.packs.RoutingTiles
import com.clusternav.core.routing.DirectionsQuery
import com.clusternav.core.routing.OnDeviceEngineFailure
import com.clusternav.core.routing.OnDeviceRouteMapper
import com.clusternav.core.routing.OnDeviceRouteRequest
import com.clusternav.core.routing.PlannedCandidate
import com.clusternav.core.routing.RouteRequestFailure
import com.clusternav.core.routing.RouteResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

class OnDeviceRouter(
    private val packs: RoutingPackSource,
    private val engine: RawRouteEngine,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
) {
    private val executor = Executors.newSingleThreadExecutor()
    private var openBuildId: String? = null
    private var openDirectoryPath: String? = null

    fun canRoute(origin: com.clusternav.core.destinations.Coordinate, destination: com.clusternav.core.destinations.Coordinate): Boolean =
        packs.routingTiles != null && packs.routingCovers(origin) && packs.routingCovers(destination)

    fun hasAnyTiles(): Boolean = packs.routingTiles != null

    fun route(query: DirectionsQuery, callback: (RouteResult<List<PlannedCandidate>>) -> Unit) {
        val tiles = packs.routingTiles
        if (tiles == null || !packs.routingCovers(query.origin) || !packs.routingCovers(query.destination)) {
            callback(RouteResult.Failure(RouteRequestFailure.NoOfflineMap))
            return
        }
        val requestJson = OnDeviceRouteRequest.json(query)
        executor.execute {
            val result = runRoute(tiles, query, requestJson)
            scope.launch { callback(result) }
        }
    }

    fun changeRoutingTiles(change: () -> Unit, done: () -> Unit) {
        executor.execute {
            closeLocked()
            change()
            scope.launch { done() }
        }
    }

    fun close() {
        executor.execute { closeLocked() }
    }

    private fun runRoute(
        tiles: RoutingTiles,
        query: DirectionsQuery,
        requestJson: String
    ): RouteResult<List<PlannedCandidate>> {
        return try {
            ensureOpenLocked(tiles)
            val raw = engine.route(requestJson)
            val mapped = OnDeviceRouteMapper.result(Result.success(raw))
            if (mapped is RouteResult.Success && query.avoiding.isNotEmpty()) {
                val clear = mapped.value.filter { cand -> query.avoiding.none { it.isUsedBy(cand.line) } }
                if (clear.isNotEmpty()) {
                    RouteResult.Success(clear)
                } else {
                    RouteResult.Failure(RouteRequestFailure.Blocked)
                }
            } else {
                mapped
            }
        } catch (err: OnDeviceEngineFailure) {
            OnDeviceRouteMapper.result(Result.failure(err))
        } catch (e: Throwable) {
            RouteResult.Failure(RouteRequestFailure.Other(e.message ?: "engine error"))
        }
    }

    private fun ensureOpenLocked(tiles: RoutingTiles) {
        if (openBuildId == tiles.buildId && openDirectoryPath == tiles.directory.absolutePath) return
        closeLocked()
        val cacheBytes = (4L * tiles.largestTileBytes).coerceIn(MIN_CACHE_BYTES, MAX_CACHE_BYTES)
        engine.open(tiles.directory, cacheBytes)
        openBuildId = tiles.buildId
        openDirectoryPath = tiles.directory.absolutePath
        // Self-check probe verifies the loose tile directory responds before handing routes to the rider.
        val probeJson = OnDeviceRouteRequest.json(
            DirectionsQuery(origin = tiles.probe.from, destination = tiles.probe.to)
        )
        try {
            engine.route(probeJson)
        } catch (_: Exception) {
        }
    }

    private fun closeLocked() {
        engine.close()
        openBuildId = null
        openDirectoryPath = null
    }

    companion object {
        const val MIN_CACHE_BYTES = 200_000_000L
        const val MAX_CACHE_BYTES = 400_000_000L
    }
}
