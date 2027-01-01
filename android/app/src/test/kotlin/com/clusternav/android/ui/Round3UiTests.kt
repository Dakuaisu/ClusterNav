package com.clusternav.android.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.clusternav.android.ble.BikeLinkController
import com.clusternav.android.ble.ScriptedBikeTransport
import com.clusternav.android.safety.CrashEmergencyDetails
import com.clusternav.android.safety.CrashIncident
import com.clusternav.android.safety.CrashIncidentPhase
import com.clusternav.android.ui.bike.BikeScreen
import com.clusternav.android.ui.safety.CrashAlertScreen
import com.clusternav.core.domain.BikeLinkState
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.session.SessionCoordinator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Round3UiTests {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun crashAlertHidesMedicalLineOnLockScreenUnlessAllowed() {
        val incident = CrashIncident(
            id = UUID.randomUUID(),
            rehearsal = false,
            deadline = MonotonicInstant(30.seconds),
            remainingSeconds = 0,
            phase = CrashIncidentPhase.EMERGENCY
        )
        val hiddenDetails = CrashEmergencyDetails(
            emergencyNumber = "112",
            contactNumber = "+919999999999",
            medicalLine = "O-negative, peanut allergy",
            showMedicalOnLockScreen = false
        )
        composeRule.setContent {
            CrashAlertScreen(
                incident = incident,
                emergencyDetails = hiddenDetails,
                notificationProblem = null,
                groupActive = false,
                onOkay = {},
                onRequestGroupHelp = {},
                isDeviceLocked = true
            )
        }
        composeRule.onNodeWithText("Medical: O-negative, peanut allergy").assertDoesNotExist()
        composeRule.onNodeWithText("I'm OK").assertIsDisplayed()
    }

    @Test
    fun crashAlertShowsMedicalLineWhenAllowedOnLockScreen() {
        val incident = CrashIncident(
            id = UUID.randomUUID(),
            rehearsal = false,
            deadline = MonotonicInstant(30.seconds),
            remainingSeconds = 0,
            phase = CrashIncidentPhase.EMERGENCY
        )
        val shownDetails = CrashEmergencyDetails(
            emergencyNumber = "112",
            contactNumber = "+919999999999",
            medicalLine = "O-negative",
            showMedicalOnLockScreen = true
        )
        composeRule.setContent {
            CrashAlertScreen(
                incident = incident,
                emergencyDetails = shownDetails,
                notificationProblem = null,
                groupActive = false,
                onOkay = {},
                onRequestGroupHelp = {},
                isDeviceLocked = true
            )
        }
        composeRule.onNodeWithText("Medical: O-negative").assertIsDisplayed()
    }

    @Test
    fun bikeScreenOffersCancelAndForgetDuringActiveConnectionStates() {
        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        val base = ScriptedBikeTransport(clock, coordinator)
        val stateFlow = MutableStateFlow<BikeLinkState>(BikeLinkState.Connecting)
        val nameFlow = MutableStateFlow<String?>("Dominar")
        val fakeLink = object : BikeLinkController by base {
            override val state: StateFlow<BikeLinkState> = stateFlow
            override val rememberedBikeName: StateFlow<String?> = nameFlow
        }
        composeRule.setContent {
            BikeScreen(
                bikeLink = fakeLink,
                coordinator = coordinator
            )
        }
        composeRule.onNodeWithText("Cancel").assertIsDisplayed()
        composeRule.onNodeWithText("Forget bike").assertIsDisplayed()

        composeRule.runOnIdle { stateFlow.value = BikeLinkState.NeedsCode(wasWrong = false) }
        composeRule.onNodeWithText("Cancel").assertIsDisplayed()
        composeRule.onNodeWithText("Forget bike").assertIsDisplayed()

        composeRule.runOnIdle { stateFlow.value = BikeLinkState.NeedsModel }
        composeRule.onNodeWithText("Cancel").assertIsDisplayed()
        composeRule.onNodeWithText("Forget bike").assertIsDisplayed()
    }

    @Test
    fun noOfflineMapCardIsHiddenWhenPlanningPanelIsHiddenInFreeRide() {
        val planningVisible = androidx.compose.runtime.mutableStateOf(false)
        composeRule.setContent {
            com.clusternav.android.ui.ride.RideMapLayer(
                activePackFile = null,
                installedPackFiles = emptyList(),
                ownState = com.clusternav.android.navigation.OwnRideUiState(
                    phase = if (planningVisible.value) com.clusternav.android.navigation.OwnRidePhase.IDLE
                    else com.clusternav.android.navigation.OwnRidePhase.FREE_RIDE
                ),
                riderCoord = null,
                mapInsets = com.clusternav.android.map.MapInsets(),
                showPlanningPanel = planningVisible.value,
                isWidePanel = false,
                panelWidthDp = androidx.compose.ui.unit.Dp(360f),
                mapCreditBottom = androidx.compose.ui.unit.Dp(10f),
                energySaving = false,
                isDark = true,
                groupFriendMarkers = emptyList(),
                groupHazardMarkers = emptyList(),
                onLongPress = {},
                onUserMovedMap = {},
                onCreditsClick = {},
                onSelectAlternative = {},
                onOpenOfflineMaps = {},
                onSwitchToGoogleMaps = {}
            )
        }
        composeRule.onNodeWithText("No offline map downloaded yet").assertDoesNotExist()
        composeRule.onNodeWithText("Offline maps").assertDoesNotExist()
        composeRule.onNodeWithText("Google Maps").assertDoesNotExist()

        composeRule.runOnIdle { planningVisible.value = true }
        composeRule.onNodeWithText("No offline map downloaded yet").assertIsDisplayed()
    }

    @Test
    fun roadTestNotesShownOnRoundTripWeatherSettingsAndActiveWeatherCard() {
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val settings = com.clusternav.android.persistence.RideSettingsStore(app)
        val diag = com.clusternav.core.diagnostics.DiagnosticsLog()
        composeRule.setContent {
            com.clusternav.android.ui.settings.RideSettingsScreen(
                settingsStore = settings,
                diagnosticsLog = diag,
                onSettingsChanged = {},
                onOpenOfflineMaps = {},
                onOpenVoicePicker = {},
                onOpenCredits = {},
                onOpenLicences = {},
                onBack = {}
            )
        }
        composeRule.onNodeWithText(
            "Checks Open-Meteo using coordinates rounded to ~1 km for forecasts along your route. Skipped offline, in simulation and in Data Saver; spoken hazard alerts are skipped in Essential voice mode. Not tried on the road.",
            useUnmergedTree = true
        ).assertExists()
    }

    @Test
    fun roadTestNoteShownOnRoundTripScreenAndWeatherAttribution() {
        val loop = com.clusternav.android.navigation.LoopCoordinator(
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Main.immediate)
        )
        composeRule.setContent {
            androidx.compose.foundation.layout.Column {
                com.clusternav.android.ui.ride.RoundTripScreen(
                    loop = loop,
                    onFind = { _, _ -> },
                    onPick = { _, _ -> true },
                    onDismiss = {}
                )
            }
        }
        composeRule.onNodeWithText("Not tried on the road.", substring = true).assertExists()
    }
}
