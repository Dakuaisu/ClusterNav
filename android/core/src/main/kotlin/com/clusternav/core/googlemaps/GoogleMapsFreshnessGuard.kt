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
    private var lastKey: String? = null
    private var lastSignature: String? = null
    private var lastChangedAt: MonotonicInstant? = null
    private var lastStepMetres: Int? = null
    private var anchor: Coordinate? = null
    private var anchorAccuracy: Double? = null

    val hasActiveTurn: Boolean
        get() = lastChangedAt != null

    fun onTurn(
        key: String?,
        parsed: ParsedGoogleMapsTurn,
        now: MonotonicInstant,
        fix: Coordinate?,
        fixAccuracy: Double?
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
            append('|')
            append(parsed.remainingMetres ?: "")
            append('|')
            append(parsed.remainingSeconds ?: "")
        }
        if (lastChangedAt == null || key != lastKey || signature != lastSignature) {
            lastKey = key
            lastSignature = signature
            lastChangedAt = now
            lastStepMetres = parsed.step?.distanceMetres
            anchor = fix
            anchorAccuracy = fixAccuracy
        } else if (anchor == null && fix != null) {
            anchor = fix
            anchorAccuracy = fixAccuracy
        }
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
                return GoogleMapsClearCause.MOVED_PAST_TURN
            }
        }
        return null
    }

    fun clear() {
        lastKey = null
        lastSignature = null
        lastChangedAt = null
        lastStepMetres = null
        anchor = null
        anchorAccuracy = null
    }

    companion object {
        val DEFAULT_MAX_UNCHANGED: Duration = 180.seconds
    }
}
