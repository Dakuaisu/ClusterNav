/// TVS Apache RTR 160 2V (2025): the Ntorq's packets, scrambled and with a checksum. From a recorded
/// session of the maker's app; see docs/protocol/provenance.md.
struct ApacheDriver: ClusterDriver {
    var profile: ClusterProfile { .tvs }
    var keepaliveInterval: Duration { .seconds(2) }
    var repeatInterval: Duration { .milliseconds(1_500) }

    static func seal(_ packet: [UInt8], checksum: Bool = true) -> [UInt8] {
        var b = packet
        if checksum { b[18] = 255 - b[0...17].reduce(UInt8(0)) { $0 &+ $1 } }
        for i in 2...18 { b[i] ^= 0xEB }
        return b
    }

    static func control(step: Int, minutes: Int, remaining: Int, arrow: UInt8, arrived: Bool = false) -> [UInt8] {
        var b = NtorqDriver.control(step: step, minutes: minutes, remaining: remaining, arrow: arrow, rows: 1, active: true)
        b[11] = arrived ? 0 : 0xFF
        b[14] = step >= 1_000 ? 5 : step < 65 && [0, 1, 2].contains(arrow) ? 3 : step < 65 && [3, 4, 5].contains(arrow) ? 4 : 1
        return b
    }

    func display(_ g: ClusterGuidance) -> ClusterDisplay? {
        switch g.phase {
        case .rerouting: return nil
        case .arrived: return shown(8, "ARRIVED", g)
        case .turn:
            guard let arrow = NtorqDriver.arrow(g.maneuver) else { return nil }
            return shown(arrow.code, arrow.words, g)
        }
    }

    private func shown(_ arrow: UInt8, _ words: String, _ g: ClusterGuidance) -> ClusterDisplay {
        let left = g.phase == .arrived ? (step: 0, minutes: 0, metres: 0)
            : (step: g.stepMetres, minutes: g.remainingMinutes, metres: g.remainingMetres)
        return ClusterDisplay(name: words, words: [Self.seal(NtorqDriver.text(words, id: 0x4F))],
                              packets: [Self.seal(Self.control(step: left.step, minutes: left.minutes, remaining: left.metres,
                                                               arrow: arrow, arrived: g.phase == .arrived))])
    }

    var clear: [[UInt8]] { [Self.seal([0x5A, 0x4E] + [UInt8](repeating: 0, count: 17) + [0xFF])] }

    func greeting(firstTime: Bool, clock: ClusterClock) -> [[UInt8]] { [keepalive(clock: clock, batteryBars: 4)] }

    func keepalive(clock: ClusterClock, batteryBars: Int) -> [UInt8] {
        var b = NtorqDriver().keepalive(clock: clock, batteryBars: batteryBars)
        b[3] = 0x78 // its overspeed warning, as the maker's app leaves it: 120 km/h
        b[5] = 0
        b[11] = 4
        return Self.seal(b, checksum: false)
    }

    func refusal(_ bytes: [UInt8]) -> String? { NtorqDriver().refusal(bytes) }
}
