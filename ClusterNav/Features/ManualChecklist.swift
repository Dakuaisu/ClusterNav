import Foundation
import Observation
import RideCore

/// Every phone-link feature the N250 owner's manual describes, each with the bytes
/// that should trigger it (or what to do in real life), and what the rider saw.
/// The report goes back to development to fill the gaps in the protocol.
@MainActor
@Observable
final class ManualChecklist {
    enum Outcome: String, Codable, CaseIterable {
        case untested, asManual, different, nothing

        var label: String {
            switch self {
            case .untested: "Not tried"
            case .asManual: "As manual"
            case .different: "Different"
            case .nothing: "Nothing"
            }
        }
    }

    struct Result: Codable, Equatable {
        var outcome: Outcome = .untested
        var note = ""
    }

    struct Check: Identifiable {
        let id: String
        let title: String
        /// What the manual says should appear, or what this probe is for.
        let expected: String
        /// Real-world steps when no bytes can trigger it.
        var howTo: String?
        var steps: [BluetoothConsole.Preset] = []
    }

    struct Section: Identifiable {
        var id: String { title }
        let title: String
        let footer: String
        let checks: [Check]
    }

    private(set) var results: [String: Result]
    private let defaults: UserDefaults
    private static let key = "manualChecklistResults"

    init(defaults: UserDefaults) {
        self.defaults = defaults
        results = defaults.data(forKey: Self.key)
            .flatMap { try? JSONDecoder().decode([String: Result].self, from: $0) } ?? [:]
    }

    func result(_ id: String) -> Result { results[id] ?? Result() }

    func set(_ id: String, outcome: Outcome) {
        results[id, default: Result()].outcome = outcome
        persist()
    }

    func set(_ id: String, note: String) {
        results[id, default: Result()].note = note
        persist()
    }

    func reset() {
        results = [:]
        persist()
    }

    private func persist() {
        defaults.store(results, forKey: Self.key)
    }

    func tested(in sections: [Section]) -> Int {
        sections.flatMap(\.checks).filter { result($0.id).outcome != .untested }.count
    }

    func report(_ sections: [Section], appVersion: String, statusProfile: GeneralStatusProfile?,
                consoleLog: String) -> String {
        var lines = ["ClusterNav - manual checklist",
                     "App \(appVersion), status packet \(statusProfile?.rawValue ?? "off"), "
                         + "\(tested(in: sections))/\(sections.flatMap(\.checks).count) tried",
                     "Release gate: \(releaseGate(in: sections).passed)/\(releaseGate(in: sections).total) as expected", ""]
        for section in sections {
            lines.append("## \(section.title)")
            for check in section.checks {
                let r = result(check.id)
                let note = r.note.trimmingCharacters(in: .whitespacesAndNewlines)
                lines.append("[\(r.outcome.label)] \(check.id) \(check.title)" + (note.isEmpty ? "" : " - \(note)"))
            }
            lines.append("")
        }
        lines.append("## Console log")
        lines.append(consoleLog)
        return lines.joined(separator: "\n")
    }

    // MARK: Catalogue

    static func sections(statusProfile: GeneralStatusProfile) -> [Section] {
        var sections = [releaseGate(), carPlaySafety(), crashSafety()]
        #if N250_WATCH
        sections.append(watchSafety())
        #endif
        return sections + [navigation(), rerouting(), calls(statusProfile), phoneStatus(statusProfile), alerts(), arrows()]
    }

    private static func carPlaySafety() -> Section {
        Section(title: "CarPlay (not verified)",
                footer: "Never run on a CarPlay screen. Future owner-authorised checks require Apple's entitlement and a real screen.",
                checks: [
                    Check(id: "carplay.lockedFollow", title: "Map following with phone screen off",
                          expected: "Record whether the CarPlay map keeps following with the phone screen off; this is unverified.",
                          howTo: "In a later owner-authorised, controlled vehicle test, have a passenger observe; do not interact while moving."),
                    Check(id: "carplay.lockedLaunch", title: "CarPlay launch with phone locked",
                          expected: "Record whether CarPlay can start the app and show guidance while the phone is locked.",
                          howTo: "In a future authorised parked test, unlock the phone once after restart, lock it, then launch from CarPlay."),
                    Check(id: "carplay.parkingExplanation", title: "Locked parked-bike lookup",
                          expected: "Record whether a failed lookup explains the location permission; the explanation may be missing while CarPlay is active.",
                          howTo: "In a future authorised parked test, lock the phone before switching the ignition off and observe the automatic parked-bike result.")
                ])
    }

    private static func crashSafety() -> Section {
        Section(title: "Crash safety (not road-validated)",
                footer: "Never tried on a ride. Thresholds are estimates. Do not stage a crash; these checks do not validate detection.",
                checks: [
                    Check(id: "crash.rehearsal", title: "Rehearsal while parked",
                          expected: "A local countdown, warning and I'm OK action; no group message, call or text.",
                          howTo: "While parked, use Rehearse the alert in Ride settings and cancel it with I'm OK."),
                    Check(id: "crash.lockedMotion", title: "Motion while the phone is locked",
                          expected: "Record whether motion samples continue and whether the trace reports a gap; this is not yet known.",
                          howTo: "With owner approval, leave any group and enable detection and tracing while parked before an ordinary ride. Lock the phone before moving; inspect after stopping. Do not provoke impacts."),
                    Check(id: "crash.thresholds", title: "Crash thresholds",
                          expected: "Thresholds remain estimates and have not been validated on a ride.",
                          howTo: "Do not stage a crash or deliberately test thresholds. Leave Not tried until independent validation is available.")
                ])
    }

    static func watchSafety() -> Section {
        Section(title: "Apple Watch (not verified)",
                footer: "Never run on a watch. Do not stage a crash; these checks do not establish road safety.",
                checks: [
                    Check(id: "watch.install", title: "Watch installation",
                          expected: "Record whether free signing or a sideloading tool installs the companion; a fourth App ID may be needed.",
                          howTo: "Only in a later owner-authorised device test, record the signing or sideloading method and whether the companion installs."),
                    Check(id: "watch.session", title: "Watch location session",
                          expected: "Record permission, background location and whether Stop ends the session.",
                          howTo: "In a later authorised test while parked, start and stop the watch session and inspect its location status."),
                    Check(id: "watch.haptics", title: "Turn and alert taps",
                          expected: "Record which directional and alert taps are felt with an active watch session and the wrist up or down.",
                          howTo: "In a future developer-controlled, parked test, use synthetic cues during an active watch session and note wrist position; real-ride reliability remains unverified."),
                    Check(id: "watch.crashOkay", title: "Incident-specific I'm OK",
                          expected: "An old action must not dismiss a different incident or send a real group message.",
                          howTo: "Use isolated injected incidents and a fake transport with no real group or contacts; do not stage a crash.")
                ])
    }

    /// How many release-gate checks were observed as expected, of how many.
    func releaseGate(in sections: [Section]) -> (passed: Int, total: Int) {
        let gate = sections.flatMap(\.checks).filter { $0.id.hasPrefix("gate.") }
        return (gate.filter { result($0.id).outcome == .asManual }.count, gate.count)
    }

    /// Before a build is trusted on the road: what the bike's display really does when
    /// guidance must stop. Each condition is recorded twice, because an accepted
    /// Bluetooth write and a visibly cleared arrow are different results.
    private static func releaseGate() -> Section {
        func pair(_ id: String, _ title: String, how: String, link: String) -> [Check] {
            [Check(id: "gate.\(id).link", title: "\(title): what the app reports",
                   expected: link, howTo: how + " Read the Dashboard line under the turn card on the Ride tab."),
             Check(id: "gate.\(id).display", title: "\(title): what the dashboard shows",
                   expected: "The arrow and distance disappear from the bike's display within 10 s.",
                   howTo: how + " Watch the bike's display, not the phone, and note how many seconds it took.")]
        }
        return Section(title: "Release gate (real N250, parked)",
                       footer: "Run with a live route to a nearby destination, ignition on, engine off. Every row must be As manual before a build is used on the road; note anything else.",
                       checks: pair("staleGPS", "GPS goes stale",
                                    how: "Start a ride, then cover the phone or take it indoors until Ride health says the position is old.",
                                    link: "\"Dashboard clear requested - guidance is stale\" with a delivery status.")
                           + pair("bluetoothDrop", "Bluetooth drops",
                                  how: "During a ride, turn the phone's Bluetooth off for 30 s, then on again.",
                                  link: "\"bike not connected\" while off; guidance is sent again after reconnecting.")
                           + pair("phoneLock", "Phone locks",
                                  how: "During a ride, lock the phone for 2 minutes with the route still running.",
                                  link: "After unlocking: guidance still current, with no clear requested while locked.")
                           + pair("rideEnd", "Ride ends",
                                  how: "Tap End ride while a turn is showing.",
                                  link: "\"Dashboard clear requested - not navigating\" and \"bike acknowledged\"."))
    }

    private static let nav = ClusterGATT.navigation
    private static let status = ClusterGATT.generalStatus

    /// A navigation frame with the given icon and distances, ETA 9:30 AM unless set.
    static func frame(_ icon: UInt8, step: Int = 300, total: Int = 4_200, hour: Int = 9, minute: Int = 30,
                      pm: Bool = false, exit: Int = 0, edit: (inout [UInt8]) -> Void = { _ in }) -> [UInt8] {
        let known = ClusterIcon.isKnown(icon)
        var b = (try? TbtFrame.encode(TbtFields(frameType: .navigation, icon: known ? icon : ClusterIcon.straight,
                                                 isAM: !pm, stepMetres: step, totalMetres: total, etaHour: hour,
                                                 etaMinute: minute, roundaboutExit: exit))) ?? TbtFrame.stop()
        b[1] = icon
        edit(&b)
        b[47] = TbtFrame.checksum(b)
        return b
    }

    static func gps(_ value: UInt8) -> (inout [UInt8]) -> Void {
        { $0[12] = ($0[12] & ~0x0C) | (value << 2) }
    }

    private static func send(_ name: String, _ bytes: [UInt8], to target: String = nav,
                             ends: Bool = false) -> BluetoothConsole.Preset {
        BluetoothConsole.Preset(name: name, target: target, bytes: bytes, endsStatusTest: ends)
    }

    private static func navigation() -> Section {
        Section(title: "Navigation (manual item 20)", footer: "Each frame stays on the dashboard for 5 s.", checks: [
            Check(id: "nav.turn", title: "Turn ahead",
                  expected: "Turn arrow; top display TURN-300; bottom toggles ETA 9:30 and ETD 4.2 km.",
                  steps: [send("Turn right, 300 m", frame(ClusterIcon.turnRight))]),
            Check(id: "nav.straight", title: "Straight ahead",
                  expected: "Straight arrow; top display shows the distance without TURN (1.5 km).",
                  steps: [send("Straight, 1.5 km", frame(ClusterIcon.straight, step: 1_500))]),
            Check(id: "nav.uturn", title: "U-turn ahead",
                  expected: "U-turn arrow; top display UTURN-250.",
                  steps: [send("U-turn right, 250 m", frame(ClusterIcon.uTurnRight, step: 250)),
                          send("U-turn left, 250 m", frame(ClusterIcon.uTurnLeft, step: 250))]),
            Check(id: "nav.blink", title: "Turn close by (blinking)",
                  expected: "Arrow blinks when the turn is under 100 m.",
                  steps: [send("Turn left, 80 m, blinking", frame(ClusterIcon.turnLeft + ClusterIcon.blinkOffset, step: 80))]),
            Check(id: "nav.eta", title: "ETA / ETD toggle",
                  expected: "Bottom display alternates ETA (arrival time) and ETD (distance left). Note how often.",
                  steps: [send("ETA 6:45 PM, 12.7 km left", frame(ClusterIcon.turnRight, step: 2_350, total: 12_700,
                                                                  hour: 6, minute: 45, pm: true))]),
            Check(id: "nav.units", title: "Metres and kilometres",
                  expected: "Write exactly what each shows: 2.35 km step (may read 2.34), 800 m left.",
                  steps: [send("Step 2,350 m", frame(ClusterIcon.turnLeft, step: 2_350, total: 9_000)),
                          send("800 m left in total", frame(ClusterIcon.turnLeft, step: 200, total: 800))]),
            Check(id: "nav.destination", title: "Destination reached",
                  expected: "DESTINATION in the top display, REACHED in the bottom.",
                  steps: [send("Destination reached", frame(ClusterIcon.destinationReached, step: 0, total: 0))]),
            Check(id: "nav.nogps", title: "No GPS",
                  expected: "NO GPS. (Confirmed 13 Nov: GPS flag 0.)",
                  steps: [send("Turn right, GPS off", frame(ClusterIcon.turnRight, edit: gps(0)))]),
            Check(id: "nav.start", title: "Navigation start",
                  expected: "What the official app sends first: straight arrow, everything else 0.",
                  steps: [send("Start frame", TbtFrame.start())]),
            Check(id: "nav.stop", title: "Navigation off",
                  expected: "Arrows and navigation text disappear. Send a turn first, then the stop frame.",
                  steps: [send("Turn right, 300 m", frame(ClusterIcon.turnRight)),
                          send("Stop frame", TbtFrame.stop())]),
        ])
    }

    private static func rerouting() -> Section {
        Section(title: "REROUTING - find the signal", footer: "The manual lists REROUTING but the protocol notes don't say how to trigger it. Try each; note any that shows it.", checks: [
            Check(id: "reroute.wrongway", title: "Wrong-way icon (66)",
                  expected: "Strongest guess: Bajaj's app sends this when you leave the route.",
                  steps: [send("Icon 66", frame(ClusterIcon.wrongWay)),
                          send("Icon 66, blinking (98)", frame(ClusterIcon.wrongWay + ClusterIcon.blinkOffset, step: 80))]),
            Check(id: "reroute.gps3", title: "GPS status 3",
                  expected: "0 = NO GPS, 1 = normal, 2 = arrow only; 3 is the unused value.",
                  steps: [send("Turn right, GPS status 3", frame(ClusterIcon.turnRight, edit: gps(3)))]),
            Check(id: "reroute.gaps", title: "Unlisted icons 77, 83, 87",
                  expected: "Gaps in the known icon list.",
                  steps: [send("Icon 77", frame(77)), send("Icon 83", frame(83)), send("Icon 87", frame(87))]),
            Check(id: "reroute.empty", title: "Arrow with no distances",
                  expected: "Bajaj's app may send a blank frame while recalculating.",
                  steps: [send("Straight, 0 m, 0 m left", frame(ClusterIcon.straight, step: 0, total: 0, hour: 0, minute: 0))]),
        ])
    }

    private static func calls(_ profile: GeneralStatusProfile) -> Section {
        let ended = send("Call ended", GeneralStatusEncoder.encode(profile, GeneralStatusFields(heartbeat: 9, callState: .ended)),
                         to: status, ends: true)
        func call(_ state: ClusterCallState, _ name: String, heartbeat: UInt8) -> [UInt8] {
            GeneralStatusEncoder.encode(profile, GeneralStatusFields(heartbeat: heartbeat, callState: state, callerName: name))
        }
        return Section(title: "Calls (manual items 25, 28)", footer: "Sent as status packets; the app's own status packets pause until you send Call ended or leave this screen.", checks: [
            Check(id: "call.incomingPacket", title: "Incoming call (sent by ClusterNav)",
                  expected: "Call icon blinks; caller name TEST in the bottom display.",
                  steps: [send("Incoming call, TEST", call(.incoming, "TEST", heartbeat: 1), to: status), ended]),
            Check(id: "call.numberPacket", title: "Incoming call with a number",
                  expected: "The manual says name or mobile number is shown.",
                  steps: [send("Incoming call, 9876543210", call(.incoming, "9876543210", heartbeat: 2), to: status), ended]),
            Check(id: "call.activePacket", title: "Call answered (sent by ClusterNav)",
                  expected: "Call icon steady once the call is received.",
                  steps: [send("Call in progress, TEST", call(.active, "TEST", heartbeat: 3), to: status), ended]),
            Check(id: "call.outgoingPacket", title: "Outgoing call (not in the manual)",
                  expected: "Unknown: note anything shown.",
                  steps: [send("Outgoing call, TEST", call(.outgoing, "TEST", heartbeat: 4), to: status), ended]),
            Check(id: "call.real", title: "Real incoming call",
                  expected: "Call icon blinks, caller shows, and both stay until you answer or it stops ringing.",
                  howTo: "Keep ClusterNav open and connected. Ask someone to call you and let it ring for 15 s."),
            Check(id: "call.accept", title: "Accept with Mode",
                  expected: "Press Mode under 1 s while ringing: the call is answered and the icon goes steady.",
                  howTo: "During a real call, press Mode briefly."),
            Check(id: "call.reject", title: "Reject with Mode",
                  expected: "Hold Mode over 3 s while ringing: the call is rejected.",
                  howTo: "During a real call, hold Mode for 4 s."),
        ])
    }

    private static func phoneStatus(_ profile: GeneralStatusProfile) -> Section {
        func packet(battery: Int = 3, signal: Int = 4, heartbeat: UInt8) -> [UInt8] {
            GeneralStatusEncoder.encode(profile, GeneralStatusFields(batteryBars: battery, signal: signal, heartbeat: heartbeat))
        }
        return Section(title: "Phone status (manual items 26, 27)", footer: "Sent as status packets. Leave this screen to hand the status channel back to the app.", checks: [
            Check(id: "status.battery", title: "Phone battery level",
                  expected: "Battery bars follow the value. Note how many bars each shows.",
                  steps: (0...4).map { send("Battery \($0)", packet(battery: $0, heartbeat: UInt8(20 + $0)), to: status) }),
            Check(id: "status.signal", title: "Phone network range",
                  expected: "Signal bars follow the value. Note how many bars each shows.",
                  steps: [0, 2, 4, 7].map { send("Signal \($0)", packet(signal: $0, heartbeat: UInt8(30 + $0)), to: status) }),
        ])
    }

    private static func alerts() -> Section {
        Section(title: "Alerts and Bluetooth (manual items 16-18)", footer: "Earlier test: the bike acknowledged the sent alerts but showed nothing. The real-life checks tell us if the dashboard gets them from iOS instead.", checks: [
            Check(id: "alert.missedPacket", title: "Missed call (sent by ClusterNav)",
                  expected: "Missed call icon.",
                  steps: [send("Missed call from TEST", PhonePackets.missedCall(name: "TEST", number: "9999999999",
                                                                             epochSeconds: PhonePackets.epochSeconds(Date())),
                               to: PhonePackets.missedCallCharacteristic)]),
            Check(id: "alert.messagePacket", title: "Message (sent by ClusterNav)",
                  expected: "Message icon blinks 6 s, then stays on.",
                  steps: [send("SMS from TEST", PhonePackets.alert(.sms, sender: "TEST", epochSeconds: PhonePackets.epochSeconds(Date())),
                               to: PhonePackets.alertCharacteristic),
                          send("WhatsApp from TEST", PhonePackets.alert(.whatsApp, sender: "TEST",
                                                                        epochSeconds: PhonePackets.epochSeconds(Date())),
                               to: PhonePackets.alertCharacteristic)]),
            Check(id: "alert.realMissed", title: "Real missed call",
                  expected: "Missed call icon after the call stops ringing.",
                  howTo: "Ask someone to call you and let it ring out without answering."),
            Check(id: "alert.realSms", title: "Real SMS",
                  expected: "Message icon blinks 6 s, then stays on.",
                  howTo: "Ask someone to send you an SMS."),
            Check(id: "alert.realWhatsApp", title: "Real WhatsApp message",
                  expected: "Message icon blinks 6 s, then stays on (the manual says all messages).",
                  howTo: "Ask someone to send you a WhatsApp message."),
            Check(id: "alert.ignition", title: "Message icon after ignition off/on",
                  expected: "Message icon gone until a new message arrives.",
                  howTo: "After a message icon is showing, switch the ignition off and on."),
            Check(id: "bt.icon", title: "Bluetooth icon",
                  expected: "Blinks for 10 s after ignition on; steady while ClusterNav is connected.",
                  howTo: "Switch the ignition on with ClusterNav open, and watch the Bluetooth icon."),
        ])
    }

    private static func arrows() -> Section {
        let icons = ClusterIcon.solid.sorted()
        return Section(title: "Every arrow", footer: "Checks each icon number draws the arrow its name says.", checks: icons.map { icon in
            let roundabout = icon == ClusterIcon.roundaboutLeft || icon == ClusterIcon.roundaboutRight
            return Check(id: "icon.\(icon)", title: "\(icon) \(ClusterIcon.name(icon))",
                         expected: roundabout ? "Roundabout, exit value 4." : ClusterIcon.name(icon),
                         steps: [send("Send \(icon)", frame(icon, exit: roundabout ? 4 : 0))])
        })
    }
}
