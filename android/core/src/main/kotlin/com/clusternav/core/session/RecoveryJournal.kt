package com.clusternav.core.session

import kotlinx.serialization.Serializable
import java.math.BigInteger

@Serializable
data class RideIntent(
    val context: RideContext,
    val startedAtMs: Long,
    val checkpointAtMs: Long
)

@Serializable
data class PendingStart(
    val context: RideContext,
    val reason: String,
    val recordedAtMs: Long
)

@Serializable
data class RecoveryJournal(
    val lastCommitted: RideIntent? = null,
    val pendingStart: PendingStart? = null
) {
    val isEmpty: Boolean get() = lastCommitted == null && pendingStart == null

    companion object {
        const val SCHEMA_VERSION = 1
    }
}

sealed class RecoveryOffer {
    abstract val rideId: RideId

    data class Resume(val intent: RideIntent) : RecoveryOffer() {
        override val rideId: RideId get() = intent.context.id
    }

    data class UnfinishedStart(val pending: PendingStart, val previous: RideIntent?) : RecoveryOffer() {
        override val rideId: RideId get() = pending.context.id
    }
}

object RecoveryPolicy {
    const val LIFETIME_MS: Long = 24L * 60L * 60L * 1000L
    const val FUTURE_TOLERANCE_MS: Long = 5L * 60L * 1000L

    fun offer(journal: RecoveryJournal, nowMs: Long, suppressed: Set<RideId>): RecoveryOffer? {
        val committed = journal.lastCommitted?.takeIf {
            isCurrent(it.checkpointAtMs, nowMs) && it.context.id !in suppressed
        }
        val pending = journal.pendingStart?.takeIf {
            isCurrent(it.recordedAtMs, nowMs) && it.context.id !in suppressed
        }
        if (pending != null) {
            return RecoveryOffer.UnfinishedStart(pending, committed)
        }
        return committed?.let { RecoveryOffer.Resume(it) }
    }

    fun isCurrent(timestampMs: Long, nowMs: Long): Boolean {
        val age = BigInteger.valueOf(nowMs).subtract(BigInteger.valueOf(timestampMs))
        return age < BigInteger.valueOf(LIFETIME_MS) && age > BigInteger.valueOf(-FUTURE_TOLERANCE_MS)
    }
}
