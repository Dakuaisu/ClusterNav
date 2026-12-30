package com.clusternav.android.service

import android.Manifest
import android.app.Application
import android.app.Service
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RideForegroundServiceTests {

    @Test
    fun returnsZeroTypeOnApi34WithoutBtOrLocationAndStopsInsteadOfStarting() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).denyPermissions(
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )

        assertEquals(0, RideForegroundService.computeAllowedForegroundServiceType(app))

        RideForegroundService.start(app, "Ride", "Active")
        assertNull("start() must not enqueue FGS when type is 0", shadowOf(app).nextStartedService)

        val svcController = Robolectric.buildService(RideForegroundService::class.java).create()
        val svc = svcController.get()
        val startResult = svc.onStartCommand(
            Intent(app, RideForegroundService::class.java).apply {
                action = RideForegroundService.ACTION_START
                putExtra(RideForegroundService.EXTRA_TITLE, "Ride")
            },
            0,
            1
        )
        assertEquals(Service.START_NOT_STICKY, startResult)
        assertTrue(shadowOf(svc).isStoppedBySelf)
        assertNull(shadowOf(svc).lastForegroundNotification)
        svcController.destroy()
    }

    @Test
    fun rejectsNullAndUnknownActionsAndUsesNotStickyEvenWhenPermitted() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)

        val nullController = Robolectric.buildService(RideForegroundService::class.java).create()
        assertEquals(Service.START_NOT_STICKY, nullController.get().onStartCommand(null, 0, 1))
        assertTrue(shadowOf(nullController.get()).isStoppedBySelf)
        nullController.destroy()

        val unknownController = Robolectric.buildService(RideForegroundService::class.java).create()
        val unknownIntent = Intent(app, RideForegroundService::class.java).apply { action = "com.example.BOGUS" }
        assertEquals(Service.START_NOT_STICKY, unknownController.get().onStartCommand(unknownIntent, 0, 1))
        assertTrue(shadowOf(unknownController.get()).isStoppedBySelf)
        unknownController.destroy()

        val validController = Robolectric.buildService(RideForegroundService::class.java).create()
        val validIntent = Intent(app, RideForegroundService::class.java).apply {
            action = RideForegroundService.ACTION_START
            putExtra(RideForegroundService.EXTRA_TITLE, "Navigating")
            putExtra(RideForegroundService.EXTRA_DETAIL, "Turn-by-turn directions active")
        }
        assertEquals(Service.START_NOT_STICKY, validController.get().onStartCommand(validIntent, 0, 1))
        assertFalse(shadowOf(validController.get()).isStoppedBySelf)
        validController.destroy()
    }

    @Test
    fun updateRideNotificationDoesNotStartForegroundService() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(app).clearStartedServices()
        RideForegroundService.updateRideNotification(app)
        assertNull("updateRideNotification must notify via NotificationManager, not startForegroundService", shadowOf(app).nextStartedService)
    }
}
