package com.clusternav.android.service

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.clusternav.android.MainActivity
import com.clusternav.android.ui.ride.formatDistance
import com.clusternav.android.ui.ride.maneuverLabel
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.session.RideHealth

object RideNotificationBuilder {
    const val CHANNEL_ID = "clusternav_ride"
    const val ACTION_ROAD_BLOCKED = "com.clusternav.android.ACTION_ROAD_BLOCKED"
    const val ACTION_SKIP_STOP = "com.clusternav.android.ACTION_SKIP_STOP"

    fun build(
        context: Context,
        snapshot: NavigationSnapshot?,
        health: RideHealth?,
        bikeConnected: Boolean,
        hasStop: Boolean,
        freeRideStartedAtMs: Long? = null,
        freeRideRecording: Boolean? = null,
        medicalLine: String? = null
    ): Notification {
        val medicalSuffix = medicalLine?.trim()?.takeIf { it.isNotEmpty() }?.let { " · Medical: $it" }.orEmpty()
        val openApp = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_directions)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)

        val bikeLabel = if (bikeConnected) "Bike connected" else "Bike not connected"

        if (freeRideStartedAtMs != null) {
            val detail = when (freeRideRecording) {
                true -> "Recording your ride · $bikeLabel"
                false -> "Not recording · $bikeLabel"
                null -> bikeLabel
            }
            return builder
                .setContentTitle("Just ride")
                .setContentText(detail + medicalSuffix)
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setWhen(freeRideStartedAtMs)
                .build()
        }

        // Never show a stale turn arrow or GPS-gap estimate on the Lock Screen.
        val eligible = health?.directionEligible == true &&
            snapshot != null &&
            (snapshot.state == NavigationState.Active || snapshot.state == NavigationState.Arrived)
        if (!eligible) {
            val pausedTitle = when {
                health?.estimating == true -> "No GPS"
                snapshot?.state == NavigationState.Rerouting -> "Rerouting…"
                health?.items?.any { it.kind == RideHealth.Kind.POSITION } == true -> "No GPS"
                else -> "Paused"
            }
            val statusText = if (health?.estimating == true) {
                "No GPS signal"
            } else {
                health?.primary?.message ?: "Guidance paused"
            }
            return builder
                .setContentTitle("ClusterNav · $pausedTitle")
                .setContentText("$statusText · $bikeLabel$medicalSuffix")
                .build()
        }

        if (snapshot.state == NavigationState.Arrived) {
            return builder
                .setContentTitle("You have arrived")
                .setContentText(bikeLabel + medicalSuffix)
                .build()
        }

        val step = snapshot.step?.takeIf {
            it.maneuver != com.clusternav.core.protocol.Maneuver.UNSUPPORTED && it.distanceMetres >= 0
        }
        val title = if (step != null) {
            "${formatDistance(step.distanceMetres)} · ${maneuverLabel(step.maneuver, step.roundaboutExit)}"
        } else {
            "Navigating"
        }
        val detail = buildString {
            step?.roadText?.takeIf { it.isNotBlank() }?.let { append("$it · ") }
            snapshot.remainingMetres?.let { append("${formatDistance(it)} left · ") }
            append(bikeLabel)
            append(medicalSuffix)
        }
        builder.setContentTitle(title).setContentText(detail)

        val blockedIntent = PendingIntent.getBroadcast(
            context,
            1,
            Intent(context, RideActionReceiver::class.java).setAction(ACTION_ROAD_BLOCKED),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        builder.addAction(0, "Road blocked", blockedIntent)

        if (hasStop) {
            val skipIntent = PendingIntent.getBroadcast(
                context,
                2,
                Intent(context, RideActionReceiver::class.java).setAction(ACTION_SKIP_STOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, "Skip stop", skipIntent)
        }

        return builder.build()
    }
}
