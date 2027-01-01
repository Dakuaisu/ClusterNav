package com.clusternav.android.car

import android.text.SpannableString
import android.text.Spanned
import androidx.activity.OnBackPressedCallback
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.Alert
import androidx.car.app.model.AlertCallback
import androidx.car.app.model.CarText
import androidx.car.app.model.DateTimeWithZone
import androidx.car.app.model.Distance
import androidx.car.app.model.DistanceSpan
import androidx.car.app.model.DurationSpan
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
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.clusternav.android.ui.ride.maneuverLabel
import com.clusternav.core.car.CarAlertQueue
import com.clusternav.core.companion.CompanionCrashAlert
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.protocol.Maneuver
import java.util.TimeZone
import kotlin.math.roundToInt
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
    internal var activeCrashNotice: String? = null
        private set

    private val alertQueue = CarAlertQueue()
    private var showingAlertId: Int? = null
    private var showingAlertUrgent: Boolean = false
    private var showingAlertIsGroupSos: Boolean = false
    private var showingCrashId: java.util.UUID? = null
    private var showingCrashText: String? = null
    private var hiddenCrashId: java.util.UUID? = null
    private var lastLegacyCrashToastKey: Pair<java.util.UUID, Boolean>? = null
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
        val existing = previewScreen ?: return
        existing.markDismissedByCoordinator()
        previewScreen = null
        root.screenManager.popToRoot()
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
        if (guidanceSnapshot == snapshot) return
        guidanceSnapshot = snapshot
        val trip = activeTrip
        if (trip != null) {
            try {
                val payload = if (snapshot != null && snapshot.state == NavigationState.Active) {
                    buildTrip(snapshot, trip)
                } else {
                    Trip.Builder().setLoading(true).build()
                }
                navigationManager.updateTrip(payload)
            } catch (_: Exception) {
            }
        }
        rootScreen?.invalidate()
    }

    override fun endGuidance(arrived: Boolean) {
        activeTrip = null
        guidanceSnapshot = null
        arrivedNotice = arrived
        alertQueue.endGuidance(keepActiveGroupSOS = showingCrashId == null && showingAlertIsGroupSos)
        try {
            navigationManager.navigationEnded()
        } catch (_: Exception) {
        }
        if (showingCrashId == null) {
            if (!showingAlertIsGroupSos) {
                dismissCurrentAlert()
            }
            showNextAlertIfIdle()
        }
        rootScreen?.invalidate()
    }

    override fun showNavigationAlert(text: String, urgent: Boolean) {
        showNavigationAlert(urgent) { text }
    }

    override fun showNavigationAlert(urgent: Boolean, currentText: () -> String?) {
        alertQueue.enqueue(urgent, currentText)
        if (showingCrashId == null) {
            if (urgent && showingAlertId != null && !showingAlertUrgent && !showingAlertIsGroupSos) {
                dismissCurrentAlert()
                alertQueue.finishCurrent()
            }
            if (showingAlertId == null) {
                showNextAlertIfIdle()
            }
        }
    }

    override fun showGroupSOS(currentText: () -> String?) {
        alertQueue.enqueueGroupSOS(currentText)
        if (showingCrashId == null) {
            if (showingAlertId != null && !showingAlertIsGroupSos) {
                dismissCurrentAlert()
                alertQueue.finishCurrent()
            }
            if (showingAlertId == null) {
                showNextAlertIfIdle()
            }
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
            hiddenCrashId = null
            activeCrashNotice = null
            lastLegacyCrashToastKey = null
            if (showingCrashId != null) {
                showingCrashId = null
                showingCrashText = null
                dismissCurrentAlert()
                showNextAlertIfIdle()
            }
            if (carContext.carAppApiLevel < 5) {
                rootScreen?.invalidate()
            }
            return
        }
        if (hiddenCrashId != null && hiddenCrashId != alert.id) {
            hiddenCrashId = null
        }
        if (hiddenCrashId == alert.id) {
            activeCrashNotice = alert.text
            if (carContext.carAppApiLevel < 5) {
                rootScreen?.invalidate()
            }
            return
        }
        if (showingCrashId == alert.id && showingCrashText == alert.text) return
        if (showingCrashId != alert.id) {
            alertQueue.interruptCurrent()
            dismissCurrentAlert()
        }
        val alertId = nextAlertId++
        showingCrashId = alert.id
        showingCrashText = alert.text
        showingAlertId = alertId
        showingAlertUrgent = true
        showingAlertIsGroupSos = false
        activeCrashNotice = alert.text
        if (carContext.carAppApiLevel < 5) {
            rootScreen?.invalidate()
        }

        if (carContext.carAppApiLevel < 5) {
            val hasCountdown = LEGACY_COUNTDOWN_REGEX.containsMatchIn(alert.text)
            val toastKey = alert.id to !hasCountdown
            if (toastKey != lastLegacyCrashToastKey) {
                lastLegacyCrashToastKey = toastKey
                runCatching { CarToast.makeText(carContext, "Possible crash: ${alert.text}", CarToast.LENGTH_LONG).show() }
            }
            return
        }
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
                hiddenCrashId = incidentId
                showingCrashId = null
                showingCrashText = null
                dismissCurrentAlert()
                showNextAlertIfIdle()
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
                        showingCrashText = null
                        showingAlertUrgent = false
                        showNextAlertIfIdle()
                    }
                }

                override fun onDismiss() {
                    if (showingAlertId == alertId) {
                        showingAlertId = null
                        showingCrashId = null
                        showingCrashText = null
                        showingAlertUrgent = false
                        showNextAlertIfIdle()
                    }
                }
            })
            .build()
        try {
            appManager.showAlert(carAlert)
        } catch (_: Exception) {
            showingAlertId = null
            showingCrashId = null
            showingCrashText = null
            showingAlertUrgent = false
            showingAlertIsGroupSos = false
            showNextAlertIfIdle()
        }
    }

    override fun renderMap(content: CarMapContent) {
        onMapChanged(content)
    }

    private fun showNextAlertIfIdle() {
        while (showingCrashId == null && showingAlertId == null) {
            val next = alertQueue.next() ?: return
            if (carContext.carAppApiLevel < 5) {
                runCatching { CarToast.makeText(carContext, next.text, CarToast.LENGTH_LONG).show() }
                alertQueue.finishCurrent()
                return
            }
            val alertId = nextAlertId++
            showingAlertId = alertId
            showingAlertUrgent = next.urgent
            showingAlertIsGroupSos = next.isGroupSOS
            val duration = if (next.urgent) 10_000L else 6_000L
            val carAlert = Alert.Builder(alertId, CarText.create(next.text), duration)
                .setCallback(object : AlertCallback {
                    override fun onCancel(reason: Int) {
                        if (showingAlertId == alertId) {
                            showingAlertId = null
                            showingAlertUrgent = false
                            showingAlertIsGroupSos = false
                            alertQueue.finishCurrent()
                            showNextAlertIfIdle()
                        }
                    }

                    override fun onDismiss() {
                        if (showingAlertId == alertId) {
                            showingAlertId = null
                            showingAlertUrgent = false
                            showingAlertIsGroupSos = false
                            alertQueue.finishCurrent()
                            showNextAlertIfIdle()
                        }
                    }
                })
                .build()
            try {
                appManager.showAlert(carAlert)
                return
            } catch (_: Exception) {
                showingAlertId = null
                showingAlertUrgent = false
                showingAlertIsGroupSos = false
                alertQueue.finishCurrent()
            }
        }
    }

    private fun dismissCurrentAlert() {
        val id = showingAlertId ?: return
        showingAlertId = null
        showingAlertUrgent = false
        showingAlertIsGroupSos = false
        if (carContext.carAppApiLevel < 5) return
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
            builder.addStep(carStep, travelEstimate(step.distanceMetres, remainingSeconds = null))
        }
        val remaining = snapshot.remainingMetres
        if (remaining != null) {
            builder.addDestination(
                androidx.car.app.navigation.model.Destination.Builder()
                    .setName(trip.title.trim().ifEmpty { "Destination" })
                    .build(),
                travelEstimate(remaining, snapshot.remainingSeconds)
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
        if (surface.activeCrashNotice != null && carContext.carAppApiLevel < 5) {
            builder.setNavigationInfo(
                MessageInfo.Builder("Possible crash: ${surface.activeCrashNotice}").build()
            )
        } else if (trip != null && snapshot != null && snapshot.state == NavigationState.Active && snapshot.step != null) {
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
                builder.setDestinationTravelEstimate(travelEstimate(remaining, snapshot.remainingSeconds))
            }
        } else if (surface.arrivedNotice) {
            builder.setNavigationInfo(
                MessageInfo.Builder("Arrived at destination").build()
            )
        } else {
            builder.setNavigationInfo(
                MessageInfo.Builder("Choose a place on the phone or tap Places. Not tried on the road.").build()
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
        val limit = runCatching {
            carContext.getCarService(ConstraintManager::class.java)
                .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        }.getOrDefault(6).coerceAtLeast(1)
        var remainingRows = limit
        val builder = ListTemplate.Builder()
            .setTitle("Places")
            .setHeaderAction(Action.BACK)
        var addedAny = false
        for (section in sections) {
            if (remainingRows <= 0) break
            val listBuilder = ItemList.Builder()
            var sectionCount = 0
            for (place in section.places) {
                if (remainingRows <= 0) break
                val title = place.title.trim().ifEmpty { "Saved place" }
                listBuilder.addItem(
                    Row.Builder()
                        .setTitle(title)
                        .setOnClickListener { onSelect(place.destination) }
                        .build()
                )
                remainingRows -= 1
                sectionCount += 1
            }
            if (sectionCount > 0) {
                builder.addSectionedList(SectionedItemList.create(listBuilder.build(), section.title.trim().ifEmpty { "Places" }))
                addedAny = true
            }
        }
        if (!addedAny) {
            return MessageTemplate.Builder("No saved places or routes yet.")
                .setTitle("Places")
                .setHeaderAction(Action.BACK)
                .build()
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
    private var selectedIndex = if (trip.choices.isEmpty()) 0 else trip.selectedIndex.coerceIn(0, trip.choices.lastIndex)
    private var dismissedByCoordinator = false

    init {
        carContext.onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (!dismissedByCoordinator) {
                        onCancel()
                    }
                    isEnabled = false
                    screenManager.pop()
                }
            }
        )
    }

    fun markDismissedByCoordinator() {
        dismissedByCoordinator = true
    }

    fun updateTrip(next: CarTrip) {
        trip = next
        selectedIndex = if (trip.choices.isEmpty()) 0 else trip.selectedIndex.coerceIn(0, trip.choices.lastIndex)
        invalidate()
    }

    override fun onGetTemplate(): Template {
        val safeSelected = if (trip.choices.isEmpty()) 0 else selectedIndex.coerceIn(0, trip.choices.lastIndex)
        val listBuilder = ItemList.Builder()
            .setSelectedIndex(safeSelected)
            .setOnSelectedListener { idx ->
                selectedIndex = idx
                onPreview(idx)
            }
        trip.choices.forEach { option ->
            val summary = SpannableString("  ·  ").apply {
                val secs = if (option.expectedSeconds.isFinite()) option.expectedSeconds.roundToLong().coerceAtLeast(0L) else 0L
                val metres = if (option.distanceMetres.isFinite()) option.distanceMetres.roundToInt().coerceAtLeast(0) else 0
                setSpan(DurationSpan.create(secs), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(DistanceSpan.create(carDistance(metres)), 4, 5, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            listBuilder.addItem(
                Row.Builder()
                    .setTitle(option.name.trim().ifEmpty { "Route" })
                    .addText(summary)
                    .build()
            )
        }
        val navigateAction = Action.Builder()
            .setTitle("Start")
            .setOnClickListener { onStart(safeSelected) }
            .build()
        return RoutePreviewNavigationTemplate.Builder()
            .setTitle(trip.title.trim().ifEmpty { "Route preview" })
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

private fun travelEstimate(remainingMetres: Int, remainingSeconds: Int?): TravelEstimate {
    val safeSeconds = remainingSeconds?.coerceAtLeast(0)?.toLong()
    val arrivalMs = System.currentTimeMillis() + (safeSeconds ?: 0L) * 1_000L
    val tz = TimeZone.getDefault()
    val offsetSeconds = tz.getOffset(arrivalMs) / 1_000
    val dateTime = DateTimeWithZone.create(arrivalMs, offsetSeconds, tz.id)
    return TravelEstimate.Builder(carDistance(remainingMetres), dateTime)
        .setRemainingTimeSeconds(safeSeconds ?: TravelEstimate.REMAINING_TIME_UNKNOWN)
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
        Maneuver.ROUNDABOUT_CLOCKWISE -> if (exit != null) {
            CarManeuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CW
        } else {
            CarManeuver.TYPE_ROUNDABOUT_ENTER_CW
        }
        Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE -> if (exit != null) {
            CarManeuver.TYPE_ROUNDABOUT_ENTER_AND_EXIT_CCW
        } else {
            CarManeuver.TYPE_ROUNDABOUT_ENTER_CCW
        }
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

private val LEGACY_COUNTDOWN_REGEX = Regex("""\b\d+\s*(s|sec|second)""", RegexOption.IGNORE_CASE)
