package com.clusternav.android

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidRideClockTests {
    @Test
    fun appContainerClockAdvancesWithElapsedRealtimeIncludingDeepSleep() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        val container = AppContainer(ctx)
        val before = container.clock.now
        // ShadowSystemClock advances elapsedRealtimeNanos without advancing System.nanoTime().
        ShadowSystemClock.advanceBy(Duration.ofSeconds(30))
        val after = container.clock.now
        assertTrue("Expected clock to advance >= 30s, got ${after - before}", (after - before) >= 30.seconds)
    }
}
