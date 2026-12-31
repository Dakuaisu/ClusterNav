package com.clusternav.android.navigation

import com.clusternav.android.packs.RoutingPackSource
import com.clusternav.android.packs.RoutingTiles
import com.clusternav.core.destinations.Coordinate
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import java.util.concurrent.Executors

sealed class RouterState {
    data object Empty : RouterState()
    data object Idle : RouterState()
    data object Ready : RouterState()
    data class Broken(val code: Int, val detail: String = "") : RouterState()
}

class OnDeviceRouter(
    private val packs: RoutingPackSource,
    private val engine: RawRouteEngine,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
) {
    private val executor = Executors.newSingleThreadExecutor()
    private var openTiles: RoutingTiles? = null

    private val _state = MutableStateFlow<RouterState>(
        if (packs.routingTiles == null) RouterState.Empty else RouterState.Idle
    )
    val state: StateFlow<RouterState> = _state.asStateFlow()

    val canAnswer: Boolean
        get() = _state.value == RouterState.Idle || _state.value == RouterState.Ready

    fun canRoute(origin: Coordinate, destination: Coordinate): Boolean =
        canAnswer && packs.routingTiles != null && packs.routingCovers(origin) && packs.routingCovers(destination)

    fun hasAnyTiles(): Boolean = packs.routingTiles != null

    fun warmUp() {
        if (executor.isShutdown) return
        executor.execute {
            val tiles = packs.routingTiles ?: return@execute
            if (packs.routingTiles != tiles) return@execute
            runCatching { ensureOpenLocked(tiles) }
        }
    }

    fun route(query: DirectionsQuery, callback: (RouteResult<List<PlannedCandidate>>) -> Unit) {
        if (executor.isShutdown || !canAnswer || packs.routingTiles == null) {
            scope.launch {
                yield()
                callback(RouteResult.Failure(RouteRequestFailure.NoOfflineMap))
            }
            return
        }
        val requestJson = OnDeviceRouteRequest.json(query)
        executor.execute {
            val tiles = packs.routingTiles
            val result = if (!canAnswer || tiles == null || !packs.routingCovers(query.origin) || !packs.routingCovers(query.destination)) {
                RouteResult.Failure(RouteRequestFailure.NoOfflineMap)
            } else {
                runRoute(tiles, query, requestJson)
            }
            scope.launch { callback(result) }
        }
    }

    fun changeRoutingTiles(change: () -> Unit, done: () -> Unit) {
        if (executor.isShutdown) return
        executor.execute {
            closeLocked()
            change()
            _state.value = if (packs.routingTiles == null) RouterState.Empty else RouterState.Idle
            scope.launch { done() }
        }
    }

    fun close() {
        if (executor.isShutdown) return
        executor.execute {
            closeLocked()
            if (_state.value == RouterState.Ready) {
                _state.value = if (packs.routingTiles == null) RouterState.Empty else RouterState.Idle
            }
        }
    }

    fun shutdown() {
        if (executor.isShutdown) return
        executor.execute {
            closeLocked()
            _state.value = if (packs.routingTiles == null) RouterState.Empty else RouterState.Idle
        }
        executor.shutdown()
    }

    private fun runRoute(
        tiles: RoutingTiles,
        query: DirectionsQuery,
        requestJson: String
    ): RouteResult<List<PlannedCandidate>> {
        return try {
            if (packs.routingTiles != tiles) {
                return RouteResult.Failure(RouteRequestFailure.NoOfflineMap)
            }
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
            if (packs.routingTiles != tiles) {
                RouteResult.Failure(RouteRequestFailure.NoOfflineMap)
            } else {
                OnDeviceRouteMapper.result(Result.failure(err))
            }
        } catch (e: Throwable) {
            if (packs.routingTiles != tiles) {
                RouteResult.Failure(RouteRequestFailure.NoOfflineMap)
            } else {
                RouteResult.Failure(RouteRequestFailure.Other(e.message ?: "engine error"))
            }
        }
    }

    private fun ensureOpenLocked(tiles: RoutingTiles) {
        if (openTiles == tiles) return
        closeLocked()
        val cacheBytes = (4L * tiles.largestTileBytes).coerceIn(MIN_CACHE_BYTES, MAX_CACHE_BYTES)
        try {
            if (packs.routingTiles != tiles) {
                throw OnDeviceEngineFailure.NotReady()
            }
            engine.open(tiles.directory, cacheBytes)
            for (probe in tiles.probes) {
                if (packs.routingTiles != tiles) {
                    throw OnDeviceEngineFailure.NotReady()
                }
                val probeJson = OnDeviceRouteRequest.json(
                    DirectionsQuery(origin = probe.from, destination = probe.to)
                )
                val probeRaw = engine.route(probeJson)
                val probeResult = OnDeviceRouteMapper.result(Result.success(probeRaw))
                if (probeResult is RouteResult.Failure) {
                    throw OnDeviceEngineFailure.Engine(-1, probeResult.error.userMessage)
                }
            }
        } catch (err: Throwable) {
            closeLocked()
            if (packs.routingTiles != tiles) {
                _state.value = if (packs.routingTiles == null) RouterState.Empty else RouterState.Idle
                throw OnDeviceEngineFailure.NotReady()
            }
            val code = (err as? OnDeviceEngineFailure.Engine)?.code ?: -1
            val detail = err.message.orEmpty()
            _state.value = RouterState.Broken(code, detail)
            throw if (err is OnDeviceEngineFailure) err else OnDeviceEngineFailure.Engine(code, detail)
        }
        openTiles = tiles
        _state.value = RouterState.Ready
    }

    private fun closeLocked() {
        engine.close()
        openTiles = null
    }

    companion object {
        const val MIN_CACHE_BYTES = 200_000_000L
        const val MAX_CACHE_BYTES = 400_000_000L
    }
}
