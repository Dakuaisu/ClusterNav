package com.clusternav.android.navigation

import android.content.Context
import android.location.Location
import android.location.LocationManager
import com.clusternav.android.ble.ScriptedBikeTransport
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.packs.OfflinePackStore
import com.clusternav.android.packs.RoutingPackSource
import com.clusternav.android.packs.RoutingTiles
import com.clusternav.android.persistence.RecoveryStore
import com.clusternav.android.persistence.RideSettingsStore
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.routing.RouteProbe
import com.clusternav.core.routing.OnDeviceRouteMapper
import com.clusternav.core.session.SessionCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import java.io.File

class FakeRoutingPackSource(
    override val routingTiles: RoutingTiles?,
    private val coversAll: Boolean = true
) : RoutingPackSource {
    override fun routingCovers(place: Coordinate): Boolean = coversAll && routingTiles != null
}

class FakeRawRouteEngine(
    var handler: (String) -> String = { STRAIGHT_ROUTE_JSON }
) : RawRouteEngine {
    var openCount = 0
    var closeCount = 0
    var lastRequest: String? = null

    override fun open(tileDirectory: File, cacheBytes: Long) {
        openCount++
    }

    override fun route(requestJson: String): String {
        lastRequest = requestJson
        return handler(requestJson)
    }

    override fun close() {
        closeCount++
    }

    companion object {
        // Encodes polyline6 along northwards road ~2 km:
        // (28.600000, 77.200000) -> (28.605000, 77.200000) -> (28.605000, 77.205000) -> (28.610000, 77.205000)
        fun encodePolyline6(points: List<Pair<Double, Double>>): String {
            var lastLat = 0L
            var lastLon = 0L
            val sb = StringBuilder()
            fun writeSigned(v: Long) {
                var num = if (v < 0) (v shl 1).inv() else (v shl 1)
                while (num >= 0x20) {
                    sb.append(((0x20L or (num and 0x1FL)) + 63L).toInt().toChar())
                    num = num ushr 5
                }
                sb.append((num + 63L).toInt().toChar())
            }
            for ((lat, lon) in points) {
                val iLat = Math.round(lat * 1_000_000.0)
                val iLon = Math.round(lon * 1_000_000.0)
                writeSigned(iLat - lastLat)
                writeSigned(iLon - lastLon)
                lastLat = iLat
                lastLon = iLon
            }
            return sb.toString()
        }

        val SAMPLE_POINTS = listOf(
            28.6000 to 77.2000,
            28.6050 to 77.2000,
            28.6050 to 77.2050,
            28.6100 to 77.2050
        )

        fun valhallaRouteJson(
            points: List<Pair<Double, Double>> = SAMPLE_POINTS,
            lengthKm: Double = 1.6,
            timeSec: Double = 180.0,
            street: String = "Janpath"
        ): String {
            val shape = encodePolyline6(points).replace("\\", "\\\\").replace("\"", "\\\"")
            return """
                {
                  "trip": {
                    "legs": [
                      {
                        "shape": "$shape",
                        "summary": { "length": $lengthKm, "time": $timeSec },
                        "maneuvers": [
                          { "type": 1, "instruction": "Ride north on $street.", "street_names": ["$street"], "begin_shape_index": 0, "end_shape_index": 1, "length": 0.55, "time": 60 },
                          { "type": 10, "instruction": "Turn right onto Connaught Road.", "street_names": ["Connaught Road"], "begin_shape_index": 1, "end_shape_index": 2, "length": 0.5, "time": 60 },
                          { "type": 15, "instruction": "Turn left onto Outer Circle.", "street_names": ["Outer Circle"], "begin_shape_index": 2, "end_shape_index": 3, "length": 0.55, "time": 60 },
                          { "type": 4, "instruction": "You have arrived at your destination.", "begin_shape_index": 3, "end_shape_index": 3, "length": 0, "time": 0 }
                        ]
                      }
                    ],
                    "summary": { "length": $lengthKm, "time": $timeSec }
                  }
                }
            """.trimIndent()
        }

        val STRAIGHT_ROUTE_JSON: String = valhallaRouteJson()

        fun sampleTiles(dir: File): RoutingTiles {
            dir.mkdirs()
            return RoutingTiles(
                buildId = "test-build-1",
                directory = dir,
                largestTileBytes = 1024L,
                probe = RouteProbe(
                    Coordinate.of(28.6000, 77.2000)!!,
                    Coordinate.of(28.6050, 77.2000)!!
                )
            )
        }
    }
}

fun makeGpsLocation(
    lat: Double,
    lon: Double,
    wallTimeMs: Long,
    accuracyM: Float = 8f,
    speedMps: Float? = null,
    bearingDeg: Float? = null,
    elapsedNanos: Long = android.os.SystemClock.elapsedRealtimeNanos()
): Location = Location(LocationManager.GPS_PROVIDER).apply {
    latitude = lat
    longitude = lon
    time = wallTimeMs
    elapsedRealtimeNanos = elapsedNanos
    accuracy = accuracyM
    if (speedMps != null) speed = speedMps
    if (bearingDeg != null) bearing = bearingDeg
}
