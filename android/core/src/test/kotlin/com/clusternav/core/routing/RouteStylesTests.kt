package com.clusternav.core.routing

import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.destinations.Favourite
import com.clusternav.core.destinations.RidePlan
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RouteStylesTests {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun routePreferencesDecodeLegacyAndUnknownCurvinessSafely() {
        val legacy = json.decodeFromString(RoutePreferences.serializer(), """{"avoidTolls":true}""")
        assertTrue(legacy.avoidTolls)
        assertFalse(legacy.avoidHighways)
        assertEquals(RouteCurviness.FAST, legacy.curviness)
        assertFalse(legacy.prefersPaved)

        val future = json.decodeFromString(
            RoutePreferences.serializer(),
            """{"avoidTolls":false,"avoidHighways":true,"curviness":"super_future","prefersPaved":true}"""
        )
        assertTrue(future.avoidHighways)
        assertEquals(RouteCurviness.FAST, future.curviness)
        assertTrue(future.prefersPaved)

        val twisty = RoutePreferences(avoidTolls = true, curviness = RouteCurviness.TWISTY, prefersPaved = true)
        assertEquals(twisty, json.decodeFromString(RoutePreferences.serializer(), json.encodeToString(twisty)))
    }

    @Test
    fun motorcycleCostingMatchesExactValues() {
        val fast = MotorcycleCosting.from(RoutePreferences(curviness = RouteCurviness.FAST))
        assertEquals(0.5, fast.useCurvature)
        assertEquals(0.5, fast.useHighways)
        assertNull(fast.useTracks)
        assertNull(fast.useTrails)

        val flowing = MotorcycleCosting.from(RoutePreferences(curviness = RouteCurviness.FLOWING))
        assertEquals(0.75, flowing.useCurvature)
        assertEquals(0.3, flowing.useHighways)

        val twisty = MotorcycleCosting.from(RoutePreferences(curviness = RouteCurviness.TWISTY, prefersPaved = true))
        assertEquals(1.0, twisty.useCurvature)
        assertEquals(0.1, twisty.useHighways)
        assertEquals(0.0, twisty.useTracks)
        assertEquals(0.0, twisty.useTrails)

        val avoid = MotorcycleCosting.from(RoutePreferences(curviness = RouteCurviness.TWISTY, avoidHighways = true))
        assertEquals(0.0, avoid.useHighways)
    }

    @Test
    fun onDeviceRouteRequestOmitsDefaultsAndEmitsNonDefaultStyle() {
        val a = Coordinate.of(28.60, 77.20)!!
        val b = Coordinate.of(28.65, 77.25)!!
        val defaultJson = OnDeviceRouteRequest.json(DirectionsQuery(a, b))
        assertFalse(defaultJson.contains("use_curvature"))
        assertFalse(defaultJson.contains("use_tracks"))

        val styledJson = OnDeviceRouteRequest.json(
            DirectionsQuery(a, b, curviness = RouteCurviness.TWISTY, prefersPaved = true)
        )
        assertTrue(styledJson.contains("\"use_curvature\":1.0"))
        assertTrue(styledJson.contains("\"use_highways\":0.1"))
        assertTrue(styledJson.contains("\"use_tracks\":0.0"))
        assertTrue(styledJson.contains("\"use_trails\":0.0"))
    }

    @Test
    fun twistinessFlowingPicksHighestScoreWithinTimeLimitAndBreaksTies() {
        assertEquals(
            1,
            Twistiness.flowing(listOf(20.0 to 100.0, 50.0 to 160.0, 500.0 to 161.0))
        )
        assertEquals(
            2,
            Twistiness.flowing(listOf(40.0 to 120.0, 80.0 to 150.0, 80.0 to 130.0))
        )
        assertNull(Twistiness.flowing(emptyList()))
    }

    @Test
    fun gpxPlanPreservesRouteStyleAndHandlesLegacyPlans() {
        val dest = Favourite(label = "Hills", coordinate = Coordinate.of(28.70, 77.30)!!)
        val plan = RidePlan(
            name = "Sunday twisties",
            destination = dest,
            preferences = RoutePreferences(avoidTolls = true, curviness = RouteCurviness.FLOWING, prefersPaved = true)
        )
        val xml = GPXExport.plan(plan)
        val decoded = GPXExport.readPlan(xml.toByteArray())!!
        assertEquals(RouteCurviness.FLOWING, decoded.preferences.curviness)
        assertTrue(decoded.preferences.prefersPaved)
        assertTrue(decoded.preferences.avoidTolls)

        val legacyXml = xml.replace(""" curviness="flowing" prefersPaved="true"""", "")
        val legacyDecoded = GPXExport.readPlan(legacyXml.toByteArray())!!
        assertEquals(RouteCurviness.FAST, legacyDecoded.preferences.curviness)
        assertFalse(legacyDecoded.preferences.prefersPaved)
    }
}
