package com.clusternav.android.googlemaps

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.clusternav.android.ClusterNavApplication
import com.clusternav.core.googlemaps.GoogleMapsNotificationParser
import com.clusternav.core.googlemaps.RawNavigationNotification

class ClusterNotificationListener : NotificationListenerService() {

    private val bridge: GoogleMapsBridge?
        get() = (application as? ClusterNavApplication)?.container?.googleMapsBridge

    override fun onListenerConnected() {
        super.onListenerConnected()
        val active = runCatching { activeNotifications }.getOrNull().orEmpty()
        active.firstOrNull { it.packageName == GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE }
            ?.let { onNotificationPosted(it) }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        if (sbn.packageName != GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE) return
        val notification = sbn.notification ?: return
        val extras = notification.extras
        val raw = RawNavigationNotification(
            packageName = sbn.packageName,
            postedAtWallMs = sbn.postTime,
            isOngoing = (notification.flags and Notification.FLAG_ONGOING_EVENT) != 0 || sbn.isOngoing,
            title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            subText = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString(),
            bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
            infoText = extras?.getCharSequence(Notification.EXTRA_INFO_TEXT)?.toString(),
            contentDescription = notification.tickerText?.toString()
        )
        bridge?.onNotificationPosted(raw)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        sbn ?: return
        bridge?.onNotificationRemoved(sbn.packageName)
    }

    override fun onListenerDisconnected() {
        bridge?.onListenerDisconnected()
        super.onListenerDisconnected()
    }
}
