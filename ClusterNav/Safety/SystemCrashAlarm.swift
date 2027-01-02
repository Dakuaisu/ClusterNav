import AVFoundation
import Foundation
import RideCore
import UIKit

@MainActor
final class SystemCrashAlarm: CrashAlarmClient {
    private let audio: any AudioSessionClient
    private var player: AVAudioPlayer?
    private var running = false
    private var activated = false
    private let speech = AVSpeechSynthesizer()
    private let feedback = UINotificationFeedbackGenerator()

    init(audio: any AudioSessionClient = SystemAudioSessionClient()) {
        self.audio = audio
        speech.usesApplicationAudioSession = true
    }

    func start() {
        guard !running else { return }
        running = true
        feedback.prepare()
        pulse()
    }

    func pulse() {
        guard running else { return }
        feedback.notificationOccurred(.warning)
        if !activated { activated = audio.activate() }
        guard activated else { return }
        if player == nil { player = try? AVAudioPlayer(data: CrashAlarmTone.wav()) }
        player?.currentTime = 0
        if player?.play() != true { player = nil; activated = false }
    }

    func announce(_ line: SpokenLine) {
        guard running, activated, !speech.isSpeaking else { return }
        let language = SpeechLanguage(code: Locale.preferredLanguages.first)
        let utterance = AVSpeechUtterance(string: line.text(in: language))
        utterance.preUtteranceDelay = player?.duration ?? 0
        utterance.voice = AVSpeechSynthesisVoice(language: language == .spanish ? "es-ES" : "en-GB")
        speech.speak(utterance)
    }

    func stop() {
        guard running else { return }
        running = false
        player?.stop()
        player = nil
        speech.stopSpeaking(at: .immediate)
        audio.deactivate()
        activated = false
    }
}
