package com.clusternav.android

import android.os.SystemClock
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.RideClock
import kotlin.time.Duration.Companion.nanoseconds

/**
 * Monotonic clock backed by [SystemClock.elapsedRealtimeNanos], which continues advancing
 * during Android deep sleep / Doze (matching Swift's `ContinuousClock`).
 */
class AndroidRideClock(
    private val elapsedNanos: () -> Long = SystemClock::elapsedRealtimeNanos,
    private val wallMillis: () -> Long = System::currentTimeMillis
) : RideClock {
    private val originNanos: Long = elapsedNanos()

    override val now: MonotonicInstant
        get() = MonotonicInstant((elapsedNanos() - originNanos).nanoseconds)

    override val wallNowMs: Long
        get() = wallMillis()
}
