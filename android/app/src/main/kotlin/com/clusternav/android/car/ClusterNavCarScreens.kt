package com.clusternav.android.car

import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Alert
import androidx.car.app.model.AlertCallback
import androidx.car.app.model.CarText
import androidx.car.app.model.Distance
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SectionedItemList
import androidx.car.app.model.Template
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.model.Maneuver as CarManeuver
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutePreviewNavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.Step
import androidx.car.app.navigation.model.TravelEstimate
import androidx.car.app.navigation.model.Trip
import androidx.car.app.model.DateTimeWithZone
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.clusternav.android.ui.ride.formatDurationSeconds
import com.clusternav.android.ui.ride.maneuverLabel
import com.clusternav.core.car.CarAlertQueue
import com.clusternav.core.companion.CompanionCrashAlert
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.protocol.Maneuver
import java.util.TimeZone
import kotlin.math.roundToLong

class CarTemplateSurface(
    private val carContext: CarContext,
    private val appManager: AppManager,
    private val navigationManager: NavigationManager,
    private val onMapChanged: (CarMapContent) -> Unit
) : CarSurface {
    override var delegate: CarSurfaceDelegate? = null

    private var rootScreen: CarNavigationScreen? = null
    private var placesScreen: CarPlacesScreen? = null
    private var previewScreen: CarRoutePreviewScreen? = null

    internal var placesEnabled: Boolean = true
        private set
    internal var cancelEnabled: Boolean = false
        private set
    internal var activeTrip: CarTrip? = null
        private set
    internal var guidanceSnapshot: NavigationSnapshot? = null
        private set
    internal var arrivedNotice: Boolean = false
        private set

    private val alertQueue = CarAlertQueue()
    private var showingAlertId: Int? = null
    private var showingCrashId: java.util.UUID? = null
    private var nextAlertId = 100

    fun attachRoot(screen: CarNavigationScreen) {
        rootScreen = screen
    }

    override fun installRoot(completion: (Boolean) -> Unit) {
        completion(rootScreen != null)
    }

    override fun setControls(placesEnabled: Boolean, cancelEnabled: Boolean) {
        if (this.placesEnabled == placesEnabled && this.cancelEnabled == cancelEnabled) return
        this.placesEnabled = placesEnabled
        this.cancelEnabled = cancelEnabled
        rootScreen?.invalidate()
    }

    override fun showPlaces(sections: List<CarPlaceSection>) {
        val root = rootScreen ?: return
        val existing = placesScreen
        if (existing != null) {
            existing.updateSections(sections)
        } else {
            val screen = CarPlacesScreen(carContext, sections) { dest ->
                root.screenManager.popToRoot()
                delegate?.selectDestination(dest)
            }
            screen.lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onDestroy(owner: LifecycleOwner) {
                    if (placesScreen === screen) placesScreen = null
                }
            })
            placesScreen = screen
            root.screenManager.push(screen)
        }
    }

    override fun showPreview(trip: CarTrip) {
        val root = rootScreen ?: return
        val existing = previewScreen
        if (existing != null) {
            existing.updateTrip(trip)
        } else {
            val screen = CarRoutePreviewScreen(
                carContext = carContext,
                trip = trip,
                onPreview = { idx -> delegate?.previewRoute(idx) },
                onStart = { idx -> delegate?.startRoute(idx) },
                onCancel = { delegate?.cancelRoute() }
            )
            screen.lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onDestroy(owner: LifecycleOwner) {
                    if (previewScreen === screen) previewScreen = null
                }
            })
            previewScreen = screen
            root.screenManager.push(screen)
        }
    }

    override fun hidePreview() {
        val root = rootScreen ?: return
        if (previewScreen != null) {
            previewScreen = null
            root.screenManager.popToRoot()
        }
    }

    override fun beginGuidance(trip: CarTrip) {
        activeTrip = trip
        arrivedNotice = false
        try {
            navigationManager.navigationStarted()
        } catch (_: Exception) {
        }
        rootScreen?.invalidate()
    }

    override fun updateGuidance(snapshot: NavigationSnapshot?) {
        guidanceSnapshot = snapshot
        if (snapshot != null && activeTrip != null) {
            try {
                navigationManager.updateTrip(buildTrip(snapshot, activeTrip!!))
            } catch (_: Exception) {
            }
        }
        rootScreen?.invalidate()
    }

    override fun endGuidance(arrived: Boolean) {
        activeTrip = null
        guidanceSnapshot = null
        arrivedNotice = arrived
        alertQueue.endGuidance()
        try {
            navigationManager.navigationEnded()
        } catch (_: Exception) {
        }
        if (showingCrashId == null) showNextAlertIfIdle()
        rootScreen?.invalidate()
    }

    override fun showNavigationAlert(text: String, urgent: Boolean) {
        showNavigationAlert(urgent) { text }
    }

    override fun showNavigationAlert(urgent: Boolean, currentText: () -> String?) {
        alertQueue.enqueue(urgent, currentText)
        if (showingCrashId == null && showingAlertId == null) {
            showNextAlertIfIdle()
        }
    }

    override fun showGroupSOS(currentText: () -> String?) {
        alertQueue.enqueueGroupSOS(currentText)
        if (showingCrashId == null && showingAlertId == null) {
            showNextAlertIfIdle()
        }
    }

    override fun revalidateNavigationAlerts() {
        val currentBecameStale = alertQueue.revalidate()
        if (currentBecameStale && showingCrashId == null) {
            dismissCurrentAlert()
            showNextAlertIfIdle()
        }
    }

    override fun updateCrashAlert(alert: CompanionCrashAlert?) {
        if (alert == null) {
            if (showingCrashId != null) {
                showingCrashId = null
                dismissCurrentAlert()
                showNextAlertIfIdle()
            }
            return
        }
        if (showingCrashId == alert.id) return
        alertQueue.interruptCurrent()
        dismissCurrentAlert()
        val alertId = nextAlertId++
        showingCrashId = alert.id
        showingAlertId = alertId
        val incidentId = alert.id
        val okAction = Action.Builder()
            .setTitle("I'm OK")
            .setOnClickListener {
                delegate?.acknowledgeCrash(incidentId)
            }
            .build()
        val hideAction = Action.Builder()
            .setTitle("Hide")
            .setOnClickListener {
                dismissCurrentAlert()
            }
            .build()
        val carAlert = Alert.Builder(alertId, CarText.create("Possible crash"), Alert.DURATION_SHOW_INDEFINITELY.toLong())
            .setSubtitle(CarText.create(alert.text))
            .addAction(okAction)
            .addAction(hideAction)
            .setCallback(object : AlertCallback {
                override fun onCancel(reason: Int) {
                    if (showingAlertId == alertId) {
                        showingAlertId = null
                        showingCrashId = null
                        showNextAlertIfIdle()
                    }
                }

                override fun onDismiss() {
                    if (showingAlertId == alertId) {
                        showingAlertId = null
                        showingCrashId = null
                        showNextAlertIfIdle()
                    }
                }
            })
            .build()
        try {
            appManager.showAlert(carAlert)
        } catch (_: Exception) {
        }
    }

    override fun renderMap(content: CarMapContent) {
        onMapChanged(content)
    }

    fun onPlacesPopped() {
        placesScreen = null
    }

    private fun showNextAlertIfIdle() {
        if (showingCrashId != null || showingAlertId != null) return
        val next = alertQueue.next() ?: return
        val alertId = nextAlertId++
        showingAlertId = alertId
        val duration = if (next.urgent) 10_000L else 6_000L
        val carAlert = Alert.Builder(alertId, CarText.create(next.text), duration)
            .setCallback(object : AlertCallback {
                override fun onCancel(reason: Int) {
                    if (showingAlertId == alertId) {
                        showingAlertId = null
                        alertQueue.finishCurrent()
                        showNextAlertIfIdle()
                    }
                }

                override fun onDismiss() {
                    if (showingAlertId == alertId) {
                        showingAlertId = null
                        alertQueue.finishCurrent()
                        showNextAlertIfIdle()
                    }
                }
            })
            .build()
        try {
            appManager.showAlert(carAlert)
        } catch (_: Exception) {
            showingAlertId = null
            alertQueue.finishCurrent()
        }
    }

    private fun dismissCurrentAlert() {
        val id = showingAlertId ?: return
        showingAlertId = null
        try {
            appManager.dismissAlert(id)
        } catch (_: Exception) {
        }
    }

    private fun buildTrip(snapshot: NavigationSnapshot, trip: CarTrip): Trip {
        val builder = Trip.Builder()
        val step = snapshot.step
        if (step != null) {
            val cue = buildString {
                append(maneuverLabel(step.maneuver, step.roundaboutExit))
                if (!step.roadText.isNullOrBlank()) {
                    append(" onto ")
                    append(step.roadText)
                }
            }
            val carStep = Step.Builder(cue)
                .setManeuver(carManeuver(step.maneuver, step.roundaboutExit))
                .build()
            builder.addStep(carStep, travelEstimate(step.distanceMetres, snapshot.remainingSeconds ?: 0))
        }
        val remaining = snapshot.remainingMetres
        if (remaining != null) {
            builder.addDestination(
                androidx.car.app.navigation.model.Destination.Builder()
                    .setName(trip.title)
                    .build(),
                travelEstimate(remaining, snapshot.remainingSeconds ?: 0)
            )
        }
        return builder.build()
    }
}

class CarNavigationScreen(
    carContext: CarContext,
    private val surface: CarTemplateSurface
) : Screen(carContext) {
    override fun onGetTemplate(): Template {
        val actions = ActionStrip.Builder()
        if (surface.placesEnabled) {
            actions.addAction(
                Action.Builder()
                    .setTitle("Places")
                    .setOnClickListener { surface.delegate?.showDestinations() }
                    .build()
            )
        }
        if (surface.cancelEnabled) {
            actions.addAction(
                Action.Builder()
                    .setTitle("End")
                    .setOnClickListener { surface.delegate?.cancelRoute() }
                    .build()
            )
        }
        val builder = NavigationTemplate.Builder()
        if (surface.placesEnabled || surface.cancelEnabled) {
            builder.setActionStrip(actions.build())
        }

        val snapshot = surface.guidanceSnapshot
        val trip = surface.activeTrip
        if (trip != null && snapshot != null && snapshot.state == NavigationState.Active && snapshot.step != null) {
            val step = snapshot.step!!
            val cue = buildString {
                append(maneuverLabel(step.maneuver, step.roundaboutExit))
                if (!step.roadText.isNullOrBlank()) {
                    append(" onto ")
                    append(step.roadText)
                }
            }
            val carStep = Step.Builder(cue)
                .setManeuver(carManeuver(step.maneuver, step.roundaboutExit))
                .build()
            val routingInfo = RoutingInfo.Builder()
                .setCurrentStep(carStep, carDistance(step.distanceMetres))
                .build()
            builder.setNavigationInfo(routingInfo)
            val remaining = snapshot.remainingMetres
            if (remaining != null) {
                builder.setDestinationTravelEstimate(travelEstimate(remaining, snapshot.remainingSeconds ?: 0))
            }
        } else if (surface.arrivedNotice) {
            builder.setNavigationInfo(
                MessageInfo.Builder("Arrived at destination").build()
            )
        } else {
            builder.setNavigationInfo(
                MessageInfo.Builder("Choose a place on the phone or tap Places").build()
            )
        }
        return builder.build()
    }
}

class CarPlacesScreen(
    carContext: CarContext,
    private var sections: List<CarPlaceSection>,
    private val onSelect: (CarDestination) -> Unit
) : Screen(carContext) {
    fun updateSections(next: List<CarPlaceSection>) {
        sections = next
        invalidate()
    }

    override fun onGetTemplate(): Template {
        if (sections.isEmpty()) {
            return MessageTemplate.Builder("No saved places or routes yet.")
                .setTitle("Places")
                .setHeaderAction(Action.BACK)
                .build()
        }
        val builder = ListTemplate.Builder()
            .setTitle("Places")
            .setHeaderAction(Action.BACK)
        for (section in sections) {
            val listBuilder = ItemList.Builder()
            for (place in section.places) {
                listBuilder.addItem(
                    Row.Builder()
                        .setTitle(place.title)
                        .setOnClickListener { onSelect(place.destination) }
                        .build()
                )
            }
            builder.addSectionedList(SectionedItemList.create(listBuilder.build(), section.title))
        }
        return builder.build()
    }
}

class CarRoutePreviewScreen(
    carContext: CarContext,
    private var trip: CarTrip,
    private val onPreview: (Int) -> Unit,
    private val onStart: (Int) -> Unit,
    private val onCancel: () -> Unit
) : Screen(carContext) {
    private var selectedIndex = 0

    fun updateTrip(next: CarTrip) {
        trip = next
        if (selectedIndex !in trip.choices.indices) selectedIndex = 0
        invalidate()
    }

    override fun onGetTemplate(): Template {
        val listBuilder = ItemList.Builder()
            .setOnSelectedListener { idx ->
                selectedIndex = idx
                onPreview(idx)
            }
        trip.choices.forEachIndexed { _, option ->
            val mins = formatDurationSeconds(option.expectedSeconds.toInt())
            val km = String.format(java.util.Locale.ROOT, "%.1f km", option.distanceMetres / 1_000.0)
            listBuilder.addItem(
                Row.Builder()
                    .setTitle(option.name.ifBlank { "Route" })
                    .addText("$mins · $km")
                    .build()
            )
        }
        val navigateAction = Action.Builder()
            .setTitle("Start")
            .setOnClickListener { onStart(selectedIndex) }
            .build()
        return RoutePreviewNavigationTemplate.Builder()
            .setTitle(trip.title)
            .setHeaderAction(Action.BACK)
            .setItemList(listBuilder.build())
            .setNavigateAction(navigateAction)
            .setActionStrip(
                ActionStrip.Builder()
                    .addAction(
                        Action.Builder()
                            .setTitle("Cancel")
                            .setOnClickListener { onCancel() }
                            .build()
                    )
                    .build()
            )
            .build()
    }
}

private fun carDistance(metres: Int): Distance {
    val safe = metres.coerceAtLeast(0)
    return if (safe >= 1_000) {
        Distance.create(safe / 1_000.0, Distance.UNIT_KILOMETERS_P1)
    } else {
        Distance.create(safe.toDouble(), Distance.UNIT_METERS)
    }
}

private fun travelEstimate(remainingMetres: Int, remainingSeconds: Int): TravelEstimate {
    val arrivalMs = System.currentTimeMillis() + remainingSeconds.coerceAtLeast(0) * 1_000L
    val tz = TimeZone.getDefault()
    val offsetSeconds = tz.getOffset(arrivalMs) / 1_000
    val dateTime = DateTimeWithZone.create(arrivalMs, offsetSeconds, tz.id)
    return TravelEstimate.Builder(carDistance(remainingMetres), dateTime)
        .setRemainingTimeSeconds(remainingSeconds.coerceAtLeast(0).toLong())
        .build()
}

private fun carManeuver(maneuver: Maneuver, exit: Int?): CarManeuver {
    val type = when (maneuver) {
        Maneuver.STRAIGHT -> CarManeuver.TYPE_STRAIGHT
        Maneuver.TURN_LEFT -> CarManeuver.TYPE_TURN_NORMAL_LEFT
        Maneuver.TURN_RIGHT -> CarManeuver.TYPE_TURN_NORMAL_RIGHT
        Maneuver.SLIGHT_LEFT -> CarManeuver.TYPE_TURN_SLIGHT_LEFT
        Maneuver.SLIGHT_RIGHT -> CarManeuver.TYPE_TURN_SLIGHT_RIGHT
        Maneuver.SHARP_LEFT -> CarManeuver.TYPE_TURN_SHARP_LEFT
        Maneuver.SHARP_RIGHT -> CarManeuver.TYPE_TURN_SHARP_RIGHT
        Maneuver.KEEP_LEFT -> CarManeuver.TYPE_KEEP_LEFT
        Maneuver.KEEP_RIGHT -> CarManeuver.TYPE_KEEP_RIGHT
        Maneuver.FORK_LEFT -> CarManeuver.TYPE_FORK_LEFT
        Maneuver.FORK_RIGHT -> CarManeuver.TYPE_FORK_RIGHT
        Maneuver.RAMP_LEFT -> CarManeuver.TYPE_OFF_RAMP_NORMAL_LEFT
        Maneuver.RAMP_RIGHT -> CarManeuver.TYPE_OFF_RAMP_NORMAL_RIGHT
        Maneuver.MERGE -> CarManeuver.TYPE_MERGE_SIDE_UNSPECIFIED
        Maneuver.U_TURN_LEFT -> CarManeuver.TYPE_U_TURN_LEFT
        Maneuver.U_TURN_RIGHT -> CarManeuver.TYPE_U_TURN_RIGHT
        Maneuver.ROUNDABOUT_CLOCKWISE -> CarManeuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CW
        Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE -> CarManeuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW
        Maneuver.FERRY, Maneuver.FERRY_TRAIN -> CarManeuver.TYPE_FERRY_BOAT
        Maneuver.ARRIVAL -> CarManeuver.TYPE_DESTINATION
        Maneuver.UNSUPPORTED -> CarManeuver.TYPE_UNKNOWN
    }
    val builder = CarManeuver.Builder(type)
    if (exit != null && (maneuver == Maneuver.ROUNDABOUT_CLOCKWISE || maneuver == Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE)) {
        builder.setRoundaboutExitNumber(exit.coerceAtLeast(1))
    }
    return builder.build()
}
