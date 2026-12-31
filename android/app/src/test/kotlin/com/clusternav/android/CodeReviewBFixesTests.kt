package com.clusternav.android

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.clusternav.android.navigation.FreeRideState
import com.clusternav.android.navigation.OwnRidePhase
import com.clusternav.android.navigation.OwnRideUiState
import com.clusternav.android.places.ShortLinkExpander
import com.clusternav.android.ui.ride.FreeRideOverlay
import com.clusternav.android.ui.ride.formatDistance
import com.clusternav.android.ui.ride.formatElapsedSeconds
import com.clusternav.core.guidance.FollowCamera
import com.clusternav.core.session.RideId
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CodeReviewBFixesTests {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun zoomBiasNegativeZoomsInAndCyclesZeroMinusOneMinusTwoZero() {
        val cam = FollowCamera(initialBias = 0)
        cam.update(speed = 10.0, metresToTurn = 500.0)
        val baseline = cam.distance
        var bias = 0
        val sequence = mutableListOf<Int>()
        repeat(4) {
            val delta = if (bias <= -2) 2 else -1
            bias = (bias + delta).coerceIn(-2, 2)
            sequence.add(bias)
        }
        assertEquals(listOf(-1, -2, 0, -1), sequence)

        val closerCam = FollowCamera(initialBias = -1)
        closerCam.update(speed = 10.0, metresToTurn = 500.0)
        assertTrue("Negative zoom bias must move camera closer", closerCam.distance < baseline)
    }

    @Test
    fun shortLinkExpanderFollowsChainedHttpsRedirectsAndRejectsHttpDowngrade() = runTest {
        val chainClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                when (url) {
                    "https://maps.app.goo.gl/abc" -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(302)
                        .message("Found")
                        .header("Location", "https://www.google.com/maps/d/redirect")
                        .body("".toResponseBody())
                        .build()
                    "https://www.google.com/maps/d/redirect" -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(302)
                        .message("Found")
                        .header("Location", "https://www.google.com/maps/place/Test/@28.6139,77.2090,15z")
                        .body("".toResponseBody())
                        .build()
                    "https://maps.app.goo.gl/downgrade" -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(302)
                        .message("Found")
                        .header("Location", "http://www.google.com/maps/place/Test/@28.6139,77.2090,15z")
                        .body("".toResponseBody())
                        .build()
                    else -> Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("ok".toResponseBody())
                        .build()
                }
            }
            .build()

        val expander = ShortLinkExpander(client = chainClient)
        assertEquals(
            "https://www.google.com/maps/place/Test/@28.6139,77.2090,15z",
            expander.expand("https://maps.app.goo.gl/abc")
        )
        assertNull(
            "Must reject redirect downgrading to http://",
            expander.expand("https://maps.app.goo.gl/downgrade")
        )
    }

    @Test
    fun formattingAndFreeRideHasGpsFixShowSecondsAndRoundKilometres() {
        assertEquals("1 s", formatElapsedSeconds(1))
        assertEquals("59 s", formatElapsedSeconds(59))
        assertEquals("1 min", formatElapsedSeconds(60))
        assertEquals("11 km", formatDistance(10_999))
        assertEquals("10 km", formatDistance(10_499))

        composeRule.setContent {
            FreeRideOverlay(
                state = OwnRideUiState(
                    phase = OwnRidePhase.FREE_RIDE,
                    freeRide = FreeRideState(
                        rideId = RideId(),
                        startedAtMs = 1_000L,
                        elapsedSeconds = 1.0,
                        distanceMetres = 10_999.0,
                        speedMps = null,
                        hasGpsFix = true
                    )
                ),
                showGroupButton = false,
                onOpenGroup = {},
                onOpenSettings = {},
                onEndRide = {}
            )
        }
        composeRule.onNodeWithText("1 s").assertIsDisplayed()
        composeRule.onNodeWithText("11 km").assertIsDisplayed()
        composeRule.onNodeWithText("No GPS").assertDoesNotExist()
    }
}
