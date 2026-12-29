package com.clusternav.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Navigation
import androidx.compose.material.icons.rounded.TwoWheeler
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.clusternav.android.ui.bike.BikeScreen
import com.clusternav.android.ui.bike.BikeSetupScreen
import com.clusternav.android.ui.bike.DashboardReportScreen
import com.clusternav.android.ui.diagnostics.BluetoothConsoleScreen
import com.clusternav.android.ui.diagnostics.DiagnosticsScreen
import com.clusternav.android.ui.diagnostics.ManualChecklistScreen
import com.clusternav.android.ui.googlemaps.GoogleMapsScreen
import com.clusternav.android.ui.theme.RideTheme

private enum class MainTab(val label: String) {
    RIDE("Ride"),
    BIKE("Bike"),
    DIAGNOSTICS("Diagnostics")
}

private enum class SubScreen {
    NONE,
    BIKE_CHECK,
    UNSUPPORTED_REPORT,
    BT_CONSOLE,
    MANUAL_CHECKLIST
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as ClusterNavApplication).container
        setContent {
            RideTheme {
                AppShell(container)
            }
        }
    }
}

@Composable
private fun AppShell(container: AppContainer) {
    var tab by remember { mutableStateOf(MainTab.RIDE) }
    var sub by remember { mutableStateOf(SubScreen.NONE) }

    when (sub) {
        SubScreen.BIKE_CHECK -> {
            BikeSetupScreen(
                bikeLink = container.bikeLink,
                coordinator = container.coordinator,
                reportsStore = container.bikeReportsStore,
                onBack = { sub = SubScreen.NONE }
            )
            return
        }
        SubScreen.UNSUPPORTED_REPORT -> {
            DashboardReportScreen(onBack = { sub = SubScreen.NONE })
            return
        }
        SubScreen.BT_CONSOLE -> {
            BluetoothConsoleScreen(
                bikeLink = container.bikeLink,
                coordinator = container.coordinator,
                onBack = { sub = SubScreen.NONE }
            )
            return
        }
        SubScreen.MANUAL_CHECKLIST -> {
            ManualChecklistScreen(
                bikeLink = container.bikeLink,
                coordinator = container.coordinator,
                onBack = { sub = SubScreen.NONE }
            )
            return
        }
        SubScreen.NONE -> Unit
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == MainTab.RIDE,
                    onClick = { tab = MainTab.RIDE },
                    icon = { Icon(Icons.Rounded.Navigation, contentDescription = null) },
                    label = { Text(MainTab.RIDE.label) }
                )
                NavigationBarItem(
                    selected = tab == MainTab.BIKE,
                    onClick = { tab = MainTab.BIKE },
                    icon = { Icon(Icons.Rounded.TwoWheeler, contentDescription = null) },
                    label = { Text(MainTab.BIKE.label) }
                )
                NavigationBarItem(
                    selected = tab == MainTab.DIAGNOSTICS,
                    onClick = { tab = MainTab.DIAGNOSTICS },
                    icon = { Icon(Icons.Rounded.Build, contentDescription = null) },
                    label = { Text(MainTab.DIAGNOSTICS.label) }
                )
            }
        }
    ) { padding ->
        Box(modifier = Modifier.padding(padding)) {
            when (tab) {
                MainTab.RIDE -> GoogleMapsScreen(bridge = container.googleMapsBridge)
                MainTab.BIKE -> BikeScreen(
                    bikeLink = container.bikeLink,
                    coordinator = container.coordinator,
                    onOpenBikeCheck = { sub = SubScreen.BIKE_CHECK },
                    onOpenUnsupportedReport = { sub = SubScreen.UNSUPPORTED_REPORT }
                )
                MainTab.DIAGNOSTICS -> DiagnosticsScreen(
                    bikeLink = container.bikeLink,
                    coordinator = container.coordinator,
                    diagnosticsLog = container.diagnosticsLog,
                    googleMapsBridge = container.googleMapsBridge,
                    onOpenConsole = { sub = SubScreen.BT_CONSOLE },
                    onOpenChecklist = { sub = SubScreen.MANUAL_CHECKLIST }
                )
            }
        }
    }
}
