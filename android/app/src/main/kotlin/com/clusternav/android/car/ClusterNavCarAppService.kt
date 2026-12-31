package com.clusternav.android.car

import android.content.pm.ApplicationInfo
import androidx.car.app.CarAppService
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator
import com.clusternav.android.BuildConfig
import com.clusternav.android.R

class ClusterNavCarAppService : CarAppService() {
    override fun createHostValidator(): HostValidator {
        val isDebug = BuildConfig.DEBUG || (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        return if (isDebug) {
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(R.array.car_hosts_allowlist)
                .build()
        }
    }

    override fun onCreateSession(): Session = ClusterNavCarSession()
}
