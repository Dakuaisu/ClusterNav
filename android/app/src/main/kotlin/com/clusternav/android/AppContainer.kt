package com.clusternav.android

import android.content.Context
import android.os.Build
import com.clusternav.android.ble.AndroidBleLink
import com.clusternav.android.ble.BikeLinkController
import com.clusternav.android.ble.HondaKeyStore
import com.clusternav.android.googlemaps.GoogleMapsBridge
import com.clusternav.android.status.PhoneStatusProvider
import com.clusternav.android.ui.bike.BikeReportsStore
import com.clusternav.core.diagnostics.DiagnosticsLog
import com.clusternav.core.domain.RideClock
import com.clusternav.core.domain.SystemRideClock
import com.clusternav.core.guidance.DrivingSidePreference
import com.clusternav.core.protocol.GeneralStatusProfile
import com.clusternav.core.session.PhoneStatus
import com.clusternav.core.session.SessionConfiguration
import com.clusternav.core.session.SessionCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext
    val prefs = appContext.getSharedPreferences("clusternav_prefs", Context.MODE_PRIVATE)
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val clock: RideClock = SystemRideClock()
    val diagnosticsLog = DiagnosticsLog(capacity = 500)
    val bikeReportsStore = BikeReportsStore(appContext.noBackupFilesDir)
    val hondaKeyStore = HondaKeyStore(appContext)
    var drivingSidePreference: DrivingSidePreference = DrivingSidePreference.AUTOMATIC
    val coordinator = SessionCoordinator(
        clock = clock,
        configuration = SessionConfiguration(
            statusProfile = if (prefs.getBoolean(AndroidBleLink.KEY_STATUS_DISABLED_BY_USER, false)) {
                null
            } else {
                GeneralStatusProfile.LEGACY_55
            }
        )
    ).apply {
        phoneStatus = PhoneStatus(phoneModel = Build.MODEL?.take(24) ?: "Android")
        onIntentChange = { diagnosticsLog.record(DiagnosticsLog.Event.Dashboard(DiagnosticsLog.DashboardSummary.from(it)), clock.now) }
    }
    val phoneStatusProvider = PhoneStatusProvider(appContext, clock, coordinator)
    val bikeLink: BikeLinkController = AndroidBleLink(
        context = appContext,
        scope = appScope,
        clock = clock,
        coordinator = coordinator,
        prefs = prefs,
        hondaKeyStore = hondaKeyStore,
        onRefreshPhoneStatus = { phoneStatusProvider.refresh() }
    )
    val googleMapsBridge = GoogleMapsBridge(
        context = appContext,
        clock = clock,
        coordinator = coordinator,
        drivingSideProvider = { drivingSidePreference.resolved() }
    )
}
