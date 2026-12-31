package com.clusternav.android.watch

import com.clusternav.android.companion.CompanionCoordinator
import com.clusternav.android.safety.CrashIncident
import com.clusternav.android.safety.CrashIncidentPhase
import com.clusternav.android.ui.ride.formatDistance
import com.clusternav.core.companion.CompanionFeed
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.RideClock
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.session.RideHealthEvaluator
import com.clusternav.core.watch.WatchCue
import com.clusternav.core.watch.WatchCrash
import com.clusternav.core.watch.WatchEvent
import com.clusternav.core.watch.WatchOkay
import com.clusternav.core.watch.WatchScope
import com.clusternav.core.watch.WatchSnapshot
import java.util.UUID

class WatchCoordinator(
    private val companion: CompanionCoordinator,
    private val clock: RideClock,
    private val currentIncident: () -> CrashIncident?,
    private val acknowledgeCrash: (UUID) -> Unit,
    private val link: WatchLink
) {
    private val stream = UUID.randomUUID().toString()
    private var revision: Long = 0L
    private var latest: WatchSnapshot? = null

    init {
        companion.observeState { publish(it) }
        companion.observeEvents { send(it) }
        link.onOkay = { acknowledge(it) }
        publish(companion.state.value)
    }

    private fun publish(state: CompanionFeed.State) {
        val now = clock.now
        val wallMs = clock.wallNowMs
        val scope = state.session?.let {
            WatchScope(
                session = it.raw.toString(),
                generation = state.generation?.value ?: 0
            )
        }
        val navigation = state.navigation
        val expiryMs = navigation?.measurementAt?.let { measuredAt ->
            val remainingMs = (measuredAt + RideHealthEvaluator.MAX_MEASUREMENT_AGE - now)
                .inWholeMilliseconds
                .coerceAtLeast(0L)
            wallMs + remainingMs
        }
        val arrived = navigation?.state == NavigationState.Arrived
        val symbol = if (arrived) {
            WatchManeuverSymbols.symbolFor(Maneuver.ARRIVAL)
        } else {
            navigation?.step?.let { WatchManeuverSymbols.symbolFor(it.maneuver) }
        }
        val distance = if (arrived) {
            "Arrived"
        } else {
            navigation?.step?.let { formatDistance(it.distanceMetres) }
        }
        val incident = currentIncident()?.let { inc ->
            if (!inc.rehearsal && state.crash?.id == inc.id) {
                val deadlineMs = if (inc.phase == CrashIncidentPhase.COUNTDOWN) {
                    wallMs + (inc.deadline - now).inWholeMilliseconds.coerceAtLeast(0L)
                } else {
                    null
                }
                WatchCrash(id = inc.id.toString(), deadlineMs = deadlineMs)
            } else {
                null
            }
        }
        revision += 1L
        val snapshot = WatchSnapshot(
            stream = stream,
            revision = revision,
            capturedAtMs = wallMs,
            scope = scope,
            symbol = symbol,
            distance = distance,
            guidanceExpiresAtMs = expiryMs,
            crash = incident,
            confirmedArrival = if (arrived) true else null
        )
        latest = snapshot
        link.update(snapshot)
    }

    private fun send(events: List<CompanionFeed.Event>) {
        if (!link.isReachable) return
        val current = latest ?: return
        for (event in events) {
            if (event is CompanionFeed.Event.NewStep) {
                link.sendSnapshot(current)
            } else {
                val cue = cueFor(event) ?: continue
                link.send(
                    WatchEvent(
                        id = UUID.randomUUID().toString(),
                        sentAtMs = clock.wallNowMs,
                        snapshot = current,
                        cue = cue
                    )
                )
            }
        }
    }

    private fun acknowledge(okay: WatchOkay) {
        if (!okay.isFresh(clock.wallNowMs)) return
        val incident = currentIncident() ?: return
        if (incident.rehearsal || incident.id.toString() != okay.incident) return
        acknowledgeCrash(incident.id)
    }

    companion object {
        fun cueFor(event: CompanionFeed.Event): WatchCue? = when (event) {
            is CompanionFeed.Event.NewStep -> null
            is CompanionFeed.Event.Approach -> when (event.step.maneuver) {
                Maneuver.TURN_LEFT, Maneuver.SHARP_LEFT, Maneuver.SLIGHT_LEFT,
                Maneuver.KEEP_LEFT, Maneuver.FORK_LEFT, Maneuver.RAMP_LEFT, Maneuver.U_TURN_LEFT ->
                    WatchCue.LEFT
                Maneuver.TURN_RIGHT, Maneuver.SHARP_RIGHT, Maneuver.SLIGHT_RIGHT,
                Maneuver.KEEP_RIGHT, Maneuver.FORK_RIGHT, Maneuver.RAMP_RIGHT, Maneuver.U_TURN_RIGHT ->
                    WatchCue.RIGHT
                Maneuver.ARRIVAL -> WatchCue.MANEUVER
                Maneuver.STRAIGHT, Maneuver.MERGE, Maneuver.ROUNDABOUT_CLOCKWISE,
                Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE, Maneuver.FERRY, Maneuver.FERRY_TRAIN,
                Maneuver.UNSUPPORTED -> WatchCue.MANEUVER
            }
            is CompanionFeed.Event.SharpBendAlert -> WatchCue.SHARP_BEND
            is CompanionFeed.Event.GroupSOS -> WatchCue.GROUP_SOS
            is CompanionFeed.Event.Weather -> WatchCue.WEATHER
            is CompanionFeed.Event.Crash -> WatchCue.CRASH
            is CompanionFeed.Event.DistanceMilestone -> WatchCue.DISTANCE
            CompanionFeed.Event.Arrival -> WatchCue.ARRIVAL
            CompanionFeed.Event.Stopped -> WatchCue.STOPPED
        }
    }
}
