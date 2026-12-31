package com.clusternav.core.session

import com.clusternav.core.domain.NavigationState
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

data class RideHealthInput(
    val phase: Phase,
    val position: Position,
    val navigationState: NavigationState,
    val intent: DashboardIntent,
    val route: RouteStatus,
    val link: Link,
    val delivery: DashboardDelivery,
    val voice: Voice,
    val approaching: Boolean = false,
    val estimating: Boolean = false,
    val isHot: Boolean = false
) {
    enum class Phase { IDLE, PREPARING, PREVIEW, NAVIGATING, AT_STOP, RECOVERY_OFFERED }

    sealed class Position {
        data object PermissionDenied : Position()
        data object None : Position()
        data class Measured(val age: Duration, val accuracy: Double) : Position()
    }

    sealed class RouteStatus {
        data object Ok : RouteStatus()
        data object Calculating : RouteStatus()
        data class Failed(val reason: String) : RouteStatus()
    }

    enum class Link { NOT_PAIRED, CONNECTING, READY, DOWN }

    sealed class Voice {
        data object Off : Voice()
        data object Ok : Voice()
        data class Held(val reason: String, val speakerCanHelp: Boolean = false) : Voice()
    }
}

data class RideHealth(
    val primary: Item,
    val items: List<Item>,
    val directionEligible: Boolean,
    val approaching: Boolean = false,
    val estimating: Boolean = false
) {
    enum class Severity : Comparable<Severity> { OK, INFO, WARNING, CRITICAL }

    enum class Kind { POSITION, ROUTE, CONFIRMATION, DASHBOARD, PHONE, VOICE }

    enum class Action { OPEN_SETTINGS, RETRY_ROUTE, RECONNECT_BIKE, CONFIRM_LEG, RESUME_RIDE, ALLOW_SPEAKER }

    data class Item(
        val kind: Kind,
        val severity: Severity,
        val message: String,
        val action: Action? = null
    )

    val severity: Severity get() = items.maxOfOrNull { it.severity } ?: primary.severity
}

object RideHealthEvaluator {
    val MAX_MEASUREMENT_AGE: Duration = 5.seconds
    const val MAX_GUIDANCE_ACCURACY = 50.0
    private val KIND_ORDER = listOf(
        RideHealth.Kind.POSITION,
        RideHealth.Kind.ROUTE,
        RideHealth.Kind.CONFIRMATION,
        RideHealth.Kind.DASHBOARD,
        RideHealth.Kind.PHONE,
        RideHealth.Kind.VOICE
    )

    fun evaluate(input: RideHealthInput): RideHealth {
        var items = mutableListOf<RideHealth.Item>()
        val riding = input.phase == RideHealthInput.Phase.NAVIGATING
        val arrived = riding && input.navigationState == NavigationState.Arrived

        val positionOk = when (val pos = input.position) {
            RideHealthInput.Position.PermissionDenied -> {
                items.add(
                    RideHealth.Item(
                        RideHealth.Kind.POSITION,
                        RideHealth.Severity.CRITICAL,
                        "Location access is off - directions stopped.",
                        RideHealth.Action.OPEN_SETTINGS
                    )
                )
                false
            }
            RideHealthInput.Position.None -> {
                if (!arrived && riding) {
                    items.add(
                        RideHealth.Item(
                            RideHealth.Kind.POSITION,
                            RideHealth.Severity.CRITICAL,
                            "No GPS position yet - directions paused."
                        )
                    )
                }
                arrived
            }
            is RideHealthInput.Position.Measured -> {
                if (arrived) {
                    true
                } else if (pos.age < Duration.ZERO) {
                    if (riding) {
                        items.add(
                            RideHealth.Item(
                                RideHealth.Kind.POSITION,
                                RideHealth.Severity.CRITICAL,
                                "No GPS position yet - directions paused."
                            )
                        )
                    }
                    false
                } else if (pos.age >= MAX_MEASUREMENT_AGE) {
                    if (riding) {
                        items.add(
                            RideHealth.Item(
                                RideHealth.Kind.POSITION,
                                RideHealth.Severity.CRITICAL,
                                "GPS lost ${pos.age.inWholeSeconds} s ago - directions paused."
                            )
                        )
                    }
                    false
                } else if (!(pos.accuracy >= 0.0 && pos.accuracy <= MAX_GUIDANCE_ACCURACY)) {
                    if (riding) {
                        val radius = if (pos.accuracy.isFinite() && pos.accuracy >= 0.0) {
                            " (±${minOf(pos.accuracy, 100_000.0).toInt()} m)"
                        } else {
                            ""
                        }
                        items.add(
                            RideHealth.Item(
                                RideHealth.Kind.POSITION,
                                RideHealth.Severity.WARNING,
                                "GPS is imprecise$radius - directions paused."
                            )
                        )
                    }
                    false
                } else {
                    true
                }
            }
        }

        val estimating = riding && !positionOk && input.estimating &&
            input.position != RideHealthInput.Position.PermissionDenied
        if (estimating) {
            items = mutableListOf(
                RideHealth.Item(
                    RideHealth.Kind.POSITION,
                    RideHealth.Severity.WARNING,
                    "No GPS - the next turn is an estimate. Watch the road signs."
                )
            )
        }

        when (val route = input.route) {
            RideHealthInput.RouteStatus.Ok -> Unit
            RideHealthInput.RouteStatus.Calculating ->
                items.add(RideHealth.Item(RideHealth.Kind.ROUTE, RideHealth.Severity.INFO, "Calculating a route…"))
            is RideHealthInput.RouteStatus.Failed ->
                items.add(
                    RideHealth.Item(
                        RideHealth.Kind.ROUTE,
                        RideHealth.Severity.CRITICAL,
                        route.reason,
                        RideHealth.Action.RETRY_ROUTE
                    )
                )
        }
        if (riding && input.approaching) {
            items.add(
                RideHealth.Item(
                    RideHealth.Kind.ROUTE,
                    RideHealth.Severity.WARNING,
                    "No directions from here. Ride to your route, or wait for signal: a new one is fetched by itself.",
                    RideHealth.Action.RETRY_ROUTE
                )
            )
        } else if (riding && input.navigationState == NavigationState.Rerouting) {
            items.add(
                RideHealth.Item(
                    RideHealth.Kind.ROUTE,
                    RideHealth.Severity.WARNING,
                    "Off route - finding a new route."
                )
            )
        }
        if (riding && input.navigationState is NavigationState.Failed) {
            items.add(
                RideHealth.Item(
                    RideHealth.Kind.ROUTE,
                    RideHealth.Severity.CRITICAL,
                    "Navigation stopped working.",
                    RideHealth.Action.RETRY_ROUTE
                )
            )
        }

        when (input.phase) {
            RideHealthInput.Phase.AT_STOP ->
                items.add(
                    RideHealth.Item(
                        RideHealth.Kind.CONFIRMATION,
                        RideHealth.Severity.INFO,
                        "At your stop. Continue when you're ready.",
                        RideHealth.Action.CONFIRM_LEG
                    )
                )
            RideHealthInput.Phase.RECOVERY_OFFERED ->
                items.add(
                    RideHealth.Item(
                        RideHealth.Kind.CONFIRMATION,
                        RideHealth.Severity.INFO,
                        "A ride was interrupted. Resume or discard it.",
                        RideHealth.Action.RESUME_RIDE
                    )
                )
            else -> Unit
        }

        if (riding && !arrived) {
            when (input.link) {
                RideHealthInput.Link.READY -> {
                    when (input.delivery) {
                        DashboardDelivery.DELIVERY_UNCERTAIN ->
                            items.add(
                                RideHealth.Item(
                                    RideHealth.Kind.DASHBOARD,
                                    RideHealth.Severity.WARNING,
                                    "Dashboard may be out of date - reconnecting."
                                )
                            )
                        DashboardDelivery.CLEAR_HANDED_OFF_WITHOUT_RESPONSE,
                        DashboardDelivery.CLEAR_PENDING ->
                            items.add(
                                RideHealth.Item(
                                    RideHealth.Kind.DASHBOARD,
                                    RideHealth.Severity.INFO,
                                    "Dashboard clearing (not yet confirmed by the bike)."
                                )
                            )
                        else -> Unit
                    }
                    val intent = input.intent
                    if (intent is DashboardIntent.Clear && intent.reason == ClearReason.UnsupportedManeuver && positionOk) {
                        items.add(
                            RideHealth.Item(
                                RideHealth.Kind.DASHBOARD,
                                RideHealth.Severity.INFO,
                                "The dashboard can't draw this turn - follow the phone."
                            )
                        )
                    }
                }
                RideHealthInput.Link.CONNECTING ->
                    items.add(
                        RideHealth.Item(
                            RideHealth.Kind.DASHBOARD,
                            RideHealth.Severity.WARNING,
                            "Connecting to the bike - dashboard not updating."
                        )
                    )
                RideHealthInput.Link.DOWN, RideHealthInput.Link.NOT_PAIRED ->
                    items.add(
                        RideHealth.Item(
                            RideHealth.Kind.DASHBOARD,
                            RideHealth.Severity.WARNING,
                            "Bike not connected - follow the phone.",
                            RideHealth.Action.RECONNECT_BIKE
                        )
                    )
            }
            if (input.isHot) {
                items.add(
                    RideHealth.Item(
                        RideHealth.Kind.PHONE,
                        RideHealth.Severity.WARNING,
                        "Phone is hot - map animation reduced to keep directions running."
                    )
                )
            }
            if (input.voice is RideHealthInput.Voice.Held) {
                items.add(
                    RideHealth.Item(
                        RideHealth.Kind.VOICE,
                        RideHealth.Severity.INFO,
                        input.voice.reason,
                        if (input.voice.speakerCanHelp) RideHealth.Action.ALLOW_SPEAKER else null
                    )
                )
            }
        }

        items.sortWith(
            compareBy<RideHealth.Item> { KIND_ORDER.indexOf(it.kind) }
                .thenByDescending { it.severity }
        )
        val eligible = riding && positionOk && input.navigationState.allowsGuidance
        val primary = items.firstOrNull() ?: RideHealth.Item(
            RideHealth.Kind.ROUTE,
            RideHealth.Severity.OK,
            if (riding) "Guidance is current." else "Ready."
        )
        return RideHealth(
            primary = primary,
            items = items,
            directionEligible = eligible,
            approaching = riding && input.approaching,
            estimating = estimating
        )
    }
}
