package com.clusternav.android.group

import android.content.Context
import com.clusternav.android.BuildConfig
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.RideClock
import com.clusternav.core.group.GroupInvite
import com.clusternav.core.group.GroupLink
import com.clusternav.core.group.GroupMessage
import com.clusternav.core.group.GroupRider
import com.clusternav.core.group.GroupRoster
import com.clusternav.core.input.GroupQuickNote
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.time.Duration.Companion.hours

data class GroupUiState(
    val active: Boolean = false,
    val invite: GroupInvite? = null,
    val inviteLink: String? = null,
    val offeredInvite: GroupInvite? = null,
    val inviteProblem: String? = null,
    val displayName: String = "Rider",
    val role: GroupMessage.Role? = null,
    val connection: GroupConnectionState = GroupConnectionState.OFFLINE,
    val riders: List<GroupRider> = emptyList(),
    val meet: GroupMessage.Meet? = null,
    val sharedPlan: GroupMessage.Plan? = null,
    val latestAlert: String? = null,
    val separationWarning: String? = null
) {
    val hasHelpAlert: Boolean get() = riders.any { it.needsHelp }
}

class GroupRideController(
    context: Context,
    private val clock: RideClock,
    private val location: AndroidLocationSource,
    private val voice: AndroidVoiceGuide,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val relayHost: String = BuildConfig.RELAY_HOST,
    transportOverride: GroupTransportPort? = null
) {
    val isAvailable: Boolean get() = relayHost.isNotBlank()

    private val transport: GroupTransportPort = transportOverride ?: GroupTransport(context, relayHost, scope)
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private var riderId: UUID = run {
        val stored = prefs.getString("riderId", null)
        val parsed = stored?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        parsed ?: UUID.randomUUID().also { prefs.edit().putString("riderId", it.toString()).apply() }
    }
    private var roster = GroupRoster()
    private var startedAt: MonotonicInstant? = null
    private var lastSentMs: Long = 0L
    private var lastNote: GroupMessage.SentNote? = null
    private var loopJob: Job? = null

    private val _ui = MutableStateFlow(
        GroupUiState(displayName = prefs.getString("displayName", "Rider") ?: "Rider")
    )
    val ui: StateFlow<GroupUiState> = _ui.asStateFlow()

    var onHelpChanged: ((Boolean) -> Unit)? = null

    init {
        transport.onMessage = { frame -> handleIncoming(frame) }
        transport.onConnected = {
            _ui.value = _ui.value.copy(connection = GroupConnectionState.ONLINE)
            sendNow(keep = true)
        }
        transport.onDisconnected = {
            _ui.value = _ui.value.copy(connection = GroupConnectionState.OFFLINE)
        }
    }

    fun openInvite(link: GroupLink) {
        if (!isAvailable) return
        when (link) {
            is GroupLink.Invitation -> {
                val mismatch = link.relay?.takeIf {
                    it.isNotBlank() && !it.equals(relayHost, ignoreCase = true)
                }?.let { other ->
                    "Your friends' app uses another relay ($other). You see each other only if yours uses the same one."
                }
                val offer = link.invite.takeIf { it != _ui.value.invite }
                _ui.value = _ui.value.copy(
                    offeredInvite = offer,
                    inviteProblem = mismatch
                )
            }
            GroupLink.Incomplete -> {
                _ui.value = _ui.value.copy(
                    offeredInvite = null,
                    inviteProblem = "That invitation is incomplete. Ask for it to be sent again."
                )
            }
        }
    }

    fun acceptOfferedInvite(name: String = _ui.value.displayName) {
        val offered = _ui.value.offeredInvite ?: return
        _ui.value = _ui.value.copy(offeredInvite = null, inviteProblem = null)
        startGroup(invite = offered, name = name)
    }

    fun dismissOffer() {
        _ui.value = _ui.value.copy(offeredInvite = null, inviteProblem = null)
    }

    fun startGroup(invite: GroupInvite = GroupInvite.generate(), name: String = _ui.value.displayName) {
        if (!isAvailable) return
        val wasSameInvite = _ui.value.invite == invite
        if (_ui.value.active) {
            leaveGroup()
        }
        val cleanName = GroupMessage.cleaned(name).ifBlank { "Rider" }
        prefs.edit().putString("displayName", cleanName).apply()
        if (!wasSameInvite) {
            riderId = UUID.randomUUID()
            prefs.edit().putString("riderId", riderId.toString()).apply()
            lastSentMs = 0L
        }
        roster = GroupRoster()
        startedAt = clock.now
        lastNote = null
        onHelpChanged?.invoke(false)
        _ui.value = GroupUiState(
            active = true,
            invite = invite,
            inviteLink = invite.link(relayHost),
            displayName = cleanName,
            role = _ui.value.role,
            connection = GroupConnectionState.CONNECTING
        )
        transport.connect(invite.room)
        startLoop()
    }

    fun leaveGroup() {
        val current = _ui.value
        val invite = current.invite
        if (invite != null) {
            val leaveMsg = GroupMessage(
                rider = riderId,
                sent = nextSentMs(),
                name = current.displayName,
                leaving = true
            )
            try {
                transport.send(leaveMsg.sealed(invite))
            } catch (_: Exception) {
            }
        }
        transport.disconnect()
        loopJob?.cancel()
        loopJob = null
        startedAt = null
        lastNote = null
        roster = GroupRoster()
        onHelpChanged?.invoke(false)
        _ui.value = GroupUiState(displayName = current.displayName)
    }

    fun setDisplayName(name: String) {
        val clean = GroupMessage.cleaned(name).ifBlank { "Rider" }
        prefs.edit().putString("displayName", clean).apply()
        _ui.value = _ui.value.copy(displayName = clean)
    }

    fun setRole(role: GroupMessage.Role?) {
        _ui.value = _ui.value.copy(role = role)
        sendNow(keep = false)
    }

    fun sendQuickNote(note: GroupQuickNote) {
        if (!_ui.value.active) return
        lastNote = GroupMessage.SentNote(kind = note)
        sendNow(keep = note == GroupQuickNote.HELP)
    }

    fun setMeetingPoint(coordinate: Coordinate?) {
        if (!_ui.value.active) return
        val meet = GroupMessage.Meet(at = coordinate, by = _ui.value.displayName, set = clock.wallNowMs)
        roster.setMeet(meet)
        _ui.value = _ui.value.copy(meet = roster.meet)
        sendNow(keep = true)
    }

    fun sharePlan(places: List<Pair<Coordinate, String>>) {
        if (!_ui.value.active || places.isEmpty()) return
        val plan = GroupMessage.Plan(
            places = places.take(9).map { GroupMessage.Plan.Place.create(it.first, it.second) },
            by = _ui.value.displayName,
            set = clock.wallNowMs
        )
        val stamped = roster.offer(plan)
        val invite = _ui.value.invite ?: return
        val msg = baseMessage().copy(plan = stamped)
        val sealed = runCatching { msg.sealed(invite) }.getOrNull() ?: return
        if (sealed.length <= GroupMessage.MAX_SEALED_LENGTH) {
            transport.send(sealed, keep = true)
        }
    }

    private fun startLoop() {
        loopJob?.cancel()
        loopJob = scope.launch {
            while (_ui.value.active) {
                val began = startedAt
                if (began != null && (clock.now - began) >= 12.hours) {
                    leaveGroup()
                    return@launch
                }
                roster.prune(clock.now)
                updateDerivedState()
                sendNow(keep = false)
                val speed = location.latestSample.value?.cleanSpeed ?: 0.0
                val delayMs = when {
                    speed >= 8.0 -> 2_000L
                    speed >= 1.5 -> 6_000L
                    else -> 10_000L
                }
                delay(delayMs)
            }
        }
    }

    private fun sendNow(keep: Boolean) {
        val invite = _ui.value.invite ?: return
        if (transport.state.value != GroupConnectionState.ONLINE) return
        val sealed = runCatching { baseMessage().sealed(invite) }.getOrNull() ?: return
        if (sealed.length <= GroupMessage.MAX_SEALED_LENGTH) {
            transport.send(sealed, keep = keep)
        }
    }

    private fun baseMessage(): GroupMessage {
        val sample = location.latestSample.value
        val pos = sample?.let {
            val ageSec = ((clock.wallNowMs - it.timestampMs) / 1000.0).coerceIn(0.0, 86_400.0)
            GroupMessage.Position(
                at = it.coordinate,
                accuracy = it.horizontalAccuracy.coerceIn(0.0, 10_000.0),
                speed = it.cleanSpeed?.takeIf { s -> s in 0.0..150.0 },
                course = it.cleanCourse,
                age = ageSec
            )
        }
        return GroupMessage(
            rider = riderId,
            sent = nextSentMs(),
            name = _ui.value.displayName,
            position = pos,
            note = lastNote,
            meet = roster.meet,
            role = _ui.value.role?.wireValue
        )
    }

    private fun handleIncoming(frame: String) {
        val invite = _ui.value.invite ?: return
        val (msg, heldFor) = GroupMessage.open(frame, invite, clock.wallNowMs / 1000.0) ?: return
        if (msg.rider == riderId) return
        val events = roster.receive(msg, heldFor, clock.now)
        for (ev in events) {
            when (ev) {
                is GroupRoster.Event.Joined -> voice.speakLine("${ev.name} joined the group.", "${ev.name} se unió al grupo.")
                is GroupRoster.Event.Left -> voice.speakLine("${ev.name} left the group.", "${ev.name} salió del grupo.")
                is GroupRoster.Event.Note -> {
                    val label = when (ev.kind) {
                        GroupQuickNote.FUEL -> "stopping for fuel"
                        GroupQuickNote.WAIT -> "wait for me"
                        GroupQuickNote.PULL_OVER -> "pulling over"
                        GroupQuickNote.GO_ON -> "go on without me"
                        GroupQuickNote.ALL_GOOD -> "all good"
                        GroupQuickNote.HELP -> "needs help"
                    }
                    _ui.value = _ui.value.copy(latestAlert = "${ev.name}: $label")
                    voice.speakLine("${ev.name} says $label.", "${ev.name}: $label.", interrupt = ev.kind == GroupQuickNote.HELP)
                }
                is GroupRoster.Event.Meet -> _ui.value = _ui.value.copy(latestAlert = "${ev.by} set a meeting point.")
                is GroupRoster.Event.MeetCleared -> _ui.value = _ui.value.copy(latestAlert = "${ev.by} cleared the meeting point.")
                is GroupRoster.Event.Plan -> _ui.value = _ui.value.copy(latestAlert = "${ev.by} shared a route.")
            }
        }
        updateDerivedState()
    }

    private fun updateDerivedState() {
        val riders = roster.riders
        val help = riders.any { it.needsHelp }
        onHelpChanged?.invoke(help)

        var separation: String? = null
        val myRole = _ui.value.role
        val myCoord = location.latestSample.value?.coordinate
        if (myRole == GroupMessage.Role.LEAD && myCoord != null) {
            val sweep = riders.firstOrNull { it.role == GroupMessage.Role.SWEEP && it.position != null }
            val dist = sweep?.position?.at?.distanceTo(myCoord)
            if (dist != null && dist > 1_500.0) {
                separation = "Sweep is ${(dist / 1000.0).format1()} km behind."
            }
        }
        _ui.value = _ui.value.copy(
            riders = riders,
            meet = roster.meet,
            sharedPlan = roster.plan,
            separationWarning = separation
        )
    }

    private fun nextSentMs(): Long {
        val now = clock.wallNowMs
        val next = if (now > lastSentMs) now else lastSentMs + 1L
        lastSentMs = next
        return next
    }

    private fun Double.format1(): String = String.format(java.util.Locale.ROOT, "%.1f", this)

    companion object {
        const val PREFS_NAME = "clusternav_group"
    }
}
