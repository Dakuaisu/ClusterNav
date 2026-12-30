package com.clusternav.android.googlemaps

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.clusternav.android.ClusterNavApplication
import com.clusternav.core.googlemaps.GoogleMapsNotificationParser

class ClusterNotificationListener : NotificationListenerService() {

    private val bridge: GoogleMapsBridge?
        get() = (application as? ClusterNavApplication)?.container?.googleMapsBridge

    override fun onListenerConnected() {
        super.onListenerConnected()
        val active = runCatching { activeNotifications }.getOrNull().orEmpty()
        active.filter { it.packageName == GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE }
            .forEach { onNotificationPosted(it) }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        if (sbn.packageName != GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE) return
        val extracted = NotificationExtractor.extract(this, sbn)
        bridge?.onNotificationPosted(extracted.raw, extracted.iconPngBytes)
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
