package com.clusternav.wear

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.wear.ambient.AmbientLifecycleObserver

class WearMainActivity : ComponentActivity() {
    private lateinit var model: WearCompanionModel
    private var isAmbient by mutableStateOf(false)
    private var burnInProtection by mutableStateOf(false)
    private var ambientTick by mutableIntStateOf(0)

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {}

    private val ambientObserver = AmbientLifecycleObserver(
        this,
        object : AmbientLifecycleObserver.AmbientLifecycleCallback {
            override fun onEnterAmbient(ambientDetails: AmbientLifecycleObserver.AmbientDetails) {
                isAmbient = true
                burnInProtection = ambientDetails.burnInProtectionRequired
            }

            override fun onUpdateAmbient() {
                ambientTick += 1
            }

            override fun onExitAmbient() {
                isAmbient = false
                burnInProtection = false
            }
        }
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        model = (application as WearApplication).container.model
        lifecycle.addObserver(ambientObserver)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            WearRideScreen(
                model = model,
                isAmbient = isAmbient,
                burnInProtection = burnInProtection,
                ambientTick = ambientTick
            )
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
}
