package com.clusternav.core.setup

import com.clusternav.core.domain.ClusterGATT
import com.clusternav.core.protocol.ClusterIcon
import com.clusternav.core.protocol.GeneralStatusEncoder
import com.clusternav.core.protocol.GeneralStatusFields
import com.clusternav.core.protocol.GeneralStatusProfile
import com.clusternav.core.protocol.PhonePackets
import com.clusternav.core.protocol.TbtFields
import com.clusternav.core.protocol.TbtFrame
import kotlinx.serialization.Serializable

object ManualChecklistCatalog {
    const val CONTROL_CHANNEL = "0A10676E-6972-6565-6E69-676E4543544F"

    @Serializable
    enum class Outcome(val label: String) {
        UNTESTED("Not tried"),
        AS_MANUAL("As manual"),
        DIFFERENT("Different"),
        NOTHING("Nothing")
    }

    @Serializable
    data class Result(val outcome: Outcome = Outcome.UNTESTED, val note: String = "")

    data class Preset(
        val name: String,
        val target: String,
        val bytes: ByteArray,
        val endsStatusTest: Boolean = false
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Preset) return false
            return name == other.name && target == other.target &&
                bytes.contentEquals(other.bytes) && endsStatusTest == other.endsStatusTest
        }

        override fun hashCode(): Int =
            31 * (31 * (31 * name.hashCode() + target.hashCode()) + bytes.contentHashCode()) + endsStatusTest.hashCode()
    }

    data class Check(
        val id: String,
        val title: String,
        val expected: String,
        val howTo: String? = null,
        val presets: List<Preset> = emptyList()
    )

    data class Section(
        val title: String,
        val footer: String,
        val checks: List<Check>
    )

    fun sections(statusProfile: GeneralStatusProfile): List<Section> = listOf(
        releaseGate(),
        navigation(),
        rerouting(),
        calls(statusProfile),
        phoneStatus(statusProfile),
        alerts(),
        arrows(),
        crashSafety(),
        androidAutoSafety(),
        watchSafety()
    )

    fun releaseGateSummary(sections: List<Section>, results: Map<String, Result>): Pair<Int, Int> {
        val gate = sections.flatMap { it.checks }.filter { it.id.startsWith("gate.") }
        val passed = gate.count { (results[it.id]?.outcome ?: Outcome.UNTESTED) == Outcome.AS_MANUAL }
        return passed to gate.size
    }

    fun formatReport(
        sections: List<Section>,
        results: Map<String, Result>,
        appVersion: String,
        statusProfile: GeneralStatusProfile?,
        consoleLog: String
    ): String {
        val allChecks = sections.flatMap { it.checks }
        val tried = allChecks.count { (results[it.id]?.outcome ?: Outcome.UNTESTED) != Outcome.UNTESTED }
        val (gatePassed, gateTotal) = releaseGateSummary(sections, results)
        val lines = ArrayList<String>()
        lines.add("ClusterNav - manual checklist")
        lines.add("App $appVersion, status packet ${statusProfile?.name?.lowercase() ?: "off"}, $tried/${allChecks.size} tried")
        lines.add("Release gate: $gatePassed/$gateTotal as expected")
        lines.add("")
        for (section in sections) {
            lines.add("## ${section.title}")
            for (check in section.checks) {
                val r = results[check.id] ?: Result()
                val note = r.note.trim()
                lines.add("[${r.outcome.label}] ${check.id} ${check.title}" + if (note.isEmpty()) "" else " - $note")
            }
            lines.add("")
        }
        lines.add("## Console log")
        lines.add(consoleLog)
        return lines.joinToString("\n")
    }

    fun consolePresets(statusProfile: GeneralStatusProfile, epochSeconds: Long): List<Preset> {
        val base = TbtFrame.encode(
            TbtFields(TbtFields.FrameType.NAVIGATION, ClusterIcon.STRAIGHT, true, 300, 4_200, 9, 30)
        )
        fun gps(v: Int): ByteArray = base.copyOf().also {
            it[12] = ((it[12].toInt() and 0x0C.inv()) or (v shl 2)).toByte()
            it[47] = TbtFrame.checksum(it)
        }
        fun type(v: Int): ByteArray = base.copyOf().also {
            it[0] = ((it[0].toInt() and 0x03.inv()) or v).toByte()
            it[47] = TbtFrame.checksum(it)
        }
        val withText = TbtFrame.encode(
            TbtFields(TbtFields.FrameType.NAVIGATION, ClusterIcon.STRAIGHT, true, 300, 4_200, 9, 30, text = "TEST TEXT")
        )
        return listOf(
            Preset("Turn frame, GPS active (1)", ClusterGATT.NAVIGATION, gps(1)),
            Preset("Turn frame, GPS off (0) - NO GPS?", ClusterGATT.NAVIGATION, gps(0)),
            Preset("Turn frame, GPS searching (2)", ClusterGATT.NAVIGATION, gps(2)),
            Preset("Turn frame, type 2 - REROUTING?", ClusterGATT.NAVIGATION, type(2)),
            Preset("Turn frame, type 3", ClusterGATT.NAVIGATION, type(3)),
            Preset("Turn frame with text", ClusterGATT.NAVIGATION, withText),
            Preset("Missed call from TEST", PhonePackets.MISSED_CALL_CHARACTERISTIC, PhonePackets.missedCall("TEST", "9999999999", epochSeconds)),
            Preset("SMS alert from TEST", PhonePackets.ALERT_CHARACTERISTIC, PhonePackets.alert(PhonePackets.AlertKind.SMS, "TEST", epochSeconds)),
            Preset("WhatsApp alert from TEST", PhonePackets.ALERT_CHARACTERISTIC, PhonePackets.alert(PhonePackets.AlertKind.WHATS_APP, "TEST", epochSeconds)),
            Preset("Incoming call TEST (${statusProfile.name.lowercase()})", ClusterGATT.GENERAL_STATUS, GeneralStatusEncoder.encode(statusProfile, GeneralStatusFields(heartbeat = 1, callState = com.clusternav.core.protocol.ClusterCallState.INCOMING, callerName = "TEST"))),
            Preset("Call ended (${statusProfile.name.lowercase()})", ClusterGATT.GENERAL_STATUS, GeneralStatusEncoder.encode(statusProfile, GeneralStatusFields(heartbeat = 2, callState = com.clusternav.core.protocol.ClusterCallState.ENDED)), endsStatusTest = true)
        )
    }

    private fun frame(icon: Int, step: Int = 300, total: Int = 4_200, exit: Int = 0, gps: Int? = null): ByteArray {
        val safeIcon = if (ClusterIcon.isKnown(icon)) icon else ClusterIcon.STRAIGHT
        val b = TbtFrame.encode(
            TbtFields(TbtFields.FrameType.NAVIGATION, safeIcon, true, step, total, 9, 30, exit)
        )
        b[1] = icon.toByte()
        if (gps != null) b[12] = ((b[12].toInt() and 0x0C.inv()) or (gps shl 2)).toByte()
        b[47] = TbtFrame.checksum(b)
        return b
    }

    private fun releaseGate(): Section {
        fun pair(id: String, title: String, how: String, link: String): List<Check> = listOf(
            Check("gate.$id.link", "$title: what the app reports", link, "$how Check the Dashboard line under the turn card."),
            Check("gate.$id.display", "$title: what the dashboard shows", "The arrow and distance disappear within 10 s.", "$how Watch the bike's display.")
        )
        return Section(
            title = "Release gate (real N250, parked)",
            footer = "Run with a live route, ignition on, engine off. Every row must be As manual before relying on a build on the road.",
            checks = pair("staleGPS", "GPS goes stale", "Start a ride, then cover the phone indoors until Ride health flags stale GPS.", "Dashboard clear requested - guidance is stale.") +
                pair("bluetoothDrop", "Bluetooth drops", "Turn phone Bluetooth off for 30 s, then back on.", "Bike not connected while off; guidance resumes on reconnect.") +
                pair("phoneLock", "Phone locks", "Lock the phone for 2 minutes with a route running.", "After unlocking: guidance still current, no stale clear.") +
                pair("rideEnd", "Ride ends", "Tap End ride while a turn is showing.", "Dashboard clear requested and acknowledged.")
        )
    }

    private fun navigation(): Section = Section(
        title = "Navigation",
        footer = "Basic turn-by-turn frames and units.",
        checks = listOf(
            Check("nav.start", "Start frame", "Shows navigation start arrow.", presets = listOf(Preset("Send start", ClusterGATT.NAVIGATION, TbtFrame.start()))),
            Check("nav.left", "Turn left 300 m", "Shows left arrow and 300 m.", presets = listOf(Preset("Left 300 m", ClusterGATT.NAVIGATION, frame(ClusterIcon.TURN_LEFT, 300)))),
            Check("nav.right", "Turn right 300 m", "Shows right arrow and 300 m.", presets = listOf(Preset("Right 300 m", ClusterGATT.NAVIGATION, frame(ClusterIcon.TURN_RIGHT, 300)))),
            Check("nav.blink", "Close turn blink (<100 m)", "Arrow blinks below 100 m.", presets = listOf(Preset("Left 60 m blink", ClusterGATT.NAVIGATION, frame(ClusterIcon.TURN_LEFT + 32, 60)))),
            Check("nav.km", "Kilometre unit", "Shows 1.50 km.", presets = listOf(Preset("Straight 1.5 km", ClusterGATT.NAVIGATION, frame(ClusterIcon.STRAIGHT, 1_500)))),
            Check("nav.arrived", "Destination reached", "Shows destination flag.", presets = listOf(Preset("Arrived", ClusterGATT.NAVIGATION, frame(ClusterIcon.DESTINATION_REACHED, 0, 0)))),
            Check("nav.stop", "Stop frame clears", "Dashboard clears arrow and distance.", presets = listOf(Preset("Stop frame", ClusterGATT.NAVIGATION, TbtFrame.stop())))
        )
    )

    private fun rerouting(): Section = Section(
        title = "Rerouting & GPS",
        footer = "Observes cluster behaviour on GPS loss and wrong-way/rerouting icon 66.",
        checks = listOf(
            Check("gps.off", "GPS flag 0", "Shows NO GPS.", presets = listOf(Preset("GPS 0", ClusterGATT.NAVIGATION, frame(ClusterIcon.STRAIGHT, gps = 0)))),
            Check("gps.search", "GPS flag 2", "Shows arrow only or searching.", presets = listOf(Preset("GPS 2", ClusterGATT.NAVIGATION, frame(ClusterIcon.STRAIGHT, gps = 2)))),
            Check("route.reroute", "Rerouting icon 66", "Shows REROUTING indicator.", presets = listOf(Preset("Icon 66", ClusterGATT.NAVIGATION, frame(ClusterIcon.WRONG_WAY, 0, 0))))
        )
    )

    private fun calls(profile: GeneralStatusProfile): Section = Section(
        title = "Calls",
        footer = "Bench presets only. Navigation never sends calls.",
        checks = listOf(
            Check("call.in", "Incoming call", "Shows incoming call screen.", presets = listOf(Preset("Incoming TEST", ClusterGATT.GENERAL_STATUS, GeneralStatusEncoder.encode(profile, GeneralStatusFields(heartbeat = 1, callState = com.clusternav.core.protocol.ClusterCallState.INCOMING, callerName = "TEST"))))),
            Check("call.end", "Call ended", "Clears call screen.", presets = listOf(Preset("Ended", ClusterGATT.GENERAL_STATUS, GeneralStatusEncoder.encode(profile, GeneralStatusFields(heartbeat = 2, callState = com.clusternav.core.protocol.ClusterCallState.ENDED)), endsStatusTest = true)))
        )
    )

    private fun phoneStatus(profile: GeneralStatusProfile): Section = Section(
        title = "Phone status",
        footer = "Checks battery and signal bar rendering.",
        checks = listOf(
            Check("status.batt0", "Battery 0 bars", "Empty phone battery icon.", presets = listOf(Preset("Batt 0", ClusterGATT.GENERAL_STATUS, GeneralStatusEncoder.encode(profile, GeneralStatusFields(batteryBars = 0, heartbeat = 1))))),
            Check("status.batt4", "Battery 4 bars", "Full phone battery icon.", presets = listOf(Preset("Batt 4", ClusterGATT.GENERAL_STATUS, GeneralStatusEncoder.encode(profile, GeneralStatusFields(batteryBars = 4, heartbeat = 2))))),
            Check("status.sig4", "Signal 4 bars", "Full network icon.", presets = listOf(Preset("Sig 4", ClusterGATT.GENERAL_STATUS, GeneralStatusEncoder.encode(profile, GeneralStatusFields(signal = 4, heartbeat = 3)))))
        )
    )

    private fun alerts(): Section = Section(
        title = "Alerts (bench)",
        footer = "Channels 0310 and 0410 are optional and not sent during navigation.",
        checks = listOf(
            Check("alert.missed", "Missed call (0310)", "Shows missed call indicator if supported."),
            Check("alert.sms", "SMS alert (0410)", "Shows message indicator if supported."),
            Check("alert.wa", "WhatsApp alert (0410)", "Shows WhatsApp indicator if supported.")
        )
    )

    private fun arrows(): Section = Section(
        title = "Arrows & roundabouts",
        footer = "Confirms glyphs 67-90 and roundabout angle nibbles.",
        checks = listOf(
            Check("arrow.slight", "Slight left / right", "Shows gentle turn arrows.", presets = listOf(Preset("Slight left", ClusterGATT.NAVIGATION, frame(ClusterIcon.SLIGHT_LEFT)), Preset("Slight right", ClusterGATT.NAVIGATION, frame(ClusterIcon.SLIGHT_RIGHT)))),
            Check("arrow.sharp", "Sharp left / right", "Shows sharp turn arrows.", presets = listOf(Preset("Sharp left", ClusterGATT.NAVIGATION, frame(ClusterIcon.SHARP_LEFT)), Preset("Sharp right", ClusterGATT.NAVIGATION, frame(ClusterIcon.SHARP_RIGHT)))),
            Check("arrow.uturn", "U-turn left / right", "Shows U-turn glyphs.", presets = listOf(Preset("U-turn L", ClusterGATT.NAVIGATION, frame(ClusterIcon.U_TURN_LEFT)), Preset("U-turn R", ClusterGATT.NAVIGATION, frame(ClusterIcon.U_TURN_RIGHT)))),
            Check("arrow.rb_cw", "Roundabout CW (85) exit 4", "Arrow points straight over top.", presets = listOf(Preset("RB 85 e4", ClusterGATT.NAVIGATION, frame(ClusterIcon.ROUNDABOUT_LEFT, exit = 4)))),
            Check("arrow.rb_ccw", "Roundabout CCW (78) exit 3", "Arrow points straight over top.", presets = listOf(Preset("RB 78 e3", ClusterGATT.NAVIGATION, frame(ClusterIcon.ROUNDABOUT_RIGHT, exit = 3))))
        )
    )

    private fun crashSafety(): Section = Section(
        title = "Crash detection & emergency safety",
        footer = "Thresholds are estimates and never tried on a ride. Nothing is sent or called automatically.",
        checks = listOf(
            Check("crash.rehearsal", "Local rehearsal", "Alarm sounds, countdown ticks, tapping I'm OK stops it, and nothing is sent to group or contacts."),
            Check("crash.medical", "Lock Screen medical line", "Appears only when opted in and only on a real incident (never rehearsal)."),
            Check("crash.manual_help", "Manual emergency actions", "Call confirms before opening the dialer; Message opens SMS composer; Group help sends only when tapped.")
        )
    )

    private fun androidAutoSafety(): Section = Section(
        title = "Android Auto (vehicle / Desktop Head Unit)",
        footer = "Not tried on the road or on a vehicle. Disconnect must never stop the phone ride.",
        checks = listOf(
            Check("auto.preview", "Route preview & start", "Destinations show Shortcuts, Favourites, Recent, and Saved routes; selecting starts preview and Start navigates."),
            Check("auto.disconnect", "Disconnect preserves phone ride", "Unplugging or closing Android Auto leaves the phone ride running."),
            Check("auto.crash", "Real crash alert only", "Real incident shows I'm OK / Hide alert; rehearsal never appears on Android Auto."),
            Check("auto.sos", "Group SOS survives ride end", "Active Group SOS alert remains at the front after ending guidance.")
        )
    )

    private fun watchSafety(): Section = Section(
        title = "Wear OS companion (optional build)",
        footer = "Only present in -PwatchCompanion=true builds. Default :app build has zero Play Services. Not tried on a watch or on the road.",
        checks = listOf(
            Check("watch.haptics", "Turn and hazard haptics", "Turn cues pulse only when watch navigation is active; arrival step sends manoeuvre cue."),
            Check("watch.crash", "Double-pulse crash alert", "Two failure pulses at 0 s and 1 s; stops pulse 2 if acknowledged or stopped."),
            Check("watch.okay", "I'm OK acknowledgement", "Only fresh, reachable real incidents can be acknowledged from the watch.")
        )
    )
}
