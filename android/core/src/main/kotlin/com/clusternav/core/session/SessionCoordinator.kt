package com.clusternav.core.session

import com.clusternav.core.domain.AcceptResult
import com.clusternav.core.domain.GuidanceStep
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.NavigationSnapshot
import com.clusternav.core.domain.NavigationState
import com.clusternav.core.domain.NavigationStateMachine
import com.clusternav.core.domain.RideClock
import com.clusternav.core.domain.RouteGeneration
import com.clusternav.core.domain.SessionId
import com.clusternav.core.drivers.ClusterClock
import com.clusternav.core.drivers.ClusterDisplay
import com.clusternav.core.drivers.ClusterDriver
import com.clusternav.core.drivers.ClusterGuidance
import com.clusternav.core.link.ClusterChannel
import com.clusternav.core.link.ClusterWriteEvent
import com.clusternav.core.link.ClusterWritePump
import com.clusternav.core.protocol.ClusterIcon
import com.clusternav.core.protocol.GeneralStatusEncoder
import com.clusternav.core.protocol.GeneralStatusFields
import com.clusternav.core.protocol.GeneralStatusProfile
import com.clusternav.core.protocol.HeartbeatCounter
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.protocol.ManeuverMapper
import com.clusternav.core.protocol.RoundaboutCalibration
import com.clusternav.core.protocol.TbtEncodingError
import com.clusternav.core.protocol.TbtFields
import com.clusternav.core.protocol.TbtFrame
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Calendar
import java.util.TimeZone
import java.util.UUID
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

data class SessionConfiguration(
    val freshness: Duration = 5.seconds,
    val navigationResendInterval: Duration = 800.milliseconds,
    val statusInterval: Duration = 1.seconds,
    val statusProfile: GeneralStatusProfile? = null,
    val roundaboutCalibration: RoundaboutCalibration = RoundaboutCalibration.n250,
    val timeZone: TimeZone? = null,
    val timeZoneProvider: () -> TimeZone = { TimeZone.getDefault() }
)

sealed class ClearReason {
    data object NoSession : ClearReason()
    data class NotGuiding(val state: NavigationState) : ClearReason()
    data object NoStep : ClearReason()
    data object UnsupportedManeuver : ClearReason()
    data object MissingProgress : ClearReason()
    data object Stale : ClearReason()
    data class InvalidValues(val error: TbtEncodingError) : ClearReason()
}

sealed class DashboardIntent {
    data class Guidance(val fields: TbtFields, val frame: ByteArray) : DashboardIntent() {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Guidance) return false
            return fields == other.fields && frame.contentEquals(other.frame)
        }

        override fun hashCode(): Int = 31 * fields.hashCode() + frame.contentHashCode()
    }

    data class Display(val display: ClusterDisplay) : DashboardIntent()
    data class Clear(val reason: ClearReason) : DashboardIntent()

    val isGuidance: Boolean
        get() = this !is Clear
}

enum class DashboardDelivery {
    LINK_DOWN,
    CLEAR_PENDING,
    CLEAR_TRANSPORT_ACKNOWLEDGED,
    CLEAR_HANDED_OFF_WITHOUT_RESPONSE,
    GUIDANCE_SUBMITTED,
    DELIVERY_UNCERTAIN
}

enum class DashboardOutput {
    UNKNOWN_LINK_DOWN,
    SENDING
}

data class PhoneStatus(
    val volume: Int = 5,
    val batteryBars: Int = 3,
    val signal: Int = 4,
    val phoneModel: String = "Android",
    val rawOverrides: Map<Int, Int> = emptyMap()
)

class SessionCoordinator(
    private val clock: RideClock,
    private val configuration: SessionConfiguration = SessionConfiguration()
) {
    var onIntentChange: ((DashboardIntent) -> Unit)? = null
    var onWriteEvent: ((ClusterWriteEvent) -> Unit)? = null
    var onActivity: (() -> Unit)? = null
    var phoneStatus: PhoneStatus = PhoneStatus()

    var bend: ClusterGuidance.Bend? = null
        set(value) {
            if (field != value) {
                field = value
                sync()
            }
        }

    var groupNeedsHelp: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                sync()
            }
        }

    private val _statusProfileFlow = MutableStateFlow(configuration.statusProfile)
    val statusProfileFlow: StateFlow<GeneralStatusProfile?> = _statusProfileFlow.asStateFlow()

    var statusProfile: GeneralStatusProfile? = configuration.statusProfile
        set(value) {
            field = value
            _statusProfileFlow.value = value
            lastStatusSentAt = null
            if (value == null) pump?.discardPendingStatus()
            sync()
        }

    private val statusPauseReasons = LinkedHashSet<String>()

    var statusPaused: Boolean
        get() = statusPauseReasons.isNotEmpty()
        set(value) = setStatusPaused(REASON_LEGACY, value)

    fun setStatusPaused(reason: String, paused: Boolean) {
        val wasPaused = statusPauseReasons.isNotEmpty()
        if (paused) statusPauseReasons.add(reason) else statusPauseReasons.remove(reason)
        val isPaused = statusPauseReasons.isNotEmpty()
        if (wasPaused == isPaused) return
        lastStatusSentAt = null
        if (isPaused) pump?.discardPendingStatus()
        sync()
    }

    var blinksCloseTurns: Boolean = true

    var intent: DashboardIntent = DashboardIntent.Clear(ClearReason.NoSession)
        private set
    var output: DashboardOutput = DashboardOutput.UNKNOWN_LINK_DOWN
        private set
    var rejectedSnapshots: Int = 0
        private set
    var clearAcknowledged: Boolean = false
        private set
    var delivery: DashboardDelivery = DashboardDelivery.LINK_DOWN
        private set
    var driver: ClusterDriver? = null
        private set

    private var clearRequests = 0
    private var freshClearId: Int? = null
    private var freshClearOutcome: DashboardDelivery? = null

    private val machine = NavigationStateMachine()
    private var pump: ClusterWritePump? = null
    private var sentIntent: DashboardIntent? = null
    private var lastNavigationSentAt: MonotonicInstant? = null
    private var lastStatusSentAt: MonotonicInstant? = null
    private var heartbeat = HeartbeatCounter()
    private var diagnosticFrame: Pair<List<ByteArray>, MonotonicInstant>? = null
    private var hasOpened = false
    private var lastKeepaliveAt: MonotonicInstant? = null
    private var words: Words? = null
    private var lastUnit: Pair<Boolean, Words?>? = null
    private var reroute: Reroute? = null
    private var awaitMeasurementAfterReroute: MonotonicInstant? = null
    private var linkRelease: LinkRelease? = null

    private data class Words(val packets: List<ByteArray>, val sentAt: MonotonicInstant, val times: Int)
    private data class Reroute(val id: UUID, val session: SessionId, val generation: RouteGeneration)
    private data class LinkRelease(val deadline: MonotonicInstant, var complete: (() -> Unit)?)

    val navigationState: NavigationState
        get() = machine.state
    val session: SessionId?
        get() = machine.session
    val generation: RouteGeneration
        get() = machine.generation
    val isShowingDiagnosticFrame: Boolean
        get() = diagnosticFrame != null

    fun beginSession(session: SessionId) {
        reroute = null
        awaitMeasurementAfterReroute = null
        machine.begin(session)
        sync()
    }

    fun replaceRoute(): RouteGeneration {
        reroute = null
        awaitMeasurementAfterReroute = null
        val gen = machine.advanceGeneration()
        sync()
        return gen
    }

    fun endSession() {
        reroute = null
        awaitMeasurementAfterReroute = null
        machine.end()
        sync()
    }

    fun receive(snapshot: NavigationSnapshot): AcceptResult {
        val result = machine.accept(snapshot)
        when (result) {
            is AcceptResult.Rejected -> rejectedSnapshots += 1
            is AcceptResult.Accepted -> {
                val boundary = awaitMeasurementAfterReroute
                val measured = snapshot.measurementAt
                if (snapshot.state == NavigationState.Active && boundary != null && measured != null &&
                    measured > boundary && measured <= clock.now
                ) {
                    awaitMeasurementAfterReroute = null
                }
            }
        }
        sync()
        return result
    }

    fun beginReroute(id: UUID, session: SessionId) {
        if (machine.session != session || reroute != null) return
        reroute = Reroute(id, session, machine.generation)
        sync()
    }

    fun endReroute(id: UUID) {
        if (reroute?.id != id) return
        reroute = null
        if (machine.latest?.state != NavigationState.Active) {
            awaitMeasurementAfterReroute = clock.now
        }
        sync()
    }

    fun sendStatusNow() {
        lastStatusSentAt = null
        sync()
    }

    fun showDiagnosticFrame(frame: ByteArray, hold: Duration? = null): Boolean {
        if (machine.session != null || linkRelease != null || !TbtFrame.hasValidChecksum(frame)) return false
        diagnosticFrame = listOf(frame) to (clock.now + (hold ?: configuration.freshness))
        lastNavigationSentAt = null
        sync()
        return true
    }

    fun showTest(guidance: ClusterGuidance, hold: Duration? = null): Boolean {
        val display = driver?.display(guidance) ?: return false
        if (machine.session != null || linkRelease != null) return false
        diagnosticFrame = (display.opening + display.words + display.packets) to
            (clock.now + (hold ?: configuration.freshness))
        lastNavigationSentAt = null
        sync()
        return true
    }

    fun clearDiagnosticFrame() {
        if (requestFreshClear() != null) return
        stopDiagnosticFrame()
    }

    fun stopDiagnosticFrame() {
        diagnosticFrame = null
        sync()
    }

    fun requestFreshClear(): Int? {
        val currentPump = pump ?: return null
        if (machine.session != null || linkRelease != null) return null
        diagnosticFrame = null
        clearRequests += 1
        freshClearId = clearRequests
        freshClearOutcome = null
        submitClear(currentPump)
        sentIntent = DashboardIntent.Clear(ClearReason.NoSession)
        lastNavigationSentAt = null
        sync()
        return clearRequests
    }

    fun clearRequestOutcome(id: Int): DashboardDelivery? {
        if (freshClearId != id) return DashboardDelivery.DELIVERY_UNCERTAIN
        return freshClearOutcome
    }

    fun clearForLinkRelease(complete: () -> Unit) {
        val existing = linkRelease
        if (existing != null) {
            val previous = existing.complete
            if (previous == null) {
                complete()
                return
            }
            existing.complete = {
                previous()
                complete()
            }
            return
        }
        val currentPump = pump
        if (currentPump == null) {
            complete()
            return
        }
        val grace = (1_000 + 150 * (currentPump.clearPacketCount - 1)).milliseconds
        linkRelease = LinkRelease(clock.now + grace, complete)
        diagnosticFrame = null
        if (freshClearOutcome == null) freshClearOutcome = DashboardDelivery.LINK_DOWN
        currentPump.discardPendingStatus()
        submitClear(currentPump)
        onActivity?.invoke()
    }

    private fun finishLinkRelease() {
        val release = linkRelease ?: return
        val callback = release.complete
        release.complete = null
        callback?.invoke()
    }

    fun linkReady(
        pump: ClusterWritePump,
        driver: ClusterDriver? = null,
        greeting: List<ByteArray> = emptyList()
    ) {
        val pendingRelease = linkRelease
        linkRelease = null
        this.pump?.reset()
        this.pump = null
        pendingRelease?.complete?.let {
            pendingRelease.complete = null
            it()
        }
        this.pump = pump
        this.driver = driver
        lastKeepaliveAt = null
        words = null
        lastUnit = null
        hasOpened = false
        clearAcknowledged = false
        pump.onEvent = { event ->
            record(event)
            onWriteEvent?.invoke(event)
        }
        pump.onProgress = { onActivity?.invoke() }
        output = DashboardOutput.SENDING
        if (greeting.isNotEmpty()) pump.submitSetup(greeting)
        if (driver?.clearsOnConnect != false) {
            submitClear(pump)
        } else {
            delivery = DashboardDelivery.CLEAR_HANDED_OFF_WITHOUT_RESPONSE
        }
        sentIntent = DashboardIntent.Clear(ClearReason.NoSession)
        heartbeat = HeartbeatCounter()
        lastStatusSentAt = null
        sync()
    }

    fun forgetDriver() {
        if (pump != null) return
        driver = null
        sync()
    }

    fun linkLost() {
        pump?.reset()
        pump = null
        val pendingRelease = linkRelease
        linkRelease = null
        if (freshClearId != null && freshClearOutcome == null) {
            freshClearOutcome = DashboardDelivery.LINK_DOWN
        }
        sentIntent = null
        lastNavigationSentAt = null
        lastStatusSentAt = null
        clearAcknowledged = false
        delivery = DashboardDelivery.LINK_DOWN
        output = DashboardOutput.UNKNOWN_LINK_DOWN
        pendingRelease?.complete?.let {
            pendingRelease.complete = null
            it()
        }
    }

    private fun record(event: ClusterWriteEvent) {
        val outcome = when (event) {
            is ClusterWriteEvent.Failed -> if (event.channel == ClusterChannel.STATUS) return else DashboardDelivery.DELIVERY_UNCERTAIN
            is ClusterWriteEvent.TimedOut -> if (event.channel == ClusterChannel.STATUS) return else DashboardDelivery.DELIVERY_UNCERTAIN
            is ClusterWriteEvent.RejectedTooLarge -> if (event.channel == ClusterChannel.STATUS) return else DashboardDelivery.DELIVERY_UNCERTAIN
            ClusterWriteEvent.ClearAcknowledged -> DashboardDelivery.CLEAR_TRANSPORT_ACKNOWLEDGED
            ClusterWriteEvent.ClearHandedOff -> DashboardDelivery.CLEAR_HANDED_OFF_WITHOUT_RESPONSE
            is ClusterWriteEvent.Unhealthy -> DashboardDelivery.DELIVERY_UNCERTAIN
        }
        if ((event is ClusterWriteEvent.Failed && event.channel == ClusterChannel.NAVIGATION) ||
            (event is ClusterWriteEvent.RejectedTooLarge && event.channel == ClusterChannel.NAVIGATION) ||
            (event is ClusterWriteEvent.TimedOut && event.channel == ClusterChannel.NAVIGATION) ||
            event is ClusterWriteEvent.Unhealthy
        ) {
            hasOpened = false
            words = null
            lastUnit = null
        }
        if (event == ClusterWriteEvent.ClearAcknowledged) clearAcknowledged = true
        if (outcome == DashboardDelivery.DELIVERY_UNCERTAIN || delivery != DashboardDelivery.GUIDANCE_SUBMITTED) {
            delivery = outcome
        }
        if (freshClearId != null && freshClearOutcome == null) {
            when (event) {
                ClusterWriteEvent.ClearAcknowledged,
                ClusterWriteEvent.ClearHandedOff,
                is ClusterWriteEvent.TimedOut,
                is ClusterWriteEvent.RejectedTooLarge,
                is ClusterWriteEvent.Unhealthy -> freshClearOutcome = outcome
                is ClusterWriteEvent.Failed -> Unit
            }
        }
        if (event == ClusterWriteEvent.ClearAcknowledged || event == ClusterWriteEvent.ClearHandedOff) {
            finishLinkRelease()
        }
    }

    private fun submitClear(pump: ClusterWritePump) {
        clearAcknowledged = false
        hasOpened = false
        lastUnit = null
        delivery = DashboardDelivery.CLEAR_PENDING
        pump.submitClear()
    }

    val nextDeadline: MonotonicInstant?
        get() {
            val release = linkRelease
            if (release != null) {
                return listOfNotNull(
                    release.deadline.takeIf { release.complete != null },
                    pump?.nextDeadline
                ).minOrNull()
            }
            val deadlines = ArrayList<MonotonicInstant>(5)
            val snapshot = machine.latest
            if (snapshot != null && intent.isGuidance) {
                deadlines.add((snapshot.measurementAt ?: snapshot.observedAt) + configuration.freshness)
            }
            diagnosticFrame?.let { deadlines.add(it.second) }
            val currentPump = pump
            if (currentPump != null) {
                if (diagnosticFrame != null || sentIntent?.isGuidance == true) {
                    deadlines.add((lastNavigationSentAt ?: clock.now) + resendInterval)
                }
                val currentDriver = driver
                if (currentDriver != null) {
                    deadlines.add((lastKeepaliveAt ?: clock.now) + currentDriver.keepaliveInterval)
                } else if (statusProfile != null && !statusPaused) {
                    deadlines.add((lastStatusSentAt ?: clock.now) + configuration.statusInterval)
                }
                currentPump.nextDeadline?.let { deadlines.add(it) }
            }
            return deadlines.minOrNull()
        }

    fun tick() {
        val release = linkRelease
        if (release != null && release.complete != null && clock.now >= release.deadline) {
            finishLinkRelease()
            return
        }
        pump?.tick()
        sync()
    }

    fun evaluate(): DashboardIntent {
        if (machine.session == null) return DashboardIntent.Clear(ClearReason.NoSession)
        val snapshot = machine.latest ?: return DashboardIntent.Clear(ClearReason.NotGuiding(machine.state))
        val currentReroute = reroute
        if (currentReroute != null &&
            currentReroute.session == machine.session &&
            currentReroute.generation == machine.generation &&
            snapshot.state == NavigationState.Rerouting
        ) {
            val measured = snapshot.measurementAt
            if (measured == null || measured > clock.now || clock.now >= measured + configuration.freshness) {
                return DashboardIntent.Clear(ClearReason.Stale)
            }
            if (driver != null) return displayIntent(ClusterGuidance.Phase.REROUTING, Maneuver.STRAIGHT)
            val fields = TbtFields(
                frameType = TbtFields.FrameType.NAVIGATION,
                icon = ClusterIcon.WRONG_WAY,
                isAM = true,
                stepMetres = 0,
                totalMetres = 0,
                etaHour = 0,
                etaMinute = 0
            )
            return try {
                DashboardIntent.Guidance(fields, TbtFrame.encode(fields))
            } catch (e: TbtEncodingError) {
                DashboardIntent.Clear(ClearReason.InvalidValues(e))
            }
        }
        if (!snapshot.state.allowsGuidance) return DashboardIntent.Clear(ClearReason.NotGuiding(snapshot.state))
        if (snapshot.state == NavigationState.Active && awaitMeasurementAfterReroute != null) {
            return DashboardIntent.Clear(ClearReason.NotGuiding(NavigationState.Rerouting))
        }
        if (clock.now >= (snapshot.measurementAt ?: snapshot.observedAt) + configuration.freshness) {
            return DashboardIntent.Clear(ClearReason.Stale)
        }

        if (driver != null) {
            if (snapshot.state == NavigationState.Arrived) {
                return displayIntent(ClusterGuidance.Phase.ARRIVED, Maneuver.ARRIVAL)
            }
            val step = snapshot.step ?: return DashboardIntent.Clear(ClearReason.NoStep)
            val total = snapshot.remainingMetres ?: return DashboardIntent.Clear(ClearReason.MissingProgress)
            val arrival = etaMs(snapshot) ?: return DashboardIntent.Clear(ClearReason.MissingProgress)
            return displayIntent(ClusterGuidance.Phase.TURN, step.maneuver, step, total, arrival)
        }

        val fields = if (snapshot.state == NavigationState.Arrived) {
            val eta = etaClock(clock.wallNowMs)
            TbtFields(
                frameType = TbtFields.FrameType.NAVIGATION,
                icon = ClusterIcon.DESTINATION_REACHED,
                isAM = eta.isAM,
                stepMetres = 0,
                totalMetres = 0,
                etaHour = eta.hour,
                etaMinute = eta.minute
            )
        } else {
            val step = snapshot.step ?: return DashboardIntent.Clear(ClearReason.NoStep)
            val stepForIcon = if (blinksCloseTurns) step.distanceMetres else maxOf(step.distanceMetres, 1_000)
            val icon = ManeuverMapper.icon(step.maneuver, stepForIcon)
                ?: return DashboardIntent.Clear(ClearReason.UnsupportedManeuver)
            val exit = ManeuverMapper.roundaboutExit(
                step.maneuver,
                step.roundaboutDirection,
                configuration.roundaboutCalibration
            ) ?: return DashboardIntent.Clear(ClearReason.UnsupportedManeuver)
            val total = snapshot.remainingMetres ?: return DashboardIntent.Clear(ClearReason.MissingProgress)
            val arrival = etaMs(snapshot) ?: return DashboardIntent.Clear(ClearReason.MissingProgress)
            val eta = etaClock(arrival)
            TbtFields(
                frameType = TbtFields.FrameType.NAVIGATION,
                icon = icon,
                isAM = eta.isAM,
                stepMetres = step.distanceMetres,
                totalMetres = total,
                etaHour = eta.hour,
                etaMinute = eta.minute,
                roundaboutExit = exit,
                text = step.roadText
            )
        }
        return try {
            DashboardIntent.Guidance(fields, TbtFrame.encode(fields))
        } catch (e: TbtEncodingError) {
            DashboardIntent.Clear(ClearReason.InvalidValues(e))
        }
    }

    private val resendInterval: Duration
        get() = driver?.repeatInterval ?: configuration.navigationResendInterval

    private fun activeTimeZone(): TimeZone = configuration.timeZone ?: configuration.timeZoneProvider()

    private fun displayIntent(
        phase: ClusterGuidance.Phase,
        maneuver: Maneuver,
        step: GuidanceStep? = null,
        remaining: Int = 0,
        arrivalMs: Long? = null
    ): DashboardIntent {
        if ((step?.distanceMetres ?: 0) < 0 || remaining < 0) {
            return DashboardIntent.Clear(ClearReason.MissingProgress)
        }
        val dateMs = arrivalMs ?: clock.wallNowMs
        val at = ClusterClock.fromEpochMs(dateMs, activeTimeZone())
        val remainingMinutes = ceil(maxOf(dateMs - clock.wallNowMs, 0L) / 60_000.0).toInt()
        val guidance = ClusterGuidance(
            phase = phase,
            maneuver = maneuver,
            roundaboutExit = step?.roundaboutExit,
            roundaboutDirection = step?.roundaboutDirection,
            stepMetres = step?.distanceMetres ?: 0,
            remainingMetres = remaining,
            remainingMinutes = remainingMinutes,
            arrivalHour24 = at.clampedHour24,
            arrivalMinute = at.clampedMinute,
            roadText = step?.roadText,
            bend = bend,
            groupNeedsHelp = groupNeedsHelp
        )
        val rendered = driver?.display(guidance)
            ?: return DashboardIntent.Clear(ClearReason.UnsupportedManeuver)
        return DashboardIntent.Display(rendered)
    }

    private fun packetsFor(display: ClusterDisplay, now: MonotonicInstant, pump: ClusterWritePump): List<ByteArray> {
        val prevUnit = lastUnit
        if (pump.isNavigationWaiting && prevUnit != null) {
            if (prevUnit.first) hasOpened = false
            words = prevUnit.second
        }
        val opening = if (hasOpened) emptyList() else display.opening
        if (opening.isNotEmpty()) hasOpened = true
        lastUnit = opening.isNotEmpty() to words
        return opening + wordsAndPackets(display, now)
    }

    private fun wordsAndPackets(display: ClusterDisplay, now: MonotonicInstant): List<ByteArray> {
        if (display.words.isEmpty()) return display.packets
        val prev = words
        if (prev != null && packetListsEqual(prev.packets, display.words)) {
            val age = now - prev.sentAt
            if (!((prev.times < 2 && age >= 1.seconds) || age >= 15.seconds)) {
                return display.packets
            }
            words = Words(display.words, now, prev.times + 1)
        } else {
            words = Words(display.words, now, 1)
        }
        return display.words + display.packets
    }

    private fun packetListsEqual(a: List<ByteArray>, b: List<ByteArray>): Boolean {
        if (a.size != b.size) return false
        for (i in a.indices) if (!a[i].contentEquals(b[i])) return false
        return true
    }

    private fun etaMs(snapshot: NavigationSnapshot): Long? =
        snapshot.destinationEtaMs ?: snapshot.remainingSeconds?.let { clock.wallNowMs + it * 1000L }

    private data class EtaClock(val hour: Int, val minute: Int, val isAM: Boolean)

    private fun etaClock(epochMs: Long): EtaClock {
        val cal = Calendar.getInstance(activeTimeZone())
        cal.timeInMillis = epochMs
        val hour24 = cal.get(Calendar.HOUR_OF_DAY)
        val hour12 = if (hour24 % 12 == 0) 12 else hour24 % 12
        return EtaClock(hour12, cal.get(Calendar.MINUTE), hour24 < 12)
    }

    private fun sync() {
        try {
            val next = evaluate()
            if (next != intent) {
                intent = next
                onIntentChange?.invoke(next)
            }
            val now = clock.now
            val held = diagnosticFrame
            if (held != null && (machine.session != null || now >= held.second)) {
                diagnosticFrame = null
            }
            val currentPump = pump
            if (linkRelease != null || currentPump == null) return

            val activeHeld = diagnosticFrame
            if (activeHeld != null) {
                val lastNav = lastNavigationSentAt
                if (lastNav == null || (now - lastNav) >= resendInterval) {
                    currentPump.submitNavigation(activeHeld.first)
                    lastNavigationSentAt = now
                    sentIntent = null
                }
            } else {
                sendIntent(currentPump, now)
            }

            val currentDriver = driver
            if (currentDriver != null) {
                val lastKeep = lastKeepaliveAt
                if (lastKeep == null || (now - lastKeep) >= currentDriver.keepaliveInterval) {
                    val lastNav = lastNavigationSentAt
                    val quiet = lastNav == null || (now - lastNav) >= currentDriver.keepaliveInterval
                    if (!currentDriver.keepaliveOnlyWhenQuiet || quiet) {
                        val clk = ClusterClock.fromEpochMs(clock.wallNowMs, activeTimeZone())
                        currentPump.submitKeepalive(
                            currentDriver.keepalive(clk, phoneStatus.batteryBars, groupNeedsHelp)
                        )
                    }
                    lastKeepaliveAt = now
                }
            } else {
                val profile = statusProfile
                val lastStatus = lastStatusSentAt
                if (profile != null && !statusPaused &&
                    (lastStatus == null || (now - lastStatus) >= configuration.statusInterval)
                ) {
                    val fields = GeneralStatusFields(
                        volume = phoneStatus.volume,
                        batteryBars = phoneStatus.batteryBars,
                        signal = phoneStatus.signal,
                        heartbeat = heartbeat.next(),
                        phoneModel = phoneStatus.phoneModel
                    )
                    val packet = GeneralStatusEncoder.encode(profile, fields)
                    currentPump.submitStatus(
                        if (phoneStatus.rawOverrides.isEmpty()) packet
                        else GeneralStatusEncoder.applying(phoneStatus.rawOverrides, packet, profile)
                    )
                    lastStatusSentAt = now
                }
            }
        } finally {
            onActivity?.invoke()
        }
    }

    companion object {
        private const val REASON_LEGACY = "legacy"
    }

    private fun sendIntent(pump: ClusterWritePump, now: MonotonicInstant) {
        when (val current = intent) {
            is DashboardIntent.Guidance, is DashboardIntent.Display -> {
                val lastNav = lastNavigationSentAt
                val due = lastNav == null || (now - lastNav) >= resendInterval
                if (sentIntent != current || due) {
                    when (current) {
                        is DashboardIntent.Guidance -> pump.submitNavigation(current.frame)
                        is DashboardIntent.Display -> pump.submitNavigation(packetsFor(current.display, now, pump))
                        is DashboardIntent.Clear -> Unit
                    }
                    lastNavigationSentAt = now
                    sentIntent = current
                    delivery = DashboardDelivery.GUIDANCE_SUBMITTED
                }
            }
            is DashboardIntent.Clear -> {
                if (sentIntent !is DashboardIntent.Clear) {
                    submitClear(pump)
                    words = null
                    sentIntent = current
                    lastNavigationSentAt = null
                }
            }
        }
    }
}
