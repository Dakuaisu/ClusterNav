package com.clusternav.android.googlemaps

import android.content.Context
import com.clusternav.core.diagnostics.NotificationCaptureBuffer
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.RideClock
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.googlemaps.GoogleMapsClearCause
import com.clusternav.core.googlemaps.GoogleMapsNotificationParser
import com.clusternav.core.googlemaps.GoogleMapsParseResult
import com.clusternav.core.googlemaps.RawNavigationNotification
import com.clusternav.core.guidance.DrivingSide
import com.clusternav.core.navigation.NavigationMode
import com.clusternav.core.navigation.NavigationSource
import com.clusternav.core.navigation.NavigationSourceState
import com.clusternav.core.session.SessionCoordinator
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.TimeZone

class GoogleMapsBridge(
    context: Context,
    private val clock: RideClock,
    private val coordinator: SessionCoordinator,
    private val drivingSideProvider: () -> DrivingSide
) : NavigationSource {
    override val mode: NavigationMode = NavigationMode.GOOGLE_MAPS

    private val _state = MutableStateFlow(
        NavigationSourceState(mode = NavigationMode.GOOGLE_MAPS, statusDetail = "Waiting for Google Maps")
    )
    override val state: StateFlow<NavigationSourceState> = _state.asStateFlow()

    private val _captureEnabled = MutableStateFlow(false)
    val captureEnabled: StateFlow<Boolean> = _captureEnabled.asStateFlow()

    private val _captureCount = MutableStateFlow(0)
    val captureCount: StateFlow<Int> = _captureCount.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val captureBuffer = NotificationCaptureBuffer(capacity = 200)
    private val captureFile = File(context.noBackupFilesDir, "google-maps-capture.jsonl")

    private var active = false
    private var session: SessionId? = null
    private var generation = RouteGeneration(0)

    override fun start() {
        active = true
        _isRunning.value = true
        val newSession = SessionId()
        session = newSession
        generation = RouteGeneration(0)
        coordinator.beginSession(newSession)
        _state.value = NavigationSourceState(
            mode = NavigationMode.GOOGLE_MAPS,
            state = NavigationState.Idle,
            statusDetail = "Waiting for Google Maps navigation"
        )
    }

    override fun stop() {
        if (!active) return
        active = false
        _isRunning.value = false
        val ownedSession = session
        session = null
        if (ownedSession != null && coordinator.session == ownedSession) {
            coordinator.endSession()
        }
        _state.value = NavigationSourceState(
            mode = NavigationMode.GOOGLE_MAPS,
            state = NavigationState.Stopped,
            statusDetail = "Google Maps mode stopped"
        )
    }

    fun setCaptureEnabled(enabled: Boolean) {
        captureBuffer.enabled = enabled
        _captureEnabled.value = enabled
        if (!enabled) {
            _captureCount.value = captureBuffer.snapshot().size
        }
    }

    fun exportCaptureFile(): File? {
        val text = captureBuffer.exportJsonLines()
        if (text.isEmpty() && !captureFile.exists()) return null
        if (text.isNotEmpty()) {
            captureFile.writeText(text)
        }
        return captureFile.takeIf { it.exists() && it.length() > 0L }
    }

    fun clearCapture() {
        captureBuffer.clear()
        if (captureFile.exists()) captureFile.delete()
        _captureCount.value = 0
    }

    fun onNotificationPosted(raw: RawNavigationNotification) {
        val result = GoogleMapsNotificationParser.parse(
            notification = raw,
            drivingSide = drivingSideProvider(),
            timeZone = TimeZone.getDefault()
        )
        if (result == GoogleMapsParseResult.Ignored) return

        captureBuffer.record(raw, result)
        if (captureBuffer.enabled) {
            _captureCount.value = captureBuffer.snapshot().size
        }

        if (!active) return
        val currentSession = session ?: return

        when (result) {
            GoogleMapsParseResult.Ignored -> Unit
            is GoogleMapsParseResult.Clear -> clearDashboard(result.cause)
            is GoogleMapsParseResult.Turn -> {
                val now = clock.now
                val snapshot = result.parsed.toSnapshot(currentSession, generation, now, now)
                coordinator.receive(snapshot)
                _state.value = NavigationSourceState(
                    mode = NavigationMode.GOOGLE_MAPS,
                    state = snapshot.state,
                    snapshot = snapshot,
                    statusDetail = snapshot.step?.let { step ->
                        "${step.distanceMetres} m · ${step.maneuver.name.lowercase().replace('_', ' ')}"
                    } ?: snapshot.state::class.simpleName
                )
            }
        }
    }

    fun onNotificationRemoved(packageName: String) {
        if (packageName != GoogleMapsNotificationParser.GOOGLE_MAPS_PACKAGE) return
        if (!active) return
        clearDashboard(GoogleMapsClearCause.REMOVED)
    }

    fun onListenerDisconnected() {
        if (!active) return
        clearDashboard(GoogleMapsClearCause.LISTENER_DISCONNECTED)
    }

    private fun clearDashboard(cause: GoogleMapsClearCause) {
        val currentSession = session ?: return
        val now = clock.now
        val clearState = if (cause == GoogleMapsClearCause.REMOVED || cause == GoogleMapsClearCause.NOT_ONGOING) {
            NavigationState.Idle
        } else {
            NavigationState.NoLocation
        }
        val snapshot = com.clusternav.core.domain.NavigationSnapshot(
            session = currentSession,
            generation = generation,
            observedAt = now,
            measurementAt = now,
            state = clearState
        )
        coordinator.receive(snapshot)
        _state.value = NavigationSourceState(
            mode = NavigationMode.GOOGLE_MAPS,
            state = clearState,
            snapshot = null,
            statusDetail = clearMessage(cause)
        )
    }

    private fun clearMessage(cause: GoogleMapsClearCause): String = when (cause) {
        GoogleMapsClearCause.REMOVED -> "Google Maps navigation ended"
        GoogleMapsClearCause.NOT_ONGOING -> "Ignored non-navigation alert"
        GoogleMapsClearCause.EMPTY_TEXT -> "Notification empty; dashboard cleared"
        GoogleMapsClearCause.MISSING_DISTANCE -> "No distance in notification; dashboard cleared"
        GoogleMapsClearCause.UNRECOGNIZED_MANEUVER -> "Unrecognised turn; dashboard cleared"
        GoogleMapsClearCause.LISTENER_DISCONNECTED -> "Notification access paused; dashboard cleared"
    }
}
