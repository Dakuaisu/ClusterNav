import AVFoundation
import Foundation
import Testing
@testable import ClusterNav

struct CrashAlarmToneTests {
    @Test func alarmIsAShortPlayablePCMBufferWithoutStartingPlayback() throws {
        let data = CrashAlarmTone.wav()
        #expect(String(decoding: data.prefix(4), as: UTF8.self) == "RIFF")
        #expect(String(decoding: data[8..<12], as: UTF8.self) == "WAVE")
        let player = try AVAudioPlayer(data: data)
        #expect(player.duration > 0.1 && player.duration < 0.5 && !player.isPlaying)
    }
}
