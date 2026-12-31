package com.clusternav.android.navigation

import com.clusternav.core.routing.PlannedCandidate
import com.clusternav.core.routing.Twistiness
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

enum class TwistySearchState {
    IDLE,
    SEARCHING,
    NOTHING
}

class RouteStyleCoordinator(
    private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow(TwistySearchState.IDLE)
    val state: StateFlow<TwistySearchState> = _state.asStateFlow()

    private var searchId: UUID? = null
    private var timeoutJob: Job? = null
    private var isActive = false
    private var cancelCallback: (() -> Unit)? = null

    fun search(
        known: List<PlannedCandidate>,
        runQuery: (onDone: (List<PlannedCandidate>?) -> Unit) -> Unit,
        onCancel: () -> Unit = {},
        onComplete: (PlannedCandidate?) -> Unit
    ) {
        cancel()
        val id = UUID.randomUUID()
        searchId = id
        isActive = true
        cancelCallback = onCancel
        _state.value = TwistySearchState.SEARCHING
        timeoutJob = scope.launch {
            delay(SEARCH_TIMEOUT_MS)
            if (isActive && searchId == id) {
                onCancel()
                finish(null, id, onComplete)
            }
        }
        runQuery { found ->
            if (!isActive || searchId != id) return@runQuery
            val winner = found?.let { candidates ->
                val idx = Twistiness.better(
                    candidates.map { it.option.twistiness to it.option.expectedSeconds },
                    known.map { it.option.twistiness to it.option.expectedSeconds }
                )
                idx?.let { candidates[it] }
            }
            finish(winner, id, onComplete)
        }
    }

    fun cancel() {
        val wasActive = isActive
        val cb = cancelCallback
        searchId = null
        timeoutJob?.cancel()
        timeoutJob = null
        isActive = false
        cancelCallback = null
        _state.value = TwistySearchState.IDLE
        if (wasActive) cb?.invoke()
    }

    private fun finish(
        candidate: PlannedCandidate?,
        id: UUID,
        onComplete: (PlannedCandidate?) -> Unit
    ) {
        if (!isActive || searchId != id) return
        timeoutJob?.cancel()
        timeoutJob = null
        isActive = false
        cancelCallback = null
        _state.value = if (candidate == null) TwistySearchState.NOTHING else TwistySearchState.IDLE
        onComplete(candidate)
    }

    companion object {
        const val SEARCH_TIMEOUT_MS = 15_000L
    }
}
