package com.clusternav.android.widgets

import android.content.Context
import androidx.core.content.edit
import androidx.glance.appwidget.updateAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

data class WidgetSnapshot(
    val parkedAtMs: Long? = null,
    val mayHaveMoved: Boolean = false,
    val hasHome: Boolean = false,
    val hasWork: Boolean = false
) {
    val hasParkedBike: Boolean get() = parkedAtMs != null

    fun parkedSummary(): String {
        val at = parkedAtMs ?: return "Tap to save or view spot"
        val time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(at))
        return if (mayHaveMoved) "Saved $time · May have moved" else "Saved $time"
    }
}

object WidgetSnapshotStore {
    const val PREFS_NAME = "clusternav_widget_snapshot"

    fun write(
        context: Context,
        parkedAtMs: Long?,
        mayHaveMoved: Boolean = false,
        hasHome: Boolean,
        hasWork: Boolean
    ) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit {
            remove("parkedCoords")
            remove("hasParked")
            putBoolean("mayHaveMoved", mayHaveMoved)
            putBoolean("hasHome", hasHome)
            putBoolean("hasWork", hasWork)
            if (parkedAtMs != null) {
                putLong("parkedAtMs", parkedAtMs)
            } else {
                remove("parkedAtMs")
            }
        }
        val appContext = context.applicationContext ?: context
        updateScope.launch {
            runCatching { ParkedBikeWidget().updateAll(appContext) }
            runCatching { QuickRideWidget().updateAll(appContext) }
        }
    }

    private val updateScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun read(context: Context): WidgetSnapshot {
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val parkedAt = if (p.contains("parkedAtMs")) p.getLong("parkedAtMs", 0L).takeIf { it > 0L } else null
        return WidgetSnapshot(
            parkedAtMs = parkedAt,
            mayHaveMoved = p.getBoolean("mayHaveMoved", false),
            hasHome = p.getBoolean("hasHome", false),
            hasWork = p.getBoolean("hasWork", false)
        )
    }
}
