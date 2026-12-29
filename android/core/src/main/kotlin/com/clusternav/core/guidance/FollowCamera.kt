package com.clusternav.core.guidance

import kotlin.math.pow

class FollowCamera(initialBias: Int = 0) {
    var distance: Double = NEAR
        private set
    var pitch: Double = 0.0
        private set
    var aheadMetres: Double = 0.0
        private set
    var bias: Int = 0
        private set

    init {
        nudge(initialBias)
    }

    fun nudge(steps: Int): Boolean {
        val bounded = steps.coerceIn(-2 * BIAS_LIMIT, 2 * BIAS_LIMIT)
        val next = (bias + bounded).coerceIn(-BIAS_LIMIT, BIAS_LIMIT)
        if (next == bias) return false
        val change = STEP.pow(next - bias)
        distance *= change
        aheadMetres *= change
        bias = next
        return true
    }

    fun update(speed: Double, metresToTurn: Double?) {
        if (!speed.isFinite()) return
        val share = ((speed - SLOW) / (FAST - SLOW)).coerceIn(0.0, 1.4)
        val nearTurn = metresToTurn != null && metresToTurn <= TURN_METRES
        val wanted = (if (nearTurn) NEAR else NEAR + 1_300.0 * share) * STEP.pow(bias)
        distance += (wanted - distance) * 0.3
        pitch += ((if (nearTurn) 0.0 else 45.0 * minOf(share, 1.0)) - pitch) * 0.3
        aheadMetres = distance * (0.06 + 0.06 * minOf(share, 1.0))
    }

    companion object {
        const val BIAS_LIMIT = 2
        private const val NEAR = 700.0
        private const val SLOW = 30.0 / 3.6
        private const val FAST = 80.0 / 3.6
        private const val TURN_METRES = 250.0
        private const val STEP = 1.5
    }
}
