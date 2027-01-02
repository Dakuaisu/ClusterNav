import AVFoundation
import Foundation
import Testing
@testable import ClusterNav

struct CrashAlarmToneTests {
    @MainActor @Test func alarmRetriesUnavailableAudioButCannotRestartAfterStop() {
        let audio = FakeAudio()
        audio.activationSucceeds = false
        let alarm = SystemCrashAlarm(audio: audio)
        alarm.start()
        alarm.pulse()
        #expect(audio.log == ["activate-failed", "activate-failed"])
        alarm.stop()
        let stopped = audio.log
        alarm.pulse()
        alarm.stop()
        #expect(audio.log == stopped)
        #expect(SystemAudioSessionClient.category == .playback)
    }

    @Test func alarmIsAShortPlayablePCMBufferWithoutStartingPlayback() throws {
        let data = CrashAlarmTone.wav()
        #expect(String(decoding: data.prefix(4), as: UTF8.self) == "RIFF")
        #expect(String(decoding: data[8..<12], as: UTF8.self) == "WAVE")
        let player = try AVAudioPlayer(data: data)
        #expect(player.duration > 0.1 && player.duration < 0.5 && !player.isPlaying)
    }
}
