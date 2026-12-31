package com.clusternav.wear

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope

class WearMainActivity : ComponentActivity() {
    private var permissionCallback: ((Boolean) -> Unit)? = null
    private lateinit var model: WearCompanionModel

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        permissionCallback?.invoke(granted)
        permissionCallback = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val nav = WearNavigationSession(
            AndroidWearLocationPermission(this) { cb ->
                permissionCallback = cb
                permissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            }
        )
        model = WearCompanionModel(
            navigation = nav,
            transport = PlayServicesWearTransport(this),
            haptics = AndroidWearHapticPlayer(this),
            scope = lifecycleScope
        )
        setContent {
            WearRideScreen(model)
        }
    }

    override fun onStart() {
        super.onStart()
        model.navigation.setForeground(true)
    }

    override fun onStop() {
        model.navigation.setForeground(false)
        super.onStop()
    }

    override fun onDestroy() {
        model.stop()
        super.onDestroy()
    }
}
