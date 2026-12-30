package com.clusternav.android.history

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.ui.history.RideRecapCardRenderer
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.history.RideAbout
import com.clusternav.core.history.RideSummary
import com.clusternav.core.history.RideTrack
import com.clusternav.core.history.TrackPoint
import com.clusternav.core.routing.GPXExport
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PrivacyExportTests {

    @Test
    fun trimmedGpxAndPictureLeaveOutDestinationName() {
        val secretTitle = "Secret Home Address 42"
        val rideId = com.clusternav.core.session.RideId(UUID.randomUUID().toString())
        val start = Coordinate.of(28.6000, 77.2000)!!
        val points = (0..30).map { i -> start.moved(i * 100.0, 0.0)!! }
        val track = RideTrack(
            rideId = rideId,
            points = points.mapIndexed { i, c ->
                TrackPoint(c.latitude, c.longitude, 1_767_000_000_000L + i * 5_000L, 12.0, 200.0)
            }
        )
        val ride = RideSummary(
            id = rideId,
            title = secretTitle,
            startedAtMs = 1_767_000_000_000L,
            lastObservedAtMs = 1_767_000_150_000L,
            activeSeconds = 150.0,
            estimatedMetres = 3_000.0,
            outcome = RideSummary.Outcome.COMPLETED,
            revision = 1,
            consentEpoch = "local",
            about = RideAbout(title = secretTitle, isFree = false, inGroup = false)
        )

        val trimmed = GPXExport.withoutEnds(track.coordinates, track.gapIndices, emptyList(), UUID.fromString(rideId.raw))!!
        val xml = GPXExport.route("", trimmed.points, trimmed.gaps, emptyList())
        assertFalse("Trimmed GPX must omit destination name", xml.contains(secretTitle))
        assertFalse("Trimmed GPX must omit <name> tags when blank", xml.contains("<name>"))

        val spec = RideRecapCardRenderer.buildSpec(ride)
        assertFalse("Card title must not contain destination name", spec.titleText.contains(secretTitle))
        assertTrue("Card footer should name ClusterNav", spec.footerText.contains("ClusterNav"))
        assertTrue("Card output filename should be Ride.png", spec.fileName == "Ride.png")

        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val png = RideRecapCardRenderer.renderPng(ctx, ride, track)
        assertTrue(png.exists() && png.name == "Ride.png")
    }
}
