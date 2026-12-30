package com.clusternav.core.domain

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Matches Swift's `Double.rounded(.toNearestOrAwayFromZero)` without IEEE `+ 0.5` drift.
 */
fun Double.roundHalfAwayFromZero(): Double =
    if (!isFinite()) this
    else BigDecimal.valueOf(this).setScale(0, RoundingMode.HALF_UP).toDouble()

fun Double.roundHalfAwayFromZeroToInt(): Int =
    roundHalfAwayFromZero().toInt()
