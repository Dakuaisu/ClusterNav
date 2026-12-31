package com.clusternav.android.googlemaps

import android.content.ComponentName
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.clusternav.android.ClusterNavApplication
import com.clusternav.core.googlemaps.GoogleMapsNotificationParser

class ClusterNotificationListener : NotificationListenerService() {

    private val bridge: GoogleMapsBridge?
        get() = (application as? ClusterNavApplication)?.container?.googleMapsBridge

    override fun onListenerConnected() {
        super.onListenerConnected()
        activeInstance = this
        activeNotificationsProvider = {
            if (bridge?.isRunning?.value != true) {
                emptyList()
            } else {
                runCatching { activeNotifications }.getOrNull()
                    ?.filter { it.packageName == GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE }
                    ?.map { NotificationExtractor.extract(this, it, includePngBytes = false) }
            }
        }
        bridge?.onListenerConnected()
        if (bridge?.isRunning?.value == true) {
            val active = runCatching { activeNotifications }.getOrNull().orEmpty()
            active.filter { it.packageName == GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE }
                .forEach { onNotificationPosted(it) }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        if (sbn.packageName != GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE) return
        val activeBridge = bridge ?: return
        if (!activeBridge.isRunning.value) return
        val includePng = activeBridge.captureEnabled.value
        val extracted = NotificationExtractor.extract(this, sbn, includePngBytes = includePng)
        activeBridge.onNotificationPosted(extracted.raw, extracted.iconPngBytes)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        sbn ?: return
        bridge?.onNotificationRemoved(sbn.packageName, sbn.key)
    }

    override fun onListenerDisconnected() {
        if (activeInstance === this) {
            activeInstance = null
            activeNotificationsProvider = null
        }
        bridge?.onListenerDisconnected()
        if (NotificationAccessHelper.isGranted(this)) {
            runCatching { requestRebind(ComponentName(this, ClusterNotificationListener::class.java)) }
        }
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (activeInstance === this) {
            activeInstance = null
            activeNotificationsProvider = null
        }
        super.onDestroy()
    }

    companion object {
        @Volatile
        private var activeInstance: ClusterNotificationListener? = null

        @Volatile
        var activeNotificationsProvider: (() -> List<ExtractedNotification>?)? = null
    }
}
