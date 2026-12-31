package com.clusternav.wear

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class WearAppContainer(app: Application) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val transport = PlayServicesWearTransport(app)
    val haptics = AndroidWearHapticPlayer(app)
    val navigation = WearNavigationSession(
        onActiveChanged = { active ->
            if (active) {
                WearNavigationService.start(app)
            } else {
                WearNavigationService.stop(app)
            }
        }
    )
    val model = WearCompanionModel(
        navigation = navigation,
        transport = transport,
        haptics = haptics,
        scope = scope,
        onBackgroundAlert = { cue, snapshot ->
            WearNavigationService.postBackgroundAlert(app, cue, snapshot)
        },
        onClearBackgroundAlert = {
            WearNavigationService.cancelAlert(app)
        }
    )
}

class WearApplication : Application() {
    lateinit var container: WearAppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = WearAppContainer(this)
    }
}
