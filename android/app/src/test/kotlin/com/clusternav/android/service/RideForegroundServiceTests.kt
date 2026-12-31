package com.clusternav.android.service

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.LocationManager
import androidx.test.core.app.ApplicationProvider
import com.clusternav.android.ClusterNavApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        lm.setLocationEnabled(true)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        (app as? ClusterNavApplication)?.container?.isAppInForeground = true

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
        assertTrue(RideForegroundService.isRunning)
        validController.destroy()
        assertFalse(RideForegroundService.isRunning)
    }

    @Test
    fun updateRideNotificationDoesNotStartForegroundService() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(app).clearStartedServices()
        RideForegroundService.updateRideNotification(app)
        assertNull("updateRideNotification must notify via NotificationManager, not startForegroundService", shadowOf(app).nextStartedService)
    }

    @Test
    @Config(sdk = [35])
    fun refusesLocationFgsWhenGpsOffOrBackgroundSkipsOrphanNotificationAndHandlesTimeout() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val lm = shadowOf(app.getSystemService(Context.LOCATION_SERVICE) as LocationManager)
        val container = (app as? ClusterNavApplication)?.container

        shadowOf(app).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        lm.setLocationEnabled(false)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, false)
        lm.setProviderEnabled(LocationManager.NETWORK_PROVIDER, false)
        container?.isAppInForeground = true
        RideForegroundService.stop(app)

        assertEquals("GPS off must yield 0 FGS type without BT", 0, RideForegroundService.computeAllowedForegroundServiceType(app))
        assertFalse(RideForegroundService.start(app, "Ride", "Active"))
        assertNotNull(RideForegroundService.refusalReason.value)
        assertNull(shadowOf(app).nextStartedService)

        // With GPS on but app in background, start() must refuse.
        lm.setLocationEnabled(true)
        lm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        container?.isAppInForeground = false
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION, RideForegroundService.computeAllowedForegroundServiceType(app))
        assertFalse(RideForegroundService.start(app, "Ride", "Active"))
        assertNotNull(RideForegroundService.refusalReason.value)

        // updateRideNotification when service is NOT running must not post an orphan notification.
        nm.cancelAll()
        RideForegroundService.updateRideNotification(app)
        assertTrue("Orphan notification must not be posted when service is not running", shadowOf(nm).allNotifications.isEmpty())

        // Foreground start succeeds and timeout stops + cancels notification + records refusalReason.
        container?.isAppInForeground = true
        assertTrue(RideForegroundService.start(app, "Ride", "Active"))
        assertNull(RideForegroundService.refusalReason.value)

        val controller = Robolectric.buildService(RideForegroundService::class.java).create()
        val svc = controller.get()
        svc.onStartCommand(
            Intent(app, RideForegroundService::class.java).apply {
                action = RideForegroundService.ACTION_START
                putExtra(RideForegroundService.EXTRA_TITLE, "Ride")
                putExtra(RideForegroundService.EXTRA_DETAIL, "Active")
            },
            0,
            7
        )
        assertTrue(RideForegroundService.isRunning)
        svc.onTimeout(7, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        assertFalse(RideForegroundService.isRunning)
        assertNotNull(RideForegroundService.refusalReason.value)
        assertTrue(shadowOf(svc).isStoppedBySelf)
        assertTrue(shadowOf(nm).allNotifications.isEmpty())
        controller.destroy()
    }
}
