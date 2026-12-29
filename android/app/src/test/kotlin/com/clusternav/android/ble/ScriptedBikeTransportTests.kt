package com.clusternav.android.ble

import com.clusternav.core.domain.GuidanceStep
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.link.ClusterChannel
import com.clusternav.core.protocol.ClusterIcon
import com.clusternav.core.protocol.GeneralStatusProfile
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.protocol.TbtFrame
import com.clusternav.core.session.SessionConfiguration
import com.clusternav.core.session.SessionCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

class ScriptedBikeTransportTests {
    @Test
    fun scriptedDashboardReceivesClearOnConnectThenGuidanceThenClearWhenStale() {
        val clock = ManualClock()
        val coordinator = SessionCoordinator(
            clock,
            SessionConfiguration(freshness = 5.seconds, statusProfile = GeneralStatusProfile.LEGACY_55)
        )
        val bike = ScriptedBikeTransport(clock, coordinator)
        bike.startScan()
        assertFalse(bike.discovered.value.isEmpty())
        bike.connect(bike.discovered.value.first().id)

        assertTrue(bike.state.value.isReady)
        assertTrue(bike.writtenPackets.any { it.first == ClusterChannel.NAVIGATION && it.second.contentEquals(TbtFrame.stop()) })
        assertTrue(bike.writtenPackets.any { it.first == ClusterChannel.STATUS && it.second.size == 55 })

        val session = SessionId()
        coordinator.beginSession(session)
        coordinator.receive(
            NavigationSnapshot(
                session = session,
                generation = RouteGeneration(0),
                observedAt = clock.now,
                measurementAt = clock.now,
                state = NavigationState.Active,
                step = GuidanceStep(Maneuver.TURN_LEFT, distanceMetres = 250, roadText = "MG Road"),
                remainingMetres = 5_000,
                remainingSeconds = 600
            )
        )
        val lastNav = bike.writtenPackets.last { it.first == ClusterChannel.NAVIGATION }.second
        assertEquals(ClusterIcon.TURN_LEFT, lastNav[1].toInt() and 0xFF)

        clock.advanceSeconds(5)
        coordinator.tick()
        val clearedNav = bike.writtenPackets.last { it.first == ClusterChannel.NAVIGATION }.second
        assertTrue(clearedNav.contentEquals(TbtFrame.stop()))

        bike.disconnect()
        assertFalse(bike.state.value.isReady)
    }
}
