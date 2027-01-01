package com.clusternav.core.group

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.guidance.LocationSample
import com.clusternav.core.guidance.RoutePolyline
import com.clusternav.core.input.GroupQuickNote
import com.clusternav.core.routing.RouteLine
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

data class HazardPin(
    val id: UUID,
    val rider: UUID,
    val by: String,
    val kind: GroupMessage.HazardKind,
    val at: Coordinate,
    val markedAt: MonotonicInstant
)

data class GroupRider(
    val id: UUID,
    val name: String,
    val position: GroupMessage.Position? = null,
    val measuredAt: MonotonicInstant,
    val stoppedSince: MonotonicInstant? = null,
    val slot: Int,
    val role: GroupMessage.Role? = null,
    internal val sent: Long,
    internal val heardAt: MonotonicInstant,
    internal val anchor: Coordinate? = null,
    internal val notes: List<UUID> = emptyList(),
    val needsHelp: Boolean = false
) {
    fun age(now: MonotonicInstant): Duration = maxOf(now - measuredAt, Duration.ZERO)
    fun isStale(now: MonotonicInstant): Boolean = age(now) > GroupRoster.STALE_AFTER
    fun hasStopped(now: MonotonicInstant): Boolean =
        !isStale(now) && (stoppedSince?.let { (now - it) >= GroupRoster.STOPPED_AFTER } == true)
}

class GroupRoster {
    sealed class Event {
        data class Joined(val name: String) : Event()
        data class Left(val name: String) : Event()
        data class Note(val riderId: UUID, val name: String, val kind: GroupQuickNote) : Event()
        data class Meet(val by: String) : Event()
        data class MeetCleared(val by: String) : Event()
        data class Plan(val by: String) : Event()
        data class Hazard(val id: UUID, val by: String, val kind: GroupMessage.HazardKind) : Event()
    }

    private val _riders = mutableListOf<GroupRider>()
    val riders: List<GroupRider> get() = _riders.toList()

    private val _hazards = mutableListOf<HazardPin>()
    val hazards: List<HazardPin> get() = _hazards.toList()

    var meet: GroupMessage.Meet? = null
        private set
    var plan: GroupMessage.Plan? = null
        private set
    private var lastPlanSet: Long = 0L
    private val departed = mutableListOf<Pair<UUID, Long>>()

    fun receive(message: GroupMessage, heldFor: Duration, now: MonotonicInstant): List<Event> {
        if (heldFor < Duration.ZERO || heldFor >= FORGET_AFTER) return emptyList()
        departed.lastOrNull { it.first == message.rider }?.let { (_, leftSent) ->
            if (message.sent <= leftSent) return emptyList()
        }
        val idx = _riders.indexOfFirst { it.id == message.rider }
        if (idx >= 0 && message.sent <= _riders[idx].sent) return emptyList()
        if (message.leaving == true) {
            if (idx < 0) return emptyList()
            departed.add(message.rider to message.sent)
            while (departed.size > MAX_RIDERS) departed.removeAt(0)
            return listOf(Event.Left(_riders.removeAt(idx).name))
        }
        val events = mutableListOf<Event>()
        val heard = now - heldFor
        val measured = heard - (message.position?.age ?: 0.0).seconds
        var rider = if (idx >= 0) {
            val existing = _riders[idx]
            if ((measured - existing.measuredAt) > STALE_AFTER) existing.copy(anchor = null) else existing
        } else {
            if (_riders.size >= MAX_RIDERS) {
                _riders.minByOrNull { it.heardAt }?.let { oldest -> _riders.remove(oldest) }
            }
            val used = _riders.mapTo(mutableSetOf()) { it.slot }
            val slot = generateSequence(0) { it + 1 }.first { it !in used }
            events.add(Event.Joined(message.name))
            GroupRider(
                id = message.rider,
                name = message.name,
                measuredAt = measured,
                slot = slot,
                sent = 0L,
                heardAt = heard
            )
        }
        rider = rider.copy(
            sent = message.sent,
            heardAt = heard,
            name = message.name,
            role = GroupMessage.Role.fromWire(message.role)
        )
        message.position?.let { pos ->
            val moved = rider.anchor?.let { it.distanceTo(pos.at) > maxOf(MOVED_METRES, pos.accuracy) } ?: true
            rider = if (moved || (pos.speed ?: 0.0) > 3.0) {
                rider.copy(position = pos, measuredAt = measured, anchor = pos.at, stoppedSince = null)
            } else {
                rider.copy(position = pos, measuredAt = measured, stoppedSince = rider.stoppedSince ?: measured)
            }
        }
        message.note?.let { note ->
            if (note.id !in rider.notes) {
                val updatedNotes = (rider.notes + note.id).takeLast(MAX_NOTES)
                rider = rider.copy(notes = updatedNotes)
                val kind = GroupQuickNote.entries.firstOrNull { it.wireValue == note.kind }
                if (kind != null) {
                    val isAboutHelp = kind == GroupQuickNote.HELP || (kind == GroupQuickNote.ALL_GOOD && rider.needsHelp)
                    val lifetime = if (isAboutHelp) HELP_LIFETIME else NOTE_LIFETIME
                    if (heldFor < lifetime) {
                        if (isAboutHelp) rider = rider.copy(needsHelp = kind == GroupQuickNote.HELP)
                        events.add(Event.Note(message.rider, message.name, kind))
                    }
                }
            }
        }
        if (idx >= 0) _riders[idx] = rider else _riders.add(rider)

        message.plan?.let { newPlan ->
            if (newPlan.set > lastPlanSet) {
                lastPlanSet = newPlan.set
                plan = newPlan
                events.add(Event.Plan(newPlan.by))
            }
        }
        message.meet?.let { newMeet ->
            if (newMeet.set > (meet?.set ?: 0L)) {
                val hadMeet = meet?.at != null
                meet = newMeet
                if (newMeet.at != null) events.add(Event.Meet(newMeet.by))
                else if (hadMeet) events.add(Event.MeetCleared(newMeet.by))
            }
        }
        val heldSeconds = heldFor.inWholeMilliseconds / 1_000.0
        for (hazard in message.hazards.orEmpty()) {
            if (addHazard(hazard, by = message.name, rider = message.rider, heldFor = heldFor, now = now) &&
                hazard.age + heldSeconds <= HAZARD_EVENT_MAX_AGE_SECONDS
            ) {
                val kind = GroupMessage.HazardKind.fromWire(hazard.kind) ?: continue
                events.add(Event.Hazard(id = hazard.id, by = message.name, kind = kind))
            }
        }
        return events
    }

    fun addHazard(
        hazard: GroupMessage.Hazard,
        by: String,
        rider: UUID,
        heldFor: Duration,
        now: MonotonicInstant
    ): Boolean {
        val ageSeconds = hazard.age + heldFor.inWholeMilliseconds / 1_000.0
        if (!ageSeconds.isFinite() || ageSeconds < 0.0 || ageSeconds >= HAZARD_LIFETIME_SECONDS) return false
        val kind = GroupMessage.HazardKind.fromWire(hazard.kind) ?: return false
        if (_hazards.any { it.id == hazard.id }) return false
        val riderCount = _hazards.count { it.rider == rider }
        if (riderCount >= MAX_HAZARDS_PER_RIDER) {
            _hazards.filter { it.rider == rider }.minByOrNull { it.markedAt }?.let { _hazards.remove(it) }
        }
        if (_hazards.size >= MAX_HAZARDS) {
            _hazards.minByOrNull { it.markedAt }?.let { _hazards.remove(it) }
        }
        val markedAt = MonotonicInstant(now.offset - (ageSeconds * 1_000.0).toLong().milliseconds)
        _hazards.add(
            HazardPin(
                id = hazard.id,
                rider = rider,
                by = by,
                kind = kind,
                at = hazard.at,
                markedAt = markedAt
            )
        )
        return true
    }

    fun setMeet(newMeet: GroupMessage.Meet) {
        meet = newMeet.copy(set = maxOf(newMeet.set, (meet?.set ?: 0L) + 1L))
    }

    fun offer(newPlan: GroupMessage.Plan): GroupMessage.Plan {
        val stamped = newPlan.copy(set = maxOf(newPlan.set, lastPlanSet + 1L))
        lastPlanSet = stamped.set
        plan = null
        return stamped
    }

    fun prune(now: MonotonicInstant) {
        _riders.removeAll { (now - it.heardAt) >= FORGET_AFTER }
        _hazards.removeAll { (now - it.markedAt) >= HAZARD_LIFETIME }
    }

    companion object {
        val STALE_AFTER: Duration = 25.seconds
        val STOPPED_AFTER: Duration = 60.seconds
        val FORGET_AFTER: Duration = 3_600.seconds
        val NOTE_LIFETIME: Duration = 60.seconds
        val HELP_LIFETIME: Duration = 600.seconds
        const val HAZARD_LIFETIME_SECONDS = 1_800.0
        const val HAZARD_EVENT_MAX_AGE_SECONDS = 600.0
        val HAZARD_LIFETIME: Duration = 1_800.seconds
        const val MAX_RIDERS = 32
        const val MAX_NOTES = 10
        const val MAX_HAZARDS = 64
        const val MAX_HAZARDS_PER_RIDER = 8
        const val MOVED_METRES = 30.0
    }
}

data class GroupGap(
    val side: Side?,
    val metres: Double,
    val alongRoute: Boolean
) {
    enum class Side { AHEAD, BEHIND }

    companion object {
        private const val ON_ROUTE_METRES = 60.0
        private const val MOVING_MPS = 3.0

        fun compute(
            me: LocationSample,
            friend: Coordinate,
            route: Pair<RouteLine, Double>?
        ): GroupGap {
            val direct = me.coordinate.distanceTo(friend)
            if (route != null) {
                val theirs = route.first.along(friend, route.second, ON_ROUTE_METRES)
                if (theirs != null) {
                    val gap = theirs - route.second
                    val side = when {
                        abs(gap) < 30.0 -> null
                        gap > 0.0 -> Side.AHEAD
                        else -> Side.BEHIND
                    }
                    return GroupGap(side, abs(gap), alongRoute = true)
                }
            }
            var side: Side? = null
            val speed = me.cleanSpeed
            val course = me.cleanCourse
            if (speed != null && speed >= MOVING_MPS && course != null && direct >= 30.0) {
                val off = abs(RoutePolyline.turn(course, me.coordinate.bearingTo(friend)))
                side = when {
                    off <= 60.0 -> Side.AHEAD
                    off >= 120.0 -> Side.BEHIND
                    else -> null
                }
            }
            return GroupGap(side, direct, alongRoute = false)
        }
    }
}

fun Coordinate.bearingTo(other: Coordinate): Double {
    val p1 = latitude * PI / 180.0
    val p2 = other.latitude * PI / 180.0
    val dl = (other.longitude - longitude) * PI / 180.0
    val degrees = atan2(sin(dl) * cos(p2), cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)) * 180.0 / PI
    return if (degrees < 0.0) degrees + 360.0 else degrees
}
