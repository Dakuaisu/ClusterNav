package com.clusternav.android.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.clusternav.android.ClusterNavApplication

class RideActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? ClusterNavApplication ?: return
        when (intent.action) {
            RideNotificationBuilder.ACTION_ROAD_BLOCKED -> app.container.ownNavigation.blockRoadAhead(500.0)
            RideNotificationBuilder.ACTION_SKIP_STOP -> app.container.ownNavigation.skipStop()
        }
    }
}
