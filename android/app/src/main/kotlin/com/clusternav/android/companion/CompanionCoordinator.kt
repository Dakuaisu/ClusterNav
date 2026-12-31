package com.clusternav.android.companion

import com.clusternav.core.companion.CompanionCall
import com.clusternav.core.companion.CompanionCrashAlert
import com.clusternav.core.companion.CompanionFeed
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.guidance.SharpBend
import com.clusternav.core.weather.WeatherHazard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

class CompanionCoordinator {
    private val feed = CompanionFeed()
    private val _state = MutableStateFlow(CompanionFeed.State())
    val state: StateFlow<CompanionFeed.State> = _state.asStateFlow()

    var onEvents: ((List<CompanionFeed.Event>) -> Unit)? = null
    private val stateObservers = LinkedHashMap<UUID, (CompanionFeed.State) -> Unit>()
    private val eventObservers = LinkedHashMap<UUID, (List<CompanionFeed.Event>) -> Unit>()

    fun update(
        session: SessionId?,
        generation: RouteGeneration,
        snapshot: NavigationSnapshot?,
        now: MonotonicInstant,
        eligible: Boolean,
        bend: SharpBend?,
        calls: List<CompanionCall>,
        weather: List<WeatherHazard>,
        crash: CompanionCrashAlert? = null
    ) {
        val events = feed.update(
            session = session,
            generation = generation,
            snapshot = snapshot,
            now = now,
            eligible = eligible,
            bend = bend,
            calls = calls,
            weather = weather,
            crash = crash
        )
        _state.value = feed.state
        publishState()
        publishEvents(events)
    }

    fun end() {
        val events = feed.end()
        _state.value = feed.state
        publishState()
        publishEvents(events)
    }

    fun observeState(observer: (CompanionFeed.State) -> Unit): UUID {
        val id = UUID.randomUUID()
        stateObservers[id] = observer
        return id
    }

    fun removeStateObserver(id: UUID) {
        stateObservers.remove(id)
    }

    fun observeEvents(observer: (List<CompanionFeed.Event>) -> Unit): UUID {
        val id = UUID.randomUUID()
        eventObservers[id] = observer
        return id
    }

    fun removeEventObserver(id: UUID) {
        eventObservers.remove(id)
    }

    private fun publishState() {
        val current = _state.value
        stateObservers.values.toList().forEach { it(current) }
    }

    private fun publishEvents(events: List<CompanionFeed.Event>) {
        if (events.isEmpty()) return
        onEvents?.invoke(events)
        eventObservers.values.toList().forEach { it(events) }
    }
}
