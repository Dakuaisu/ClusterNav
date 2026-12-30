package com.clusternav.core.destinations

import com.clusternav.core.guidance.DrivingSide
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.routing.GPXExport
import com.clusternav.core.routing.GPXFile
import com.clusternav.core.routing.RouteLine
import com.clusternav.core.routing.RoutePreferences
import com.clusternav.core.routing.RouteWaypoint
import com.clusternav.core.routing.StopPlanner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID
import kotlin.math.abs

class PlacesAndGpxTests {
    @Test
    fun parsesMapLinksAndRejectsSpoofedHosts() {
        assertTrue(MapLinkParser.isGoogleHost("maps.google.co.in"))
        assertTrue(!MapLinkParser.isGoogleHost("google.evil.com"))
        assertTrue(!MapLinkParser.isGoogleHost("notgoogle.com"))
        assertTrue(MapLinkParser.isAppleMapsHost("maps.apple.com"))

        val shortRes = MapLinkParser.parse("Meet here https://maps.app.goo.gl/abc123.")
        assertTrue(shortRes is MapLinkResult.NeedsExpansion)

        val geo = MapLinkParser.parse("geo:0,0?q=28.6139,77.2090(India%20Gate)")
        assertTrue(geo is MapLinkResult.Place)
        assertEquals("India Gate", (geo as MapLinkResult.Place).name)

        val bang = MapLinkParser.parse("https://www.google.com/maps/place/India+Gate/@28.61,77.22,15z/data=!3d28.6129!4d77.2295")
        assertTrue(bang is MapLinkResult.Place)
        assertEquals(28.6129, (bang as MapLinkResult.Place).coordinate.latitude, 1e-5)

        val dir = MapLinkParser.parse("https://www.google.com/maps/dir/?api=1&origin=12.0,77.0&destination=28.7,77.3")
        assertTrue(dir is MapLinkResult.Place)
        assertEquals(28.7, (dir as MapLinkResult.Place).coordinate.latitude, 1e-5)

        val searchNoCoord = MapLinkParser.parse("https://www.google.com/maps/search/?api=1&query=coffee")
        assertNull(searchNoCoord)
    }

    @Test
    fun managesSavedPlacesAndRidePlans() {
        val c1 = Coordinate.of(28.6000, 77.2000)!!
        val c2 = Coordinate.of(28.6002, 77.2002)!!
        var saved = SavedPlaces()
        saved = saved.recordingRecent("First", c1)
        saved = saved.recordingRecent("Moved", c2)
        assertEquals(1, saved.recents.size)
        assertEquals("Moved", saved.recents.first().label)

        val plan = RidePlan(
            name = "Weekend Loop",
            destination = Favourite(label = "Rishikesh", coordinate = Coordinate.of(30.0869, 78.2676)!!),
            stops = listOf(Favourite(label = "Fuel", coordinate = Coordinate.of(29.5, 77.8)!!)),
            preferences = RoutePreferences(avoidTolls = true, avoidHighways = false)
        )
        val (plans, savedOk) = RidePlanList().save(plan)
        assertTrue(savedOk)
        val (plans2, dupName) = plans.add(plan)
        assertEquals("Weekend Loop 2", dupName)
        assertEquals(2, plans2.items.size)

        val xml = GPXExport.plan(plan)
        val roundTrip = GPXExport.readPlan(xml.encodeToByteArray())
        assertNotNull(roundTrip)
        assertEquals("Weekend Loop", roundTrip!!.name)
        assertEquals(1, roundTrip.stops.size)
        assertTrue(roundTrip.preferences.avoidTolls)
    }

    @Test
    fun parsesGpxRejectsXxeAndTrimsEndpointsDeterministically() {
        val start = Coordinate.of(28.6000, 77.2000)!!
        val pts = (0..40).map { i -> start.moved(i * 100.0, 0.0)!! }
        val gpx = GPXExport.route(
            name = "Test Ride",
            points = pts,
            gaps = emptyList(),
            waypoints = listOf(RouteWaypoint(pts[20], "Chai Stop", RouteWaypoint.Kind.FOOD, 2_000.0))
        )
        val parsed = GPXFile.parse(gpx.encodeToByteArray())
        assertEquals("Test Ride", parsed.name)
        assertEquals(1, parsed.waypoints.size)
        assertEquals(RouteWaypoint.Kind.FOOD, parsed.waypoints.first().kind)
        assertTrue(abs(parsed.distanceMetres - 4_000.0) < 30.0)

        val id = UUID.fromString("11223344-5566-7788-99aa-bbccddeeff00")
        val trimmed1 = GPXExport.withoutEnds(pts, emptyList(), parsed.waypoints, id)
        val trimmed2 = GPXExport.withoutEnds(pts, emptyList(), parsed.waypoints, id)
        assertNotNull(trimmed1)
        assertEquals(trimmed1, trimmed2)
        val (hStart, hEnd) = GPXExport.hiddenMetres(id, 500.0)
        assertTrue(hStart in 500.0..750.0 && hEnd in 500.0..750.0)
        assertTrue(trimmed1!!.points.first().distanceTo(pts.first()) > hStart)
        assertTrue(trimmed1.points.last().distanceTo(pts.last()) > hEnd)

        val xxe = """<!DOCTYPE foo [<!ENTITY xxe SYSTEM "file:///etc/passwd">]><gpx><metadata><name>&xxe;</name></metadata></gpx>"""
        assertThrows(GPXFile.Problem.Unreadable::class.java) {
            GPXFile.parse(xxe.encodeToByteArray())
        }

        // Multi-corner L-shaped route: 300 m North then 300 m East (10 m spacing).
        val cornerOrigin = Coordinate.of(28.6000, 77.2000)!!
        val northLeg = (0..30).map { i -> cornerOrigin.moved(i * 10.0, 0.0)!! }
        val eastLeg = (1..30).map { i -> northLeg.last().moved(i * 10.0, 90.0)!! }
        val lShape = RouteLine.of(northLeg + eastLeg)!!
        val rev = lShape.reversed()
        assertEquals(lShape.length, rev.length, 1.0)
        assertEquals(lShape.points.last(), rev.points.first())
        assertEquals(lShape.points.first(), rev.points.last())
        assertEquals(listOf(Maneuver.TURN_RIGHT), lShape.corners(DrivingSide.LEFT).map { it.maneuver })
        assertEquals(listOf(Maneuver.TURN_LEFT), rev.corners(DrivingSide.LEFT).map { it.maneuver })
    }

    @Test
    fun stopPlannerFindsShortestOrder() {
        val start = Coordinate.of(28.60, 77.20)!!
        val end = Coordinate.of(28.60, 77.26)!!
        val farStop = Coordinate.of(28.60, 77.25)!!
        val nearStop = Coordinate.of(28.60, 77.21)!!
        assertEquals(listOf(1, 0), StopPlanner.bestOrder(listOf(farStop, nearStop), start, end))
    }
}
