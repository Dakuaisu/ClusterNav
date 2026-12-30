package com.clusternav.core.domain

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

@JvmInline
value class MonotonicInstant(val offset: Duration) : Comparable<MonotonicInstant> {
    operator fun minus(other: MonotonicInstant): Duration = offset - other.offset
    operator fun plus(duration: Duration): MonotonicInstant = MonotonicInstant(offset + duration)
    operator fun minus(duration: Duration): MonotonicInstant = MonotonicInstant(offset - duration)
    override fun compareTo(other: MonotonicInstant): Int = offset.compareTo(other.offset)

    companion object {
        val ZERO = MonotonicInstant(Duration.ZERO)
    }
}

interface RideClock {
    val now: MonotonicInstant
    val wallNowMs: Long
}

class SystemRideClock(
    private val nanoTime: () -> Long = System::nanoTime,
    private val wallTimeMs: () -> Long = System::currentTimeMillis
) : RideClock {
    private val originNanos = nanoTime()

    override val now: MonotonicInstant
        get() = MonotonicInstant((nanoTime() - originNanos).nanoseconds)

    override val wallNowMs: Long
        get() = wallTimeMs()
}

class ManualClock(
    initialOffset: Duration = Duration.ZERO,
    initialWallMs: Long = 1_767_000_000_000L
) : RideClock {
    override var now: MonotonicInstant = MonotonicInstant(initialOffset)
        private set

    override var wallNowMs: Long = initialWallMs
        private set

    fun advance(by: Duration) {
        now += by
        wallNowMs += by.inWholeMilliseconds
    }

    fun correctWall(by: Duration) {
        wallNowMs += by.inWholeMilliseconds
    }

    fun setWall(epochMs: Long) {
        wallNowMs = epochMs
    }

    fun advanceMillis(ms: Long) = advance(ms.milliseconds)
    fun advanceSeconds(s: Long) = advance(s.seconds)
}
