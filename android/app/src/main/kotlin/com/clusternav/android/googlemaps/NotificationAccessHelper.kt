package com.clusternav.android.googlemaps

import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.provider.Settings

object NotificationAccessHelper {
    fun isGranted(context: Context): Boolean {
        val component = ComponentName(context, ClusterNotificationListener::class.java)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val fromManager = nm?.let { runCatching { it.isNotificationListenerAccessGranted(component) }.getOrNull() }
        if (fromManager == true) return true
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners"
        ) ?: return false
        return enabled.split(':').any { entry ->
            val trimmed = entry.trim()
            trimmed.equals(component.flattenToString(), ignoreCase = true) ||
                ComponentName.unflattenFromString(trimmed) == component
        }
    }
}
