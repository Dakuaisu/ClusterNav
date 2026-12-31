package com.clusternav.android.widgets

import android.content.Context
import android.content.Intent
import androidx.compose.ui.unit.dp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.clusternav.android.BuildConfig
import com.clusternav.android.MainActivity

internal data class QuickRideAction(val label: String, val intentAction: String)

class QuickRideWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snap = WidgetSnapshotStore.read(context)
        val actions = buildActions(snap, BuildConfig.RELAY_HOST)
        fun intentFor(action: String) = Intent(context, MainActivity::class.java).apply {
            this.action = action
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        provideContent {
            Column(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(ColorProvider(androidx.compose.ui.graphics.Color(0xFF101622)))
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "ClusterNav",
                    style = TextStyle(
                        color = ColorProvider(androidx.compose.ui.graphics.Color(0xFF22D3EE)),
                        fontWeight = FontWeight.Bold
                    )
                )
                Row {
                    actions.forEachIndexed { idx, act ->
                        if (idx > 0) Spacer(GlanceModifier.width(4.dp))
                        Text(
                            act.label,
                            modifier = GlanceModifier
                                .clickable(actionStartActivity(intentFor(act.intentAction)))
                                .padding(horizontal = 8.dp, vertical = 12.dp),
                            style = TextStyle(color = ColorProvider(androidx.compose.ui.graphics.Color.White))
                        )
                    }
                }
            }
        }
    }

    companion object {
        internal fun buildActions(snap: WidgetSnapshot, relayHost: String): List<QuickRideAction> = buildList {
            if (snap.hasHome) {
                add(QuickRideAction("Home", "com.clusternav.android.SHORTCUT_HOME"))
            }
            if (snap.hasWork) {
                add(QuickRideAction("Work", "com.clusternav.android.SHORTCUT_WORK"))
            }
            add(QuickRideAction("Just ride", "com.clusternav.android.SHORTCUT_FREE_RIDE"))
            if (relayHost.isNotBlank()) {
                add(QuickRideAction("Group", "com.clusternav.android.SHORTCUT_GROUP"))
            }
        }
    }
}

class QuickRideWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = QuickRideWidget()
}
