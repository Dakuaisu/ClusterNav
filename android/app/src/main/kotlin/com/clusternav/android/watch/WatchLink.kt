package com.clusternav.android.watch

import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.watch.WatchEvent
import com.clusternav.core.watch.WatchOkay
import com.clusternav.core.watch.WatchSnapshot

interface WatchLink {
    val isReachable: Boolean
    var onOkay: ((WatchOkay) -> Unit)?
    var onReachabilityChanged: ((Boolean) -> Unit)?
        get() = null
        set(_) {}
    fun start() {}
    fun update(snapshot: WatchSnapshot)
    fun update(snapshot: WatchSnapshot, urgent: Boolean) = update(snapshot)
    fun sendSnapshot(snapshot: WatchSnapshot) {}
    fun send(event: WatchEvent)
    fun deliverOkay(okay: WatchOkay) {
        onOkay?.invoke(okay)
    }
}

class NoOpWatchLink : WatchLink {
    override val isReachable: Boolean = false
    override var onOkay: ((WatchOkay) -> Unit)? = null
    override fun update(snapshot: WatchSnapshot) = Unit
    override fun send(event: WatchEvent) = Unit
}

object WatchManeuverSymbols {
    fun symbolFor(maneuver: Maneuver): String = when (maneuver) {
        Maneuver.STRAIGHT -> "arrow.up"
        Maneuver.TURN_LEFT, Maneuver.SHARP_LEFT, Maneuver.KEEP_LEFT, Maneuver.FORK_LEFT, Maneuver.RAMP_LEFT ->
            "arrow.turn.up.left"
        Maneuver.SLIGHT_LEFT -> "arrow.up.left"
        Maneuver.TURN_RIGHT, Maneuver.SHARP_RIGHT, Maneuver.KEEP_RIGHT, Maneuver.FORK_RIGHT, Maneuver.RAMP_RIGHT ->
            "arrow.turn.up.right"
        Maneuver.SLIGHT_RIGHT -> "arrow.up.right"
        Maneuver.U_TURN_LEFT -> "arrow.uturn.left"
        Maneuver.U_TURN_RIGHT -> "arrow.uturn.right"
        Maneuver.MERGE -> "arrow.triangle.merge"
        Maneuver.ROUNDABOUT_CLOCKWISE, Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE ->
            "arrow.triangle.turn.up.right.circle"
        Maneuver.FERRY, Maneuver.FERRY_TRAIN -> "ferry"
        Maneuver.ARRIVAL -> "flag.checkered"
        Maneuver.UNSUPPORTED -> "arrow.up"
    }
}
