import AVFoundation
import AudioToolbox
import Foundation
import RideCore
import UIKit

@MainActor
final class SystemCrashAlarm: CrashAlarmClient {
    private var sound: SystemSoundID = 0
    private var file: URL?
    private let speech = AVSpeechSynthesizer()
    private let feedback = UINotificationFeedbackGenerator()

    init() { speech.usesApplicationAudioSession = false }

    func start() {
        guard sound == 0 else { return }
        let url = FileManager.default.temporaryDirectory.appendingPathComponent("crash-alert-\(UUID().uuidString).wav")
        do {
            try CrashAlarmTone.wav().write(to: url, options: .atomic)
            var id: SystemSoundID = 0
            guard AudioServicesCreateSystemSoundID(url as CFURL, &id) == kAudioServicesNoError else {
                try? FileManager.default.removeItem(at: url)
                return
            }
            file = url
            sound = id
        } catch { return }
        pulse()
    }

    func pulse() {
        feedback.notificationOccurred(.warning)
        if sound != 0 { AudioServicesPlayAlertSound(sound) }
    }

    func announce(_ line: SpokenLine) {
        guard !speech.isSpeaking else { return }
        let language = SpeechLanguage(code: Locale.preferredLanguages.first)
        let utterance = AVSpeechUtterance(string: line.text(in: language))
        utterance.voice = AVSpeechSynthesisVoice(language: language == .spanish ? "es-ES" : "en-GB")
        speech.speak(utterance)
    }

    func stop() {
        speech.stopSpeaking(at: .immediate)
        if sound != 0 { AudioServicesDisposeSystemSoundID(sound); sound = 0 }
        if let file { try? FileManager.default.removeItem(at: file); self.file = nil }
    }
}
