package com.clusternav.android.googlemaps

import android.content.ComponentName
import android.content.Context
import android.provider.Settings

object NotificationAccessHelper {
    fun isGranted(context: Context): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners"
        ) ?: return false
        val flat = ComponentName(context, ClusterNotificationListener::class.java).flattenToString()
        return enabled.split(':').any { it.equals(flat, ignoreCase = true) }
    }
}
