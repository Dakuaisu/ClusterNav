package com.clusternav.core.domain

import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.protocol.RoundaboutDirection
import java.util.Locale
import java.util.UUID

@JvmInline
value class SessionId(val raw: UUID = UUID.randomUUID()) {
    override fun toString(): String = raw.toString().uppercase(Locale.ROOT)
}

@JvmInline
value class RouteGeneration(val value: Int) : Comparable<RouteGeneration> {
    override fun compareTo(other: RouteGeneration): Int = value.compareTo(other.value)
    val next: RouteGeneration
        get() = RouteGeneration(value + 1)
}

sealed class NavigationFailure {
    data object LocationPermissionDenied : NavigationFailure()
    data object TravelModeUnsupported : NavigationFailure()
    data class RouteUnavailable(val detail: String) : NavigationFailure()
    data class ProviderDisabled(val detail: String) : NavigationFailure()
}

sealed class NavigationState {
    data object Idle : NavigationState()
    data object Preview : NavigationState()
    data object Active : NavigationState()
    data object Rerouting : NavigationState()
    data object NoLocation : NavigationState()
    data object Arrived : NavigationState()
    data object Stopped : NavigationState()
    data class Failed(val failure: NavigationFailure) : NavigationState()

    val allowsGuidance: Boolean
        get() = this == Active || this == Arrived
}

data class GuidanceStep(
    val maneuver: Maneuver,
    val roundaboutExit: Int? = null,
    val roundaboutDirection: RoundaboutDirection? = null,
    val distanceMetres: Int,
    val roadText: String? = null,
    val sequence: Int? = null,
    val roundaboutAngleDegrees: Double? = null,
    val roundaboutPhase: String? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GuidanceStep) return false
        return maneuver == other.maneuver &&
            roundaboutExit == other.roundaboutExit &&
            roundaboutDirection == other.roundaboutDirection &&
            distanceMetres == other.distanceMetres &&
            roadText == other.roadText &&
            sequence == other.sequence
    }

    override fun hashCode(): Int {
        var result = maneuver.hashCode()
        result = 31 * result + (roundaboutExit ?: 0)
        result = 31 * result + (roundaboutDirection?.hashCode() ?: 0)
        result = 31 * result + distanceMetres
        result = 31 * result + (roadText?.hashCode() ?: 0)
        result = 31 * result + (sequence ?: 0)
        return result
    }
}

data class NavigationSnapshot(
    val session: SessionId,
    val generation: RouteGeneration,
    val observedAt: MonotonicInstant,
    val state: NavigationState,
    val step: GuidanceStep? = null,
    val remainingMetres: Int? = null,
    val remainingSeconds: Int? = null,
    val destinationEtaMs: Long? = null,
    val measurementAt: MonotonicInstant? = null,
    val followingStep: GuidanceStep? = null
)

enum class SnapshotRejection {
    NO_ACTIVE_SESSION,
    WRONG_SESSION,
    OBSOLETE_GENERATION,
    UNCOMMITTED_GENERATION,
    OUT_OF_ORDER,
    SESSION_ALREADY_STOPPED
}

sealed class AcceptResult {
    data class Accepted(val snapshot: NavigationSnapshot) : AcceptResult()
    data class Rejected(val reason: SnapshotRejection) : AcceptResult()
}

class NavigationStateMachine {
    var session: SessionId? = null
        private set
    var generation: RouteGeneration = RouteGeneration(0)
        private set
    var latest: NavigationSnapshot? = null
        private set

    val state: NavigationState
        get() = latest?.state ?: if (session == null) NavigationState.Idle else NavigationState.Preview

    fun begin(session: SessionId, generation: RouteGeneration = RouteGeneration(0)) {
        this.session = session
        this.generation = generation
        latest = null
    }

    fun advanceGeneration(): RouteGeneration {
        generation = generation.next
        if (latest?.state != NavigationState.Stopped) {
            latest = null
        }
        return generation
    }

    fun end() {
        session = null
        latest = null
    }

    fun accept(snapshot: NavigationSnapshot): AcceptResult {
        val currentSession = session ?: return AcceptResult.Rejected(SnapshotRejection.NO_ACTIVE_SESSION)
        if (snapshot.session != currentSession) return AcceptResult.Rejected(SnapshotRejection.WRONG_SESSION)
        if (snapshot.generation > generation) return AcceptResult.Rejected(SnapshotRejection.UNCOMMITTED_GENERATION)
        if (snapshot.generation < generation) return AcceptResult.Rejected(SnapshotRejection.OBSOLETE_GENERATION)
        val prev = latest
        if (prev != null) {
            if (prev.state == NavigationState.Stopped) {
                return AcceptResult.Rejected(SnapshotRejection.SESSION_ALREADY_STOPPED)
            }
            if (snapshot.generation == prev.generation && snapshot.observedAt < prev.observedAt) {
                return AcceptResult.Rejected(SnapshotRejection.OUT_OF_ORDER)
            }
        }
        latest = snapshot
        return AcceptResult.Accepted(snapshot)
    }
}
