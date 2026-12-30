package com.clusternav.core.group

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.guidance.LocationSample
import com.clusternav.core.input.GroupQuickNote
import com.clusternav.core.routing.RouteLine
import com.clusternav.core.session.Itinerary
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class GroupRosterAndSendingPortTests {
    private val origin = Coordinate.of(28.6000, 77.2000)!!
    private val ravi = UUID.randomUUID()
    private val invite = GroupInvite.generate()
    private val nowSec = 1_800_000_000.0

    private fun at(x: Double, y: Double): Coordinate = origin.moved(y, 0.0)!!.moved(x, 90.0)!!
    private fun time(s: Double) = MonotonicInstant((s * 1_000.0).toLong().milliseconds)

    private fun msg(
        sent: Long,
        place: Coordinate = at(0.0, 0.0),
        speed: Double? = 10.0,
        note: GroupMessage.SentNote? = null,
        meet: GroupMessage.Meet? = null,
        leaving: Boolean? = null,
        plan: GroupMessage.Plan? = null,
        role: String? = null
    ) = GroupMessage(
        rider = ravi,
        sent = sent,
        name = "Ravi",
        position = GroupMessage.Position(place, accuracy = 5.0, speed = speed, course = 90.0),
        note = note,
        meet = meet,
        leaving = leaving,
        plan = plan,
        role = role
    )

    @Test
    fun rosterEnforces32Cap25sStale60sStoppedAndReplayRejection() {
        val roster = GroupRoster()
        for (n in 0 until GroupRoster.MAX_RIDERS) {
            val id = UUID.randomUUID()
            roster.receive(
                GroupMessage(rider = id, sent = n + 1L, name = "R$n"),
                Duration.ZERO,
                time(if (n == 5) 0.0 else n + 100.0)
            )
        }
        assertEquals(GroupRoster.MAX_RIDERS, roster.riders.size)
        val joined = roster.receive(msg(99), Duration.ZERO, time(200.0))
        assertEquals(listOf(GroupRoster.Event.Joined("Ravi")), joined)
        assertEquals(GroupRoster.MAX_RIDERS, roster.riders.size)

        // Replay ignored; stale at > 25 s including relay hold.
        assertTrue(roster.receive(msg(98), Duration.ZERO, time(201.0)).isEmpty())
        val r2 = GroupRoster()
        r2.receive(msg(1), 20.seconds, time(100.0))
        assertFalse(r2.riders[0].isStale(time(104.0)))
        assertTrue(r2.riders[0].isStale(time(106.0)))

        // Stopped needs 60 s in one place.
        val r3 = GroupRoster()
        for (i in 0..8) {
            r3.receive(msg(i + 1L, at((i % 2) * 5.0, 0.0), speed = 0.0), Duration.ZERO, time(i * 10.0))
            assertEquals(i >= 7, r3.riders[0].hasStopped(time(i * 10.0)))
        }
        r3.receive(msg(20, at(0.0, 200.0), speed = 8.0), Duration.ZERO, time(90.0))
        assertFalse(r3.riders[0].hasStopped(time(90.0)))
    }

    @Test
    fun notesHelpDedupeLwwMeetAndPlanWorkCleanly() {
        val roster = GroupRoster()
        val help = GroupMessage.SentNote(kind = GroupQuickNote.HELP)
        val fuel = GroupMessage.SentNote(kind = GroupQuickNote.FUEL)
        roster.receive(msg(1), Duration.ZERO, time(0.0))
        val events = mutableListOf<GroupRoster.Event>()
        listOf(help, help, fuel, fuel, help).forEachIndexed { i, n ->
            events.addAll(roster.receive(msg(i + 2L, note = n), Duration.ZERO, time(i.toDouble())))
        }
        assertEquals(
            listOf(
                GroupRoster.Event.Note(ravi, "Ravi", GroupQuickNote.HELP),
                GroupRoster.Event.Note(ravi, "Ravi", GroupQuickNote.FUEL)
            ),
            events
        )
        assertTrue(roster.riders[0].needsHelp)
        // Old allGood still clears an active help pin.
        val cleared = roster.receive(msg(9, note = GroupMessage.SentNote(kind = GroupQuickNote.ALL_GOOD)), 300.seconds, time(9.0))
        assertEquals(listOf(GroupRoster.Event.Note(ravi, "Ravi", GroupQuickNote.ALL_GOOD)), cleared)
        assertFalse(roster.riders[0].needsHelp)

        // LWW meeting point & plan.
        assertEquals(listOf(GroupRoster.Event.Meet("Ravi")), roster.receive(msg(10, meet = GroupMessage.Meet(at(0.0, 500.0), "Ravi", 50)), Duration.ZERO, time(10.0)))
        roster.setMeet(GroupMessage.Meet(at(0.0, 900.0), "Me", 40))
        assertEquals(51L, roster.meet?.set)
        assertTrue(roster.receive(msg(11, meet = GroupMessage.Meet(at(0.0, 500.0), "Ravi", 50)), Duration.ZERO, time(11.0)).isEmpty())
        assertEquals(listOf(GroupRoster.Event.MeetCleared("Ravi")), roster.receive(msg(12, meet = GroupMessage.Meet(null, "Ravi", 60)), Duration.ZERO, time(12.0)))

        val p = GroupMessage.Plan(listOf(GroupMessage.Plan.Place.create(at(0.0, 0.0), "Nandi")), "Ravi", 50)
        assertEquals(listOf(GroupRoster.Event.Plan("Ravi")), roster.receive(msg(13, plan = p, role = "lead"), Duration.ZERO, time(13.0)))
        assertEquals(GroupMessage.Role.LEAD, roster.riders[0].role)
        assertEquals(51L, roster.offer(p.copy(set = 10)).set)
        assertNull(roster.plan)
    }

    @Test
    fun gapComputationAndSealingCapMatchProtocolLimits() {
        val line = RouteLine.of(listOf(at(0.0, 0.0), at(0.0, 2_000.0), at(2_000.0, 2_000.0)))!!
        val me = LocationSample(at(0.0, 1_500.0), 5.0, 1_000L, speed = 12.0, course = 0.0)
        val ahead = GroupGap.compute(me, at(1_000.0, 2_010.0), line to 1_500.0)
        assertEquals(GroupGap.Side.AHEAD, ahead.side)
        assertTrue(ahead.alongRoute && abs(ahead.metres - 1_500.0) < 5.0)
        val behind = GroupGap.compute(me, at(0.0, 200.0), line to 1_500.0)
        assertEquals(GroupGap.Side.BEHIND, behind.side)
        assertNull(GroupGap.compute(me, at(-3_000.0, 1_500.0), line to 1_500.0).side)

        val place = Coordinate.of(-12.123456789, -177.123456789)!!
        val label = "ಕ".repeat(60)
        val full = msg(
            sent = 1_800_000_000_000L,
            place = place,
            note = GroupMessage.SentNote(kind = GroupQuickNote.ALL_GOOD),
            meet = GroupMessage.Meet(place, GroupMessage.cleaned(label), 1_800_000_000_000L),
            plan = GroupMessage.Plan((0..Itinerary.MAX_STOPS).map { GroupMessage.Plan.Place.create(place, label) }, GroupMessage.cleaned(label), 1_800_000_000_000L),
            role = "sweep"
        ).copy(name = GroupMessage.cleaned(label))
        val sealed = full.sealed(invite)
        assertTrue(sealed.length <= GroupMessage.MAX_SEALED_LENGTH)
        val opened = GroupMessage.open("0 $sealed", invite, nowSec)
        assertNotNull(opened)
        assertEquals(full.plan, opened!!.first.plan)
        assertNull(GroupMessage.open("0 $sealed", GroupInvite.generate(), nowSec))
    }
}
