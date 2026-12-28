import Testing
@testable import RideCore

/// Packets that Nightbeam's author sent to a Pulsar N160 by hand, and that its dashboard showed on 27 December 2026
/// (https://github.com/realpervez/Nightbeam, commit 7240d81).
@Suite("Pulsar N160")
struct PulsarN160Tests {
    @Test func thePhoneStatusIsWhatItsDashboardTook() {
        let packet = GeneralStatusEncoder.encode(.legacy55, GeneralStatusFields(batteryBars: 1, signal: 4, heartbeat: 1))
        #expect(packet == [0xC5, 0x08, 0x04, 0x00, 0x01] + [UInt8](repeating: 0, count: 48) + [0x01, 0x00])
    }

    @Test func aRightTurnIsWhatItsDashboardTook() throws {
        let frame = try TbtFrame.encode(TbtFields(frameType: .navigation, icon: 74, isAM: false, stepMetres: 200, totalMetres: 1_500,
                                                  etaHour: 3, etaMinute: 0))
        #expect(frame == [0x91, 0x4A, 0, 0, 0xC8, 0, 0, 0x03, 0x32, 0, 0x01, 0, 0x04] + [UInt8](repeating: 0, count: 34) + [0xDD])
    }
}
