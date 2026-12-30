package com.clusternav.android.widgets

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WidgetSnapshotPrivacyTests {

    @Test
    fun widgetSnapshotStoresNoCoordinatesAndRemovesLegacyKeys() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val prefs = ctx.getSharedPreferences("clusternav_widget_snapshot", Context.MODE_PRIVATE)
        prefs.edit().putString("parkedCoords", "28.6139, 77.2090").apply()

        WidgetSnapshotStore.write(
            context = ctx,
            parkedAtMs = 1_767_000_000_000L,
            mayHaveMoved = true,
            hasHome = true,
            hasWork = false
        )
        val all = prefs.all
        assertFalse("Widget prefs must not contain parkedCoords key", all.containsKey("parkedCoords"))
        assertFalse("Widget prefs must not contain legacy hasParked key", all.containsKey("hasParked"))
        for ((k, v) in all) {
            val s = v?.toString().orEmpty()
            assertFalse("Widget pref $k leaked latitude: $s", s.contains("28.61"))
            assertFalse("Widget pref $k leaked longitude: $s", s.contains("77.20"))
        }
        val read = WidgetSnapshotStore.read(ctx)
        assertTrue(read.hasParkedBike)
        assertTrue(read.mayHaveMoved)
        assertTrue(read.parkedSummary().contains("May have moved"))
        assertFalse(read.parkedSummary().contains("28.61"))
    }
}
