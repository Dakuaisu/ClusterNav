package com.clusternav.android.group

import android.content.Context
import androidx.core.content.edit
import com.clusternav.android.BuildConfig
import com.clusternav.android.location.AndroidLocationSource
import com.clusternav.android.location.LocationOwner
import com.clusternav.android.persistence.SafeFileIO
import com.clusternav.android.voice.AndroidVoiceGuide
import com.clusternav.android.voice.VoiceImportance
import com.clusternav.core.destinations.Coordinate
import com.clusternav.core.diagnostics.DiagnosticsLog
import com.clusternav.core.domain.MonotonicInstant
import com.clusternav.core.domain.RideClock
import com.clusternav.core.group.GroupArrivalWatch
import com.clusternav.core.group.GroupGap
import com.clusternav.core.group.GroupInvite
import com.clusternav.core.group.GroupLink
import com.clusternav.core.group.GroupMessage
import com.clusternav.core.group.GroupRider
import com.clusternav.core.group.GroupRoster
import com.clusternav.core.group.RelayFrame
import com.clusternav.core.guidance.AdmittedFix
import com.clusternav.core.guidance.LocationSample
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
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@Serializable
data class GroupMembership(
    val inviteCode: String,
    val riderId: String,
    val joinedAtMs: Long,
    val roleWire: String? = null,
    val wasAdmitted: Boolean = false
)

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
    val riderDistances: Map<UUID, String> = emptyMap(),
    val meet: GroupMessage.Meet? = null,
    val sharedPlan: GroupMessage.Plan? = null,
    val latestAlert: String? = null,
    val separationWarning: String? = null,
    val noteIsWaiting: Boolean = false,
    val meetIsWaiting: Boolean = false,
    val planIsWaiting: Boolean = false,
    val rejoinable: GroupMembership? = null,
    val warnMetres: Double = 2_000.0,
    val hasPinnedHelp: Boolean = false,
    val canMeetHere: Boolean = false
) {
    val hasHelpAlert: Boolean get() = hasPinnedHelp || riders.any { it.needsHelp }
}

class GroupRideController(
    context: Context,
    private val clock: RideClock,
    private val location: AndroidLocationSource,
    private val voice: AndroidVoiceGuide,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    val relayHost: String = BuildConfig.RELAY_HOST,
    transportOverride: GroupTransportPort? = null,
    private val storageDir: File = context.noBackupFilesDir,
    private val savesEnergy: () -> Boolean = { false }
) {
    val isAvailable: Boolean get() = relayHost.isNotBlank()

    private val transport: GroupTransportPort = transportOverride ?: GroupTransport(context, relayHost, scope)
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val jsonCodec = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val membershipFile = File(storageDir, "group.json")

    private data class SentMessage(
        val id: String,
        val noteId: UUID?,
        val meetSet: Long?,
        val planSet: Long?,
        val clearsKept: Boolean
    )

    private data class OutgoingNote(
        val sent: GroupMessage.SentNote,
        val kind: GroupQuickNote,
        val isAboutHelp: Boolean,
        val writtenAt: MonotonicInstant,
        var provenAt: MonotonicInstant? = null
    ) {
        fun isOver(now: MonotonicInstant): Boolean {
            val proven = provenAt
            return if (proven != null) {
                (now - proven) >= if (isAboutHelp) GroupRoster.HELP_LIFETIME else NOTE_LIFETIME
            } else {
                !isAboutHelp && (now - writtenAt) >= UNSENT_NOTE_LIFETIME
            }
        }
    }

    private var riderId: UUID = run {
        val stored = prefs.getString("riderId", null)
        val parsed = stored?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        parsed ?: UUID.randomUUID().also { prefs.edit { putString("riderId", it.toString()) } }
    }
    private var roster = GroupRoster()
    private var endsAt: MonotonicInstant? = null
    private var joinedAtMs: Long = 0L
    private var joinedMonotonic: MonotonicInstant? = null
    private var sessionJoinedWallMs: Long = 0L
    private var currentFix: AdmittedFix? = null
    private var lastSentMs: Long = 0L
    private var lastSent: MonotonicInstant? = null
    private var lastHeard: MonotonicInstant = clock.now
    private var admitted = false
    private var returning = false
    private var outgoingNote: OutgoingNote? = null
    private var interruptedNote: OutgoingNote? = null
    private var offeredPlan: GroupMessage.Plan? = null
    private var planIsKept = false
    private val unproven = mutableListOf<SentMessage>()
    private var calls = mutableListOf<Pair<UUID, String>>()
    private var apartSince = mutableMapOf<UUID, MonotonicInstant>()
    private var warnedRiders = mutableSetOf<UUID>()
    private val arrivalWatch = GroupArrivalWatch()
    private var announcesArrivals: Boolean = prefs.getBoolean("groupAnnouncesArrivals", false)
    private var loopJob: Job? = null

    private val initialWarn = prefs.getFloat("warnMetres", 2_000f).toDouble()
    private var rejoinableMembership: GroupMembership? = loadMembership()

    private val _ui = MutableStateFlow(
        GroupUiState(
            displayName = prefs.getString("displayName", "Rider") ?: "Rider",
            warnMetres = initialWarn,
            rejoinable = rejoinableMembership
        )
    )
    val ui: StateFlow<GroupUiState> = _ui.asStateFlow()

    var onHelpChanged: ((Boolean) -> Unit)? = null
    var onDiagnosticsEvent: ((DiagnosticsLog.Event) -> Unit)? = null
    var routeProgressProvider: () -> Pair<com.clusternav.core.routing.RouteLine, Double>? = { null }
    var ownStopsProvider: () -> List<GroupArrivalWatch.Place> = { emptyList() }
    var speaksGroupNews: () -> Boolean = { true }

    fun setAnnouncesArrivals(enabled: Boolean) {
        announcesArrivals = enabled
        prefs.edit { putBoolean("groupAnnouncesArrivals", enabled) }
        if (!enabled) arrivalWatch.reset()
    }

    init {
        location.addAdmittedFixListener { fix ->
            if (_ui.value.active) {
                currentFix = fix
                val canMeet = freshAdmittedSample() != null
                if (_ui.value.canMeetHere != canMeet) {
                    _ui.value = _ui.value.copy(canMeetHere = canMeet)
                }
            }
        }
        transport.onConnecting = {
            if (_ui.value.active && !expireIfEnded()) {
                lastHeard = clock.now
                _ui.value = _ui.value.copy(connection = GroupConnectionState.CONNECTING)
            }
        }
        transport.onMessage = { frame -> handleIncoming(frame) }
        transport.onGot = { id ->
            if (!expireIfEnded()) {
                lastHeard = clock.now
                admitted = true
                persistCurrentMembership()
                prove { it.id == id }
            }
        }
        transport.onVersion = {
            if (_ui.value.active && !expireIfEnded()) {
                lastHeard = clock.now
                admitted = true
                persistCurrentMembership()
                if (offeredPlan != null && confirms() && !planIsKept) {
                    sendNow(keepOverride = true)
                }
            }
        }
        transport.onConnected = {
            if (!expireIfEnded()) {
                lastHeard = clock.now
                synchronized(unproven) { unproven.clear() }
                planIsKept = false
                _ui.value = _ui.value.copy(connection = GroupConnectionState.ONLINE)
                onDiagnosticsEvent?.invoke(DiagnosticsLog.Event.Group(DiagnosticsLog.GroupLinkSummary.Online))
                sendNow(keepOverride = null)
            }
        }
        transport.onDisconnected = { code ->
            handleDisconnect(code)
        }
    }

    private fun confirms(): Boolean = transport.relayVersion >= 2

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
        val matchesSaved = rejoinableMembership?.let { GroupInvite.fromSecretText(it.inviteCode) } == offered
        startGroup(invite = offered, name = name, rejoining = matchesSaved)
    }

    fun dismissOffer() {
        _ui.value = _ui.value.copy(offeredInvite = null, inviteProblem = null)
    }

    fun setWarnMetres(metres: Double) {
        prefs.edit { putFloat("warnMetres", metres.toFloat()) }
        apartSince.clear()
        warnedRiders.clear()
        _ui.value = _ui.value.copy(warnMetres = metres, separationWarning = null)
    }

    fun startGroup(
        invite: GroupInvite = GroupInvite.generate(),
        name: String = _ui.value.displayName,
        rejoining: Boolean = false
    ) {
        if (!isAvailable) return
        val wasSameInvite = _ui.value.invite == invite
        val prevJoinedAtMs = joinedAtMs
        val prevAdmitted = admitted
        val matchingSaved = rejoinableMembership?.takeIf { GroupInvite.fromSecretText(it.inviteCode) == invite }
        val effectiveRejoin = rejoining || matchingSaved != null || wasSameInvite
        val effectiveJoinedAtMs = when {
            wasSameInvite && _ui.value.active && prevJoinedAtMs > 0L -> prevJoinedAtMs
            matchingSaved != null -> matchingSaved.joinedAtMs
            else -> clock.wallNowMs
        }
        val remainingMs = if (effectiveRejoin) {
            LIFETIME_MS - (clock.wallNowMs - effectiveJoinedAtMs).coerceAtLeast(0L)
        } else {
            LIFETIME_MS
        }
        if (effectiveRejoin && remainingMs <= 0L) {
            forgetRejoinable()
            _ui.value = _ui.value.copy(inviteProblem = "The group ride ended after 12 hours.")
            return
        }
        if (_ui.value.active) {
            leaveGroup()
        }
        val cleanName = GroupMessage.cleaned(name).ifBlank { "Rider" }
        prefs.edit { putString("displayName", cleanName) }
        if (!effectiveRejoin) {
            riderId = UUID.randomUUID()
            prefs.edit { putString("riderId", riderId.toString()) }
            lastSentMs = 0L
        } else if (matchingSaved != null && !wasSameInvite) {
            runCatching { UUID.fromString(matchingSaved.riderId) }.getOrNull()?.let { riderId = it }
        }
        roster = GroupRoster()
        joinedAtMs = effectiveJoinedAtMs
        endsAt = clock.now + remainingMs.milliseconds
        joinedMonotonic = clock.now
        sessionJoinedWallMs = clock.wallNowMs
        currentFix = null
        lastHeard = clock.now
        admitted = false
        returning = effectiveRejoin && (matchingSaved?.wasAdmitted ?: prevAdmitted)
        val effectiveRole = matchingSaved?.roleWire?.let { GroupMessage.Role.fromWire(it) } ?: _ui.value.role
        outgoingNote = null
        interruptedNote = null
        offeredPlan = null
        planIsKept = false
        synchronized(unproven) { unproven.clear() }
        calls.clear()
        apartSince.clear()
        warnedRiders.clear()
        rejoinableMembership = null
        onHelpChanged?.invoke(false)
        _ui.value = GroupUiState(
            active = true,
            invite = invite,
            inviteLink = invite.link(relayHost),
            displayName = cleanName,
            role = effectiveRole,
            connection = GroupConnectionState.CONNECTING,
            warnMetres = _ui.value.warnMetres,
            rejoinable = null
        )
        persistCurrentMembership()
        location.acquire(LocationOwner.GROUP)
        onDiagnosticsEvent?.invoke(DiagnosticsLog.Event.Group(DiagnosticsLog.GroupLinkSummary.Connecting))
        transport.connect(invite.room)
        startLoop()
    }

    fun rejoinGroup() {
        val saved = rejoinableMembership ?: return
        if (!isMembershipCurrent(saved, clock.wallNowMs)) {
            forgetRejoinable()
            return
        }
        val parsedInvite = GroupInvite.fromSecretText(saved.inviteCode) ?: run {
            forgetRejoinable()
            return
        }
        runCatching { UUID.fromString(saved.riderId) }.getOrNull()?.let { riderId = it }
        _ui.value = _ui.value.copy(role = GroupMessage.Role.fromWire(saved.roleWire))
        startGroup(invite = parsedInvite, name = _ui.value.displayName, rejoining = true)
    }

    fun forgetRejoinable() {
        rejoinableMembership = null
        runCatching { membershipFile.delete() }
        _ui.value = _ui.value.copy(rejoinable = null)
    }

    fun checkConnection() {
        expireIfEnded()
    }

    private fun expireIfEnded(): Boolean {
        if (!_ui.value.active) return false
        val limit = endsAt
        val wallExpired = joinedAtMs > 0L && (clock.wallNowMs - joinedAtMs) >= LIFETIME_MS
        if ((limit != null && clock.now >= limit) || wallExpired) {
            leaveGroupInternal(sendGoodbye = false)
            forgetRejoinable()
            _ui.value = _ui.value.copy(inviteProblem = "The group ride ended after 12 hours.")
            return true
        }
        return false
    }

    fun leaveGroup() {
        leaveGroupInternal(sendGoodbye = true)
    }

    private fun leaveGroupInternal(sendGoodbye: Boolean) {
        val current = _ui.value
        val invite = current.invite
        if (sendGoodbye && invite != null) {
            val saved = GroupMembership(
                inviteCode = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(invite.secret),
                riderId = riderId.toString(),
                joinedAtMs = joinedAtMs.takeIf { it > 0L } ?: clock.wallNowMs,
                roleWire = current.role?.wireValue,
                wasAdmitted = admitted
            )
            if (isMembershipCurrent(saved, clock.wallNowMs)) {
                rejoinableMembership = saved
                saveMembership(saved)
            } else {
                rejoinableMembership = null
                runCatching { membershipFile.delete() }
            }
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
        } else {
            rejoinableMembership = null
            runCatching { membershipFile.delete() }
        }
        transport.disconnect()
        location.release(LocationOwner.GROUP)
        arrivalWatch.reset()
        loopJob?.cancel()
        loopJob = null
        endsAt = null
        joinedAtMs = 0L
        joinedMonotonic = null
        sessionJoinedWallMs = 0L
        currentFix = null
        lastSent = null
        outgoingNote = null
        interruptedNote = null
        offeredPlan = null
        planIsKept = false
        synchronized(unproven) { unproven.clear() }
        calls.clear()
        apartSince.clear()
        warnedRiders.clear()
        roster = GroupRoster()
        onHelpChanged?.invoke(false)
        _ui.value = GroupUiState(
            displayName = current.displayName,
            warnMetres = current.warnMetres,
            rejoinable = rejoinableMembership
        )
        onDiagnosticsEvent?.invoke(DiagnosticsLog.Event.Group(DiagnosticsLog.GroupLinkSummary.Offline))
    }

    fun setDisplayName(name: String) {
        val clean = GroupMessage.cleaned(name).ifBlank { "Rider" }
        prefs.edit { putString("displayName", clean) }
        _ui.value = _ui.value.copy(displayName = clean)
    }

    fun setRole(role: GroupMessage.Role?) {
        if (expireIfEnded()) return
        _ui.value = _ui.value.copy(role = role)
        persistCurrentMembership()
        sendNow(keepOverride = false)
    }

    fun sendQuickNote(note: GroupQuickNote): Boolean {
        if (!_ui.value.active || expireIfEnded()) return false
        if (_ui.value.noteIsWaiting && outgoingNote?.kind == GroupQuickNote.HELP && note != GroupQuickNote.HELP && note != GroupQuickNote.ALL_GOOD) {
            return false
        }
        forgetOldNote()
        val current = outgoingNote
        val isAboutHelp = note == GroupQuickNote.HELP || (note == GroupQuickNote.ALL_GOOD && (current?.isAboutHelp == true || interruptedNote != null))
        interruptedNote = when {
            isAboutHelp -> null
            current?.isAboutHelp == true -> current
            else -> interruptedNote
        }
        outgoingNote = OutgoingNote(
            sent = GroupMessage.SentNote(kind = note),
            kind = note,
            isAboutHelp = isAboutHelp,
            writtenAt = clock.now
        )
        _ui.value = _ui.value.copy(noteIsWaiting = true)
        sendNow(keepOverride = note == GroupQuickNote.HELP)
        return true
    }

    fun dismissBanner() {
        calls.clear()
        _ui.value = _ui.value.copy(latestAlert = null, hasPinnedHelp = false)
        onHelpChanged?.invoke(roster.riders.any { it.needsHelp })
    }

    fun setMeetingPoint(coordinate: Coordinate?) {
        if (!_ui.value.active || expireIfEnded()) return
        val meet = GroupMessage.Meet(at = coordinate, by = _ui.value.displayName, set = nextSentMs())
        roster.setMeet(meet)
        _ui.value = _ui.value.copy(meet = roster.meet, meetIsWaiting = true)
        sendNow(keepOverride = true)
    }

    fun setMeetingPointHere(): Boolean {
        if (!_ui.value.active || expireIfEnded()) return false
        val sample = freshAdmittedSample() ?: run {
            _ui.value = _ui.value.copy(canMeetHere = false)
            return false
        }
        setMeetingPoint(sample.coordinate)
        return true
    }

    fun clearMeetingPoint() = setMeetingPoint(null)

    fun sharePlan(places: List<Pair<Coordinate, String>>) {
        if (!_ui.value.active || expireIfEnded() || places.isEmpty()) return
        val plan = GroupMessage.Plan(
            places = places.take(9).map { GroupMessage.Plan.Place.create(it.first, it.second) },
            by = _ui.value.displayName,
            set = nextSentMs()
        )
        val stamped = roster.offer(plan)
        offeredPlan = stamped
        _ui.value = _ui.value.copy(planIsWaiting = true)
        sendNow(keepOverride = null)
    }

    private fun handleDisconnect(code: Int?) {
        if (!_ui.value.active) return
        if (code == GROUP_FULL_CODE && !admitted) {
            val wasReturning = returning
            leaveGroup()
            if (!wasReturning) forgetRejoinable()
            _ui.value = _ui.value.copy(inviteProblem = "That group already has 16 riders.")
            return
        }
        synchronized(unproven) { unproven.clear() }
        _ui.value = _ui.value.copy(connection = GroupConnectionState.OFFLINE)
        onDiagnosticsEvent?.invoke(DiagnosticsLog.Event.Group(DiagnosticsLog.GroupLinkSummary.Closed(code)))
    }

    private fun startLoop() {
        loopJob?.cancel()
        loopJob = scope.launch {
            while (_ui.value.active) {
                if (expireIfEnded()) return@launch
                val conn = _ui.value.connection
                val silence = clock.now - lastHeard
                if (conn == GroupConnectionState.CONNECTING && silence > CONNECT_LIMIT) {
                    transport.dropForReconnect()
                    handleDisconnect(null)
                } else if (conn == GroupConnectionState.ONLINE && silence > SILENCE_LIMIT) {
                    transport.dropForReconnect()
                    handleDisconnect(null)
                }
                roster.prune(clock.now)
                forgetOldNote()
                checkArrivals()
                updateDerivedState()
                sendIfDue()
                delay(TICK_INTERVAL_MS)
            }
        }
    }

    private fun forgetOldNote() {
        if (interruptedNote?.isOver(clock.now) == true) {
            interruptedNote = null
        }
        val old = outgoingNote ?: return
        if (old.isOver(clock.now)) {
            outgoingNote = interruptedNote
            interruptedNote = null
            _ui.value = _ui.value.copy(noteIsWaiting = outgoingNote?.let { it.provenAt == null } ?: false)
        }
    }

    private fun isWaiting(): Boolean {
        val ui = _ui.value
        return ui.noteIsWaiting || ui.meetIsWaiting || ui.planIsWaiting || keepsOldPlan()
    }

    private fun keepsOldPlan(): Boolean = planIsKept && offeredPlan == null

    private fun sendIfDue() {
        val moving = (currentFix?.sample?.cleanSpeed ?: 2.0) > 1.0
        val interval = when {
            isWaiting() -> kotlin.time.Duration.parse("2s")
            moving -> if (savesEnergy()) kotlin.time.Duration.parse("6s") else kotlin.time.Duration.parse("2s")
            else -> kotlin.time.Duration.parse("10s")
        }
        val prev = lastSent
        if (prev == null || (clock.now - prev) + kotlin.time.Duration.parse("1s") >= interval) {
            sendNow(keepOverride = null)
        }
    }

    private fun sendNow(keepOverride: Boolean?) {
        if (expireIfEnded()) return
        val invite = _ui.value.invite ?: return
        if (transport.state.value != GroupConnectionState.ONLINE) return
        forgetOldNote()
        val base = baseMessage()
        val withPlan = offeredPlan?.takeIf { _ui.value.planIsWaiting || planIsKept }?.let { plan ->
            runCatching { base.copy(plan = plan).sealed(invite) }.getOrNull()
                ?.takeIf { it.length <= GroupMessage.MAX_SEALED_LENGTH }
        }
        val sealed = withPlan ?: runCatching { base.sealed(invite) }.getOrNull()
            ?.takeIf { it.length <= GroupMessage.MAX_SEALED_LENGTH } ?: return

        val waiting = isWaiting()
        val clearsKept = keepsOldPlan()
        if (waiting) {
            synchronized(unproven) {
                unproven.add(
                    SentMessage(
                        id = RelayFrame.idOf(sealed),
                        noteId = base.note?.id,
                        meetSet = base.meet?.set,
                        planSet = if (withPlan != null) offeredPlan?.set else null,
                        clearsKept = clearsKept
                    )
                )
                if (unproven.size > MAX_UNPROVEN) unproven.removeAt(0)
            }
        }
        val keeps = keepOverride ?: (confirms() && (withPlan != null || clearsKept))
        if (confirms() && withPlan != null) planIsKept = true
        lastSent = clock.now
        transport.send(sealed, keep = keeps)
    }

    private fun prove(predicate: (SentMessage) -> Boolean) {
        val proven = synchronized(unproven) {
            val lastIdx = unproven.indexOfLast(predicate)
            if (lastIdx < 0) return
            val matched = unproven.subList(0, lastIdx + 1).filter(predicate)
            unproven.subList(0, lastIdx + 1).clear()
            matched
        }

        var noteWaiting = _ui.value.noteIsWaiting
        var meetWaiting = _ui.value.meetIsWaiting
        var planWaiting = _ui.value.planIsWaiting
        val activePlanSet = offeredPlan?.set
        if (activePlanSet != null && proven.any { it.planSet == activePlanSet }) planWaiting = false
        if (keepsOldPlan() && proven.any { it.clearsKept }) planIsKept = false
        val activeMeetSet = roster.meet?.set
        if (activeMeetSet != null && proven.any { it.meetSet == activeMeetSet }) meetWaiting = false
        val activeNote = outgoingNote
        if (noteWaiting && activeNote != null && proven.any { it.noteId == activeNote.sent.id }) {
            activeNote.provenAt = clock.now
            noteWaiting = false
        }
        _ui.value = _ui.value.copy(
            noteIsWaiting = noteWaiting,
            meetIsWaiting = meetWaiting,
            planIsWaiting = planWaiting
        )
    }

    private fun freshAdmittedSample(): LocationSample? {
        val joinedMono = joinedMonotonic ?: return null
        val fix = currentFix ?: return null
        return if (fix.measuredAt >= joinedMono &&
            fix.sample.timestampMs >= sessionJoinedWallMs &&
            clock.now < fix.expiresAt
        ) {
            fix.sample
        } else {
            null
        }
    }

    private fun baseMessage(): GroupMessage {
        val sample = freshAdmittedSample()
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
            note = outgoingNote?.sent,
            meet = roster.meet,
            role = _ui.value.role?.wireValue
        )
    }

    private fun handleIncoming(frame: String) {
        if (expireIfEnded()) return
        val invite = _ui.value.invite ?: return
        val (msg, heldFor) = GroupMessage.open(frame, invite, clock.wallNowMs / 1000.0) ?: return
        if (msg.rider == riderId) return
        lastHeard = clock.now
        admitted = true
        persistCurrentMembership()
        val events = roster.receive(msg, heldFor, clock.now)
        for (ev in events) {
            when (ev) {
                is GroupRoster.Event.Joined -> if (speaksGroupNews()) {
                    voice.announce(
                        "${ev.name} joined the group.",
                        "${ev.name} se unió al grupo.",
                        importance = VoiceImportance.ROUTINE
                    )
                }
                is GroupRoster.Event.Left -> if (speaksGroupNews()) {
                    voice.announce(
                        "${ev.name} left the group.",
                        "${ev.name} salió del grupo.",
                        importance = VoiceImportance.ROUTINE
                    )
                }
                is GroupRoster.Event.Note -> {
                    val label = when (ev.kind) {
                        GroupQuickNote.FUEL -> "stopping for fuel"
                        GroupQuickNote.WAIT -> "wait for me"
                        GroupQuickNote.PULL_OVER -> "pulling over"
                        GroupQuickNote.GO_ON -> "go on without me"
                        GroupQuickNote.ALL_GOOD -> "all good"
                        GroupQuickNote.HELP -> "needs help"
                    }
                    val text = "${ev.name}: $label"
                    if (ev.kind == GroupQuickNote.HELP) {
                        val existingIdx = calls.indexOfFirst { it.first == ev.riderId }
                        if (existingIdx >= 0) calls[existingIdx] = ev.riderId to text else calls.add(ev.riderId to text)
                        _ui.value = _ui.value.copy(
                            latestAlert = calls.joinToString("\n") { it.second },
                            hasPinnedHelp = true
                        )
                    } else if (ev.kind == GroupQuickNote.ALL_GOOD && calls.any { it.first == ev.riderId }) {
                        calls.removeAll { it.first == ev.riderId }
                        _ui.value = _ui.value.copy(
                            latestAlert = if (calls.isEmpty()) text else calls.joinToString("\n") { it.second },
                            hasPinnedHelp = calls.isNotEmpty()
                        )
                    } else if (calls.isEmpty()) {
                        _ui.value = _ui.value.copy(latestAlert = text)
                    }
                    if (speaksGroupNews()) {
                        val isHelp = ev.kind == GroupQuickNote.HELP
                        voice.announce(
                            "${ev.name} says $label.",
                            "${ev.name}: $label.",
                            importance = if (isHelp) VoiceImportance.URGENT else VoiceImportance.ROUTINE,
                            whileRelevant = if (isHelp) {
                                { calls.any { it.first == ev.riderId } }
                            } else {
                                null
                            }
                        )
                    }
                }
                is GroupRoster.Event.Meet -> {
                    _ui.value = _ui.value.copy(meetIsWaiting = false)
                    if (calls.isEmpty()) _ui.value = _ui.value.copy(latestAlert = "${ev.by} set a meeting point.")
                }
                is GroupRoster.Event.MeetCleared -> {
                    _ui.value = _ui.value.copy(meetIsWaiting = false)
                    if (calls.isEmpty()) _ui.value = _ui.value.copy(latestAlert = "${ev.by} cleared the meeting point.")
                }
                is GroupRoster.Event.Plan -> {
                    offeredPlan = null
                    _ui.value = _ui.value.copy(planIsWaiting = false)
                    if (calls.isEmpty()) _ui.value = _ui.value.copy(latestAlert = "${ev.by} shared a route.")
                }
            }
        }
        checkArrivals()
        updateDerivedState()
    }

    private fun checkArrivals() {
        if (!announcesArrivals) return
        val places = buildList {
            addAll(ownStopsProvider())
            roster.meet?.at?.let { add(GroupArrivalWatch.Place(it, "the meeting point")) }
            roster.plan?.places?.forEach { p ->
                add(GroupArrivalWatch.Place(p.at, p.label.ifBlank { "a stop" }))
            }
            offeredPlan?.places?.forEach { p ->
                add(GroupArrivalWatch.Place(p.at, p.label.ifBlank { "a stop" }))
            }
        }.distinct()
        if (places.isEmpty()) return
        for (arrival in arrivalWatch.check(roster.riders, places, clock.now)) {
            if (calls.isEmpty()) {
                _ui.value = _ui.value.copy(latestAlert = arrival.english)
            }
            if (speaksGroupNews()) {
                voice.announce(arrival.english, arrival.spanish, importance = VoiceImportance.ROUTINE)
            }
        }
    }

    private fun updateDerivedState() {
        val riders = roster.riders
        val help = calls.isNotEmpty() || riders.any { it.needsHelp }
        onHelpChanged?.invoke(help)

        val mySample = location.latestSample.value
        val distances = mutableMapOf<UUID, String>()
        var separation: String? = null
        val warnMetres = _ui.value.warnMetres

        val routeProgress = routeProgressProvider()
        for (rider in riders) {
            val pos = rider.position?.at ?: continue
            if (mySample == null) continue
            val gap = GroupGap.compute(mySample, pos, route = routeProgress)
            val distText = if (gap.metres >= 1000.0) {
                String.format(Locale.ROOT, "%.1f km", gap.metres / 1000.0)
            } else {
                "${gap.metres.roundToInt()} m"
            }
            distances[rider.id] = when (gap.side) {
                GroupGap.Side.AHEAD -> "$distText ahead"
                GroupGap.Side.BEHIND -> "$distText behind"
                null -> if (gap.metres < 50.0) "With you" else "$distText away"
            }
            if (rider.isStale(clock.now)) {
                apartSince.remove(rider.id)
                continue
            }
            if (warnMetres > 0.0 && gap.metres < warnMetres / 2.0) {
                warnedRiders.remove(rider.id)
            }
            val isFar = warnMetres > 0.0 && gap.metres > warnMetres
            if (isFar && gap.side == null) continue
            val worthWarning = isFar && (gap.side == GroupGap.Side.BEHIND || rider.role == GroupMessage.Role.LEAD)
            if (!worthWarning) {
                apartSince.remove(rider.id)
                continue
            }
            val since = apartSince.getOrPut(rider.id) { clock.now }
            if ((clock.now - since) >= APART_FOR) {
                val km = (gap.metres / 1000.0).roundToInt()
                separation = if (gap.side == GroupGap.Side.AHEAD) {
                    "You are $km km behind ${rider.name}, the lead."
                } else {
                    "${rider.name} is $km km behind."
                }
                val spanish = if (gap.side == GroupGap.Side.AHEAD) {
                    "Estás a $km km detrás de ${rider.name}, líder."
                } else {
                    "${rider.name} está a $km km detrás."
                }
                if (warnedRiders.add(rider.id)) {
                    voice.speakLine(separation, spanish)
                }
            }
        }
        _ui.value = _ui.value.copy(
            riders = riders,
            riderDistances = distances,
            meet = roster.meet,
            sharedPlan = roster.plan,
            separationWarning = separation,
            hasPinnedHelp = calls.isNotEmpty(),
            canMeetHere = freshAdmittedSample() != null
        )
    }

    private fun nextSentMs(): Long {
        val now = clock.wallNowMs
        val next = if (now > lastSentMs) now else lastSentMs + 1L
        lastSentMs = next
        return next
    }

    private fun persistCurrentMembership() {
        val invite = _ui.value.invite ?: return
        saveMembership(
            GroupMembership(
                inviteCode = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(invite.secret),
                riderId = riderId.toString(),
                joinedAtMs = joinedAtMs.takeIf { it > 0L } ?: clock.wallNowMs,
                roleWire = _ui.value.role?.wireValue,
                wasAdmitted = admitted
            )
        )
    }

    private fun saveMembership(membership: GroupMembership) {
        storageDir.mkdirs()
        runCatching {
            SafeFileIO.writeTextAtomic(
                membershipFile,
                jsonCodec.encodeToString(GroupMembership.serializer(), membership)
            )
        }
    }

    private fun loadMembership(): GroupMembership? {
        val text = SafeFileIO.readTextAtomic(membershipFile) ?: return null
        val loaded = runCatching {
            jsonCodec.decodeFromString(GroupMembership.serializer(), text)
        }.getOrNull() ?: return null
        return if (isMembershipCurrent(loaded, clock.wallNowMs)) {
            loaded
        } else {
            runCatching { membershipFile.delete() }
            null
        }
    }

    companion object {
        const val PREFS_NAME = "clusternav_group"
        const val GROUP_FULL_CODE = 4_001
        private const val MAX_UNPROVEN = 30
        private const val TICK_INTERVAL_MS = 2_000L
        val NOTE_LIFETIME: Duration = 45.seconds
        val UNSENT_NOTE_LIFETIME: Duration = 300.seconds
        val SILENCE_LIMIT: Duration = 25.seconds
        val CONNECT_LIMIT: Duration = 12.seconds
        val APART_FOR: Duration = 15.seconds
        const val LIFETIME_MS: Long = 12L * 3_600L * 1_000L

        private fun isMembershipCurrent(m: GroupMembership, nowMs: Long): Boolean {
            val ageMs = nowMs - m.joinedAtMs
            return ageMs in -300_000L until LIFETIME_MS
        }
    }
}
