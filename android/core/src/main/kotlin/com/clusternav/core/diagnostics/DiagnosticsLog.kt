package com.clusternav.core.diagnostics

import com.clusternav.core.domain.BikeLinkFailure
import com.clusternav.core.domain.BikeLinkState
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.NavigationFailure
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.link.ClusterWriteEvent
import com.clusternav.core.session.ClearReason
import com.clusternav.core.session.DashboardIntent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Instant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

enum class RouteRequestDenial {
    PROVIDER_DISABLED,
    REQUEST_IN_FLIGHT,
    TOO_SOON,
    DAILY_LIMIT_REACHED,
    MONTHLY_LIMIT_REACHED,
    INVALID_DESTINATION_COUNT
}

class DiagnosticsLog(val capacity: Int = 500) {
    sealed class Event {
        data class AppLaunched(val live: Boolean) : Event()
        data class NavState(val state: NavigationState) : Event()
        data class Dashboard(val summary: DashboardSummary) : Event()
        data class Link(val summary: LinkSummary) : Event()
        data class Write(val summary: WriteSummary) : Event()
        data class RouteRequest(val summary: RouteRequestSummary) : Event()
        data class Permission(val summary: PermissionSummary) : Event()
        data class GpsGap(val seconds: Int) : Event()
        data class Estimate(val on: Boolean) : Event()
        data class Group(val summary: GroupLinkSummary) : Event()
        data class Network(val online: Boolean) : Event()
        data class Heat(val hot: Boolean) : Event()
        data class SlowWrite(val milliseconds: Int) : Event()
    }

    sealed class GroupLinkSummary {
        data object Connecting : GroupLinkSummary()
        data object Online : GroupLinkSummary()
        data object Offline : GroupLinkSummary()
        data class Closed(val code: Int?) : GroupLinkSummary()
    }

    enum class DashboardSummary(val raw: String) {
        GUIDANCE("guidance"),
        CLEARED_NO_SESSION("clearedNoSession"),
        CLEARED_NOT_GUIDING("clearedNotGuiding"),
        CLEARED_NO_STEP("clearedNoStep"),
        CLEARED_UNSUPPORTED("clearedUnsupported"),
        CLEARED_MISSING_PROGRESS("clearedMissingProgress"),
        CLEARED_STALE("clearedStale"),
        CLEARED_INVALID("clearedInvalid");

        companion object {
            fun from(intent: DashboardIntent): DashboardSummary = when (intent) {
                is DashboardIntent.Guidance, is DashboardIntent.Display -> GUIDANCE
                is DashboardIntent.Clear -> when (intent.reason) {
                    ClearReason.NoSession -> CLEARED_NO_SESSION
                    is ClearReason.NotGuiding -> CLEARED_NOT_GUIDING
                    ClearReason.NoStep -> CLEARED_NO_STEP
                    ClearReason.UnsupportedManeuver -> CLEARED_UNSUPPORTED
                    ClearReason.MissingProgress -> CLEARED_MISSING_PROGRESS
                    ClearReason.Stale -> CLEARED_STALE
                    is ClearReason.InvalidValues -> CLEARED_INVALID
                }
            }
        }
    }

    enum class LinkSummary(val raw: String) {
        UNAVAILABLE("unavailable"),
        IDLE("idle"),
        SCANNING("scanning"),
        CONNECTING("connecting"),
        DISCOVERING("discovering"),
        READY("ready"),
        RECONNECTING("reconnecting"),
        FAILED_SERVICE_NOT_FOUND("failedServiceNotFound"),
        FAILED_CHARACTERISTIC("failedCharacteristic"),
        FAILED_WRITE_LENGTH("failedWriteLength"),
        FAILED_TIMEOUT("failedTimeout"),
        GAVE_UP("gaveUp");

        companion object {
            fun from(state: BikeLinkState): LinkSummary = when (state) {
                is BikeLinkState.Unavailable -> UNAVAILABLE
                BikeLinkState.Idle -> IDLE
                BikeLinkState.Scanning -> SCANNING
                BikeLinkState.Connecting -> CONNECTING
                BikeLinkState.Discovering, is BikeLinkState.NeedsCode, BikeLinkState.CheckingCode, BikeLinkState.NeedsModel -> DISCOVERING
                is BikeLinkState.Ready -> READY
                is BikeLinkState.Reconnecting -> RECONNECTING
                is BikeLinkState.Failed -> when (state.failure) {
                    BikeLinkFailure.ServiceNotFound -> FAILED_SERVICE_NOT_FOUND
                    is BikeLinkFailure.CharacteristicNotFound, is BikeLinkFailure.CharacteristicNotWritable,
                    is BikeLinkFailure.Refused -> FAILED_CHARACTERISTIC
                    is BikeLinkFailure.WriteLengthTooSmall -> FAILED_WRITE_LENGTH
                    BikeLinkFailure.ConnectTimeout -> FAILED_TIMEOUT
                    is BikeLinkFailure.GaveUp -> GAVE_UP
                }
            }
        }
    }

    enum class WriteSummary(val raw: String) {
        REJECTED_TOO_LARGE("rejectedTooLarge"),
        FAILED("failed"),
        TIMED_OUT("timedOut"),
        CLEAR_ACKNOWLEDGED("clearAcknowledged"),
        CLEAR_HANDED_OFF("clearHandedOff"),
        UNHEALTHY("unhealthy");

        companion object {
            fun from(event: ClusterWriteEvent): WriteSummary = when (event) {
                is ClusterWriteEvent.RejectedTooLarge -> REJECTED_TOO_LARGE
                is ClusterWriteEvent.Failed -> FAILED
                is ClusterWriteEvent.TimedOut -> TIMED_OUT
                ClusterWriteEvent.ClearAcknowledged -> CLEAR_ACKNOWLEDGED
                ClusterWriteEvent.ClearHandedOff -> CLEAR_HANDED_OFF
                is ClusterWriteEvent.Unhealthy -> UNHEALTHY
            }
        }
    }

    enum class RouteRequestSummary(val raw: String) {
        AUTHORIZED("authorized"),
        DENIED_DISABLED("deniedDisabled"),
        DENIED_IN_FLIGHT("deniedInFlight"),
        DENIED_TOO_SOON("deniedTooSoon"),
        DENIED_LIMIT("deniedLimit"),
        DENIED_INVALID("deniedInvalid"),
        SUCCEEDED("succeeded"),
        FAILED_NO_ROUTE("failedNoRoute"),
        FAILED_NETWORK("failedNetwork"),
        FAILED_QUOTA("failedQuota"),
        FAILED_KEY("failedKey"),
        FAILED_OTHER("failedOther"),
        CANCELLED("cancelled");

        companion object {
            fun from(denial: RouteRequestDenial): RouteRequestSummary = when (denial) {
                RouteRequestDenial.PROVIDER_DISABLED -> DENIED_DISABLED
                RouteRequestDenial.REQUEST_IN_FLIGHT -> DENIED_IN_FLIGHT
                RouteRequestDenial.TOO_SOON -> DENIED_TOO_SOON
                RouteRequestDenial.DAILY_LIMIT_REACHED, RouteRequestDenial.MONTHLY_LIMIT_REACHED -> DENIED_LIMIT
                RouteRequestDenial.INVALID_DESTINATION_COUNT -> DENIED_INVALID
            }
        }
    }

    enum class PermissionSummary(val raw: String) {
        BLUETOOTH_DENIED("bluetoothDenied"),
        LOCATION_DENIED("locationDenied"),
        LOCATION_WHEN_IN_USE("locationWhenInUse"),
        LOCATION_ALWAYS("locationAlways")
    }

    data class Entry(val offset: Duration, val event: Event)

    private val lock = Any()
    private val list = ArrayList<Entry>()
    private var writeCount = 0
    private var writeTotalMs = 0L
    private var writeSlowestMs = 0
    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    val entries: List<Entry>
        get() = synchronized(lock) { list.toList() }

    fun recordWrite(milliseconds: Int, at: MonotonicInstant) {
        val slow = synchronized(lock) {
            writeCount += 1
            writeTotalMs += milliseconds
            if (milliseconds > writeSlowestMs) writeSlowestMs = milliseconds
            milliseconds >= SLOW_WRITE_MS
        }
        if (slow) record(Event.SlowWrite(milliseconds), at)
    }

    fun record(event: Event, at: MonotonicInstant) {
        if (capacity <= 0) return
        val appended = synchronized(lock) {
            if (list.lastOrNull()?.event == event) return@synchronized false
            list.add(Entry(at.offset, event))
            if (list.size > capacity) {
                list.subList(0, list.size - capacity).clear()
            }
            true
        }
        if (appended) {
            synchronized(lock) { _revision.value += 1L }
        }
    }

    fun removeAll() {
        synchronized(lock) {
            list.clear()
            writeCount = 0
            writeTotalMs = 0L
            writeSlowestMs = 0
            _revision.value += 1L
        }
    }

    fun export(
        appVersion: String,
        sdkVersion: String?,
        osVersion: String,
        openedAtEpochMs: Long? = null
    ): String {
        val snapshot: List<Entry>
        val count: Int
        val totalMs: Long
        val slowestMs: Int
        synchronized(lock) {
            snapshot = list.toList()
            count = writeCount
            totalMs = writeTotalMs
            slowestMs = writeSlowestMs
        }
        val lines = ArrayList<String>()
        lines.add("ClusterNav diagnostics")
        lines.add("app $appVersion")
        lines.add("os $osVersion")
        lines.add("navigation sdk ${sdkVersion ?: "not initialised"}")
        lines.add("events ${snapshot.size} (capacity $capacity)")
        if (openedAtEpochMs != null) {
            lines.add("+0ms is ${Instant.ofEpochMilli(openedAtEpochMs)}")
        }
        if (count > 0) {
            lines.add("bike answers $count, average ${totalMs / count} ms, slowest $slowestMs ms")
        }
        lines.add("")
        val counts = sortedMapOf<String, Int>()
        for (entry in snapshot) {
            val cat = category(entry.event)
            counts[cat] = (counts[cat] ?: 0) + 1
        }
        for ((cat, catCount) in counts) lines.add("count $cat $catCount")
        lines.add("")
        for (entry in snapshot) {
            val ms = entry.offset.inWholeMilliseconds
            lines.add("+${ms}ms ${describe(entry.event)}")
        }
        return lines.joinToString("\n") + "\n"
    }

    companion object {
        const val SLOW_WRITE_MS = 500

        internal fun category(event: Event): String = when (event) {
            is Event.AppLaunched -> "app"
            is Event.NavState -> "navigation"
            is Event.Dashboard -> "dashboard"
            is Event.Link -> "link"
            is Event.Write -> "write"
            is Event.RouteRequest -> "route"
            is Event.Permission -> "permission"
            is Event.GpsGap -> "gps gap"
            is Event.Estimate -> "estimate"
            is Event.Group -> "group"
            is Event.Network -> "network"
            is Event.Heat -> "heat"
            is Event.SlowWrite -> "slow write"
        }

        internal fun describe(event: Event): String = when (event) {
            is Event.AppLaunched -> "app launched mode=${if (event.live) "live" else "simulation"}"
            is Event.NavState -> "navigation ${describeState(event.state)}"
            is Event.Dashboard -> "dashboard ${event.summary.raw}"
            is Event.Link -> "link ${event.summary.raw}"
            is Event.Write -> "write ${event.summary.raw}"
            is Event.RouteRequest -> "route ${event.summary.raw}"
            is Event.Permission -> "permission ${event.summary.raw}"
            is Event.GpsGap -> "gps gap ${event.seconds} s"
            is Event.Estimate -> "estimate ${if (event.on) "started" else "ended"}"
            is Event.Group -> when (val s = event.summary) {
                GroupLinkSummary.Connecting -> "group connecting"
                GroupLinkSummary.Online -> "group online"
                GroupLinkSummary.Offline -> "group offline"
                is GroupLinkSummary.Closed -> "group closed code=${s.code ?: "none"}"
            }
            is Event.Network -> "network ${if (event.online) "online" else "offline"}"
            is Event.Heat -> "phone ${if (event.hot) "hot" else "cooled down"}"
            is Event.SlowWrite -> "bike answered after ${event.milliseconds} ms"
        }

        private fun describeState(state: NavigationState): String = when (state) {
            NavigationState.Idle -> "idle"
            NavigationState.Preview -> "preview"
            NavigationState.Active -> "active"
            NavigationState.Rerouting -> "rerouting"
            NavigationState.NoLocation -> "noLocation"
            NavigationState.Arrived -> "arrived"
            NavigationState.Stopped -> "stopped"
            is NavigationState.Failed -> when (state.failure) {
                NavigationFailure.LocationPermissionDenied -> "failed.locationDenied"
                NavigationFailure.TravelModeUnsupported -> "failed.travelModeUnsupported"
                is NavigationFailure.RouteUnavailable -> "failed.routeUnavailable"
                is NavigationFailure.ProviderDisabled -> "failed.providerDisabled"
            }
        }
    }
}
