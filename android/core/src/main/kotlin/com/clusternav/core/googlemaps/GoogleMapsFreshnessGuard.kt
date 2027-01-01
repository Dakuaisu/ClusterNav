package com.clusternav.core.googlemaps

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.MonotonicInstant
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Keeps an unchanged Google Maps navigation turn alive during long straights and red lights
 * while clearing it once unchanged for three minutes or after GPS passes the shown distance.
 */
class GoogleMapsFreshnessGuard(
    private val maxUnchanged: Duration = DEFAULT_MAX_UNCHANGED
) {
    private var lastSignature: String? = null
    private var lastChangedAt: MonotonicInstant? = null
    private var lastStepMetres: Int? = null
    private var anchor: Coordinate? = null
    private var anchorAccuracy: Double? = null
    private var movedPastTurn: Boolean = false
    private var active: Boolean = false

    val hasActiveTurn: Boolean
        get() = active

    fun onTurn(
        key: String?,
        parsed: ParsedGoogleMapsTurn,
        now: MonotonicInstant,
        fix: Coordinate?,
        fixAccuracy: Double?,
        postedAge: Duration = Duration.ZERO
    ) {
        val signature = buildString {
            append(parsed.state::class.simpleName)
            append('|')
            append(parsed.step?.maneuver?.name.orEmpty())
            append('|')
            append(parsed.step?.roundaboutExit ?: "")
            append('|')
            append(parsed.step?.roundaboutDirection?.name.orEmpty())
            append('|')
            append(parsed.step?.distanceMetres ?: "")
            append('|')
            append(parsed.step?.roadText.orEmpty())
        }
        if (lastChangedAt == null || signature != lastSignature) {
            lastSignature = signature
            lastChangedAt = now - postedAge.coerceAtLeast(Duration.ZERO)
            lastStepMetres = parsed.step?.distanceMetres
            anchor = fix
            anchorAccuracy = fixAccuracy
            movedPastTurn = false
        } else if (anchor == null && fix != null) {
            anchor = fix
            anchorAccuracy = fixAccuracy
        }
        active = true
    }

    fun check(
        now: MonotonicInstant,
        fix: Coordinate?,
        fixAccuracy: Double?
    ): GoogleMapsClearCause? {
        val changedAt = lastChangedAt ?: return null
        if ((now - changedAt) >= maxUnchanged) {
            return GoogleMapsClearCause.STALE_UNCHANGED
        }
        if (movedPastTurn) {
            return GoogleMapsClearCause.MOVED_PAST_TURN
        }
        val start = anchor
        val stepMetres = lastStepMetres
        if (start != null && fix != null && stepMetres != null && stepMetres >= 0) {
            val roundingMargin = when {
                stepMetres >= 1_000 -> 100.0
                stepMetres >= 100 -> 25.0
                else -> 10.0
            }
            val allowed = maxOf(
                100.0,
                stepMetres.toDouble() + roundingMargin + (anchorAccuracy ?: 0.0) + (fixAccuracy ?: 0.0)
            )
            if (start.distanceTo(fix) > allowed) {
                movedPastTurn = true
                return GoogleMapsClearCause.MOVED_PAST_TURN
            }
        }
        return null
    }

    fun markRemoved() {
        active = false
    }

    fun clear() {
        lastSignature = null
        lastChangedAt = null
        lastStepMetres = null
        anchor = null
        anchorAccuracy = null
        movedPastTurn = false
        active = false
    }

    companion object {
        val DEFAULT_MAX_UNCHANGED: Duration = 180.seconds
    }
}
