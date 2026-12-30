package com.clusternav.core.routing

import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.RideClock
import kotlinx.serialization.Serializable
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

data class RouteRequestLimits(
    val perDay: Int = 20,
    val perMonth: Int = 600
)

sealed class RouteRequestPolicy {
    data class Disabled(val reason: String) : RouteRequestPolicy()
    data class Metered(val limits: RouteRequestLimits = RouteRequestLimits()) : RouteRequestPolicy()
    data object Unmetered : RouteRequestPolicy()
}

@Serializable
data class UsageCounters(
    val dayKey: String,
    val dayCount: Int,
    val monthKey: String,
    val monthCount: Int
)

interface UsageCounterStore {
    fun load(): UsageCounters?
    fun save(counters: UsageCounters)
}

class InMemoryUsageCounterStore(initial: UsageCounters? = null) : UsageCounterStore {
    var saved: UsageCounters? = initial
        private set

    override fun load(): UsageCounters? = saved
    override fun save(counters: UsageCounters) {
        saved = counters
    }
}

sealed class RouteRequestDenial {
    data class ProviderDisabled(val reason: String) : RouteRequestDenial()
    data object RequestInFlight : RouteRequestDenial()
    data object TooSoon : RouteRequestDenial()
    data object InvalidDestinationCount : RouteRequestDenial()
    data class DailyLimitReached(val limit: Int) : RouteRequestDenial()
    data class MonthlyLimitReached(val limit: Int) : RouteRequestDenial()
}

data class RouteTicket(
    val id: UUID = UUID.randomUUID(),
    val destinationCount: Int
)

data class RouteUsage(
    val dayCount: Int,
    val monthCount: Int,
    val limits: RouteRequestLimits?,
    val dayResetsAtMs: Long,
    val monthResetsAtMs: Long
)

sealed class RouteAuthorization {
    data class Authorized(val ticket: RouteTicket) : RouteAuthorization()
    data class Denied(val reason: RouteRequestDenial) : RouteAuthorization()
}

/**
 * The only path to a route request. Counts destinations before dispatch, allows a single
 * request in flight, debounces repeats, and never retries on its own.
 */
class RouteRequestGate(
    policy: RouteRequestPolicy,
    private val store: UsageCounterStore,
    private val clock: RideClock,
    private val timeZone: TimeZone = TimeZone.getDefault(),
    private val debounce: Duration = 2.seconds
) {
    var policy: RouteRequestPolicy = policy
        private set

    var inFlight: RouteTicket? = null
        private set

    private var lastAuthorizedAt: MonotonicInstant? = null

    fun update(policy: RouteRequestPolicy) {
        this.policy = policy
    }

    val cooldown: Duration
        get() {
            val last = lastAuthorizedAt ?: return Duration.ZERO
            val remaining = debounce - (clock.now - last)
            return if (remaining > Duration.ZERO) remaining else Duration.ZERO
        }

    fun authorize(destinationCount: Int): RouteAuthorization {
        val currentPolicy = policy
        if (currentPolicy is RouteRequestPolicy.Disabled) {
            return RouteAuthorization.Denied(RouteRequestDenial.ProviderDisabled(currentPolicy.reason))
        }
        if (destinationCount < 1) {
            return RouteAuthorization.Denied(RouteRequestDenial.InvalidDestinationCount)
        }
        if (inFlight != null) {
            return RouteAuthorization.Denied(RouteRequestDenial.RequestInFlight)
        }
        val last = lastAuthorizedAt
        if (last != null && (clock.now - last) < debounce) {
            return RouteAuthorization.Denied(RouteRequestDenial.TooSoon)
        }
        if (currentPolicy is RouteRequestPolicy.Metered) {
            val limits = currentPolicy.limits
            val counters = currentCounters()
            if (destinationCount > limits.perDay - counters.dayCount) {
                return RouteAuthorization.Denied(RouteRequestDenial.DailyLimitReached(limits.perDay))
            }
            if (destinationCount > limits.perMonth - counters.monthCount) {
                return RouteAuthorization.Denied(RouteRequestDenial.MonthlyLimitReached(limits.perMonth))
            }
            store.save(
                counters.copy(
                    dayCount = counters.dayCount + destinationCount,
                    monthCount = counters.monthCount + destinationCount
                )
            )
        }
        val ticket = RouteTicket(destinationCount = destinationCount)
        inFlight = ticket
        lastAuthorizedAt = clock.now
        return RouteAuthorization.Authorized(ticket)
    }

    fun finish(ticket: RouteTicket) {
        if (inFlight == ticket) inFlight = null
    }

    val usage: RouteUsage
        get() {
            val counters = currentCounters()
            val nowMs = clock.wallNowMs
            val dayStart = Calendar.getInstance(timeZone).apply {
                timeInMillis = nowMs
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val nextDayMs = (dayStart.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, 1) }.timeInMillis
            val nextMonthMs = (dayStart.clone() as Calendar).apply {
                set(Calendar.DAY_OF_MONTH, 1)
                add(Calendar.MONTH, 1)
            }.timeInMillis
            val limits = (policy as? RouteRequestPolicy.Metered)?.limits
            return RouteUsage(
                dayCount = counters.dayCount,
                monthCount = counters.monthCount,
                limits = limits,
                dayResetsAtMs = nextDayMs,
                monthResetsAtMs = nextMonthMs
            )
        }

    private fun currentCounters(): UsageCounters {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = clock.wallNowMs }
        val year = cal.get(Calendar.YEAR)
        val month = cal.get(Calendar.MONTH) + 1
        val day = cal.get(Calendar.DAY_OF_MONTH)
        val monthKey = String.format(Locale.ROOT, "%04d-%02d", year, month)
        val dayKey = String.format(Locale.ROOT, "%04d-%02d-%02d", year, month, day)
        val loaded = store.load() ?: UsageCounters(dayKey, 0, monthKey, 0)
        var dayCount = maxOf(loaded.dayCount, 0)
        var monthCount = maxOf(loaded.monthCount, 0)
        var mKey = loaded.monthKey
        var dKey = loaded.dayKey
        if (mKey != monthKey) {
            mKey = monthKey
            monthCount = 0
        }
        if (dKey != dayKey) {
            dKey = dayKey
            dayCount = 0
        }
        return UsageCounters(dKey, dayCount, mKey, monthCount)
    }
}
