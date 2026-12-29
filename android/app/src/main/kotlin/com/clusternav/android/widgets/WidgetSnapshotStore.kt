package com.clusternav.android.widgets

import android.content.Context
import java.util.Locale

data class WidgetSnapshot(
    val hasParkedBike: Boolean,
    val parkedCoords: String,
    val hasHome: Boolean,
    val hasWork: Boolean
)

object WidgetSnapshotStore {
    private const val PREFS = "clusternav_widget_snapshot"

    fun write(
        context: Context,
        parkedLat: Double?,
        parkedLon: Double?,
        hasHome: Boolean,
        hasWork: Boolean
    ) {
        val coords = if (parkedLat != null && parkedLon != null) {
            String.format(Locale.ROOT, "%.4f, %.4f", parkedLat, parkedLon)
        } else {
            ""
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("hasParked", parkedLat != null && parkedLon != null)
            .putString("parkedCoords", coords)
            .putBoolean("hasHome", hasHome)
            .putBoolean("hasWork", hasWork)
            .apply()
    }

    fun read(context: Context): WidgetSnapshot {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return WidgetSnapshot(
            hasParkedBike = p.getBoolean("hasParked", false),
            parkedCoords = p.getString("parkedCoords", "").orEmpty(),
            hasHome = p.getBoolean("hasHome", false),
            hasWork = p.getBoolean("hasWork", false)
        )
    }
}
