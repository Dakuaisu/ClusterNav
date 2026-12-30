package com.clusternav.core.domain

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.drivers.HeroDriver
import com.clusternav.core.group.GroupMessage
import com.clusternav.core.guidance.GuidanceEstimate
import com.clusternav.core.guidance.VoicePromptPlanner
import com.clusternav.core.routing.DirectionsQuery
import com.clusternav.core.routing.ElevationProfile
import com.clusternav.core.routing.OnDeviceRouteRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RoundingTests {
    @Test
    fun roundsHalvesAwayFromZeroForPositiveAndNegativeValues() {
        assertEquals(1.0, 0.5.roundHalfAwayFromZero())
        assertEquals(2.0, 1.5.roundHalfAwayFromZero())
        assertEquals(3.0, 2.5.roundHalfAwayFromZero())
        assertEquals(-1.0, (-0.5).roundHalfAwayFromZero())
        assertEquals(-3.0, (-2.5).roundHalfAwayFromZero())
        assertEquals(Double.NaN, Double.NaN.roundHalfAwayFromZero())
        assertEquals(Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY.roundHalfAwayFromZero())
    }

    @Test
    fun spokenDistancesEstimatesElevationsHeadingsAndGroupCoordsRoundHalfAwayFromZero() {
        // 125 / 50 = 2.5 -> 3 * 50 = 150 (kotlin round() bankers-rounds 2.5 to 2 -> 100!)
        assertEquals("150 metres", VoicePromptPlanner.spoken(125))
        // 1250 / 100 = 12.5 -> 13 -> 1.3 km (kotlin round() gives 12 -> 1.2 km!)
        assertEquals("1.3 kilometres", VoicePromptPlanner.spoken(1250))
        // 250 / 100 = 2.5 -> 3 * 100 = 300 (kotlin round() gives 200!)
        assertEquals(300, GuidanceEstimate.rounded(250.0))
        // 1250 / 500 = 2.5 -> 3 * 500 = 1500 (kotlin round() gives 1000!)
        assertEquals(1500, GuidanceEstimate.rounded(1250.0))

        // Elevation profile: 100.0 -> 102.5 -> ascent 2.5 (with noise=0) rounds to 3.0 (not 2.0)
        val p0 = Coordinate.of(28.60, 77.20)!!
        val p1 = p0.moved(100.0, 0.0)!!
        val elev = ElevationProfile.from(listOf(p0 to 100.0, p1 to 102.5), noiseMetres = 0.0)!!
        assertEquals(3.0, elev.ascent)

        // Heading: 2.5 degrees rounds to 3 (not 2)
        val req = OnDeviceRouteRequest.json(
            DirectionsQuery(origin = p0, destination = p1, avoidTolls = false, avoidHighways = false, heading = 2.5)
        )
        assertTrue(req.contains("\"heading\":3"), "Expected heading 3 in $req")

        // Group plan place coordinate: 28.600025 * 100000 = 2860002.5 -> 2860003 -> 28.60003
        val place = GroupMessage.Plan.Place.create(Coordinate.of(28.600025, 77.200025)!!, "Meet")
        assertEquals(28.60003, place.at.latitude, 1e-9)

        // HeroDriver kilometres() must STAY half-to-even! (1250 m -> 1.2 -> "001.2k")
        assertEquals("001.2k", HeroDriver.remaining(1250))
    }
}
