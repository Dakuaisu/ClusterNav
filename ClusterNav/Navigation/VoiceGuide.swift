import AVFoundation
import ObjectiveC
import Observation
import RideCore

enum HeadsetWake: String, CaseIterable {
    case off, silent, chime
}

/// Speaks text; reports when an utterance with a given tag finished or was cancelled.
@MainActor
protocol SpeechClient: AnyObject {
    var onFinish: ((Int) -> Void)? { get set }
    /// Nil for the best one installed.
    var voiceIdentifier: String? { get set }
    /// What the voice in use speaks.
    var language: SpeechLanguage { get }
    /// A sleeping headset may need a quiet signal before the first word.
    func speak(_ text: String, tag: Int, wake: HeadsetWake, lead: Duration)
    func stop()
    /// After the audio system was restarted: nothing made before that makes a sound any more.
    func rebuild()
}

extension SpeechClient {
    func speak(_ text: String, tag: Int) { speak(text, tag: tag, wake: .off, lead: .zero) }
}

enum AudioRouteChange: Equatable {
    /// The output in use went away (headset unplugged or disconnected).
    case outputLost
    /// A new output appeared.
    case outputAdded
    case other
}

/// The system audio session, behind a seam so interruption and route handling is testable.
@MainActor
protocol AudioSessionClient: AnyObject {
    var onInterruption: ((Bool) -> Void)? { get set }
    var onRouteChange: ((AudioRouteChange) -> Void)? { get set }
    /// The audio system was restarted.
    var onReset: (() -> Void)? { get set }
    var outputName: String { get }
    var isExternalOutput: Bool { get }
    var isHandsFreeOutput: Bool { get }
    /// Configures for spoken prompts and activates; false when the system refused.
    func activate() -> Bool
    func deactivate()
}

extension AudioSessionClient {
    var isHandsFreeOutput: Bool { false }
}

/// Spoken directions through whatever output the system chose (helmet, earphones,
/// or the phone speaker when allowed). Holds at most the prompt being spoken and one
/// pending prompt; anything for another route or after a hold is dropped, never
/// replayed. Interruptions and a lost headset each hold speech independently.
/// Phone calls do not: directions keep speaking while a call rings or is connected,
/// and the audio interruption a call causes is not treated as a hold. iOS doesn't always
/// say that an interruption is over, so after a while speech is simply tried again.
///
/// A turn prompt starts only while it is still true: same route and maneuver, and
/// guidance eligible (a current GPS position). Once started it is allowed to finish
/// while the fix it was planned from ages and newer fixes keep coming. It is cut only
/// when it becomes wrong or is overtaken: GPS lost (eligibility gone), the route
/// replaced, a hold, the ride ending, or a prompt for the next maneuver being ready.
@MainActor
@Observable
final class VoiceGuide {
    enum Hold: Hashable {
        case interruption, speakerFallback, crashAlarm
    }

    /// Nothing less important takes the place of one that waits.
    enum Importance: Int { case routine, essential, urgent }

    private(set) var holds: Set<Hold> = []
    private(set) var outputName: String
    /// Earphones or a helmet, not the phone itself.
    private(set) var isExternalOutput: Bool
    private(set) var isHandsFreeOutput: Bool
    var outputDescription: String { outputName + (isHandsFreeOutput ? " (call mode)" : "") }
    private(set) var activationFailed = false
    /// Nil for the best one installed.
    var voiceIdentifier: String? {
        didSet { speech.voiceIdentifier = voiceIdentifier }
    }
    var style: VoiceStyle {
        didSet { planner.style = style }
    }
    var language: SpeechLanguage { speech.language }

    /// Speech was paused, or may go on again.
    @ObservationIgnored var onHoldChange: (() -> Void)?
    @ObservationIgnored private var reportedReason: String?
    static let interruptionLimit: Duration = .seconds(20)
    @ObservationIgnored private var interruptedAt: ContinuousClock.Instant?

    /// Helmet headsets sleep between directions and swallow the first words.
    @ObservationIgnored var wake: HeadsetWake = .chime
    @ObservationIgnored var wakeLead: Duration = .milliseconds(600)
    static let headsetSleepsAfter: Duration = .seconds(3)
    @ObservationIgnored private var lastSound: ContinuousClock.Instant?
    @ObservationIgnored private let now: () -> ContinuousClock.Instant
    @ObservationIgnored private let speech: SpeechClient
    @ObservationIgnored private let audio: AudioSessionClient
    @ObservationIgnored private let timers: RideTimers
    @ObservationIgnored private var watchdog: TimerToken?
    @ObservationIgnored private var planner: VoicePromptPlanner
    @ObservationIgnored private var enabled = true
    @ObservationIgnored private var current: (tag: Int, prompt: VoicePrompt)?
    @ObservationIgnored private var pending: VoicePrompt?
    /// A turn that was due but never finished being heard: audio couldn't start, or a
    /// hold cut it. Its maneuver is spoken again, with the current distance, as soon as
    /// audio is back and it is still the next maneuver.
    @ObservationIgnored private var lost: VoicePrompt?
    private struct Announcement {
        let line: SpokenLine
        /// Wrong once the rider is on another route.
        let isAboutRoute: Bool
        let importance: Importance
        let validUntil: ContinuousClock.Instant?
        let whileRelevant: (() -> Bool)?
        let didStart: (() -> Void)?
    }
    /// News being spoken, which any direction cuts, and news waiting for directions to finish.
    @ObservationIgnored private var announcing: Announcement?
    @ObservationIgnored private var announcement: Announcement?
    @ObservationIgnored private var latest: NavigationSnapshot?
    @ObservationIgnored private var nextTag = 0
    @ObservationIgnored private var sampleTag: Int?
    @ObservationIgnored private var eligible = false
    @ObservationIgnored private var callActive = false

    init(speech: SpeechClient, audio: AudioSessionClient, style: VoiceStyle = .detailed,
         timers: RideTimers = SystemRideTimers(), now: @escaping () -> ContinuousClock.Instant = { .now }) {
        self.timers = timers
        self.now = now
        self.speech = speech
        self.audio = audio
        self.style = style
        planner = VoicePromptPlanner(style: style)
        outputName = audio.outputName
        isExternalOutput = audio.isExternalOutput
        isHandsFreeOutput = audio.isHandsFreeOutput
        speech.onFinish = { [weak self] in self?.finished($0) }
        audio.onInterruption = { [weak self] began in self?.interruption(began) }
        audio.onRouteChange = { [weak self] in self?.routeChanged($0) }
        audio.onReset = { [weak self] in self?.audioWasReset() }
    }

    /// Why speech is paused, for ride health; nil when it isn't.
    var holdReason: String? {
        if holds.contains(.crashAlarm) { return "Voice paused during the crash alert." }
        if holds.contains(.speakerFallback) { return "Headset disconnected - voice paused. Allow the phone speaker?" }
        if holds.contains(.interruption) { return "Voice paused by another app." }
        if activationFailed { return "Audio unavailable - voice can't play." }
        return nil
    }

    func setEnabled(_ on: Bool) {
        enabled = on
        if !on {
            lost = nil
            silence()
        }
    }

    /// Another route or leg: forget every stage spoken so far, and cut what is about the old one.
    func newRoute() {
        planner = VoicePromptPlanner(style: style)
        latest = nil
        cutRoute()
    }

    /// The ride is over.
    func reset() {
        newRoute()
        silence()
        retry()
    }

    /// Whatever kept speech from being heard may be over: the next prompt tries.
    func retry() {
        activationFailed = false
        setHold(.interruption, false)
        report()
    }

    func retryIfAudible() {
        guard !holds.contains(.crashAlarm) else { return }
        guard holds.contains(.interruption) else { return retry() }
        guard audio.activate() else { return }
        retry()
        if current == nil { audio.deactivate() }
    }

    private func report() {
        guard holdReason != reportedReason else { return }
        reportedReason = holdReason
        onHoldChange?()
    }

    /// Ride health's verdict, updated whenever it changes (including measurement expiry
    /// with no new snapshot). Losing eligibility drops every turn prompt at once.
    func setEligible(_ on: Bool) {
        eligible = on
        dropObsoleteTurns()
        report()
    }

    /// `eligible` is ride health's verdict: turns are spoken only on current guidance.
    func handle(_ snapshot: NavigationSnapshot, eligible: Bool) {
        defer { report() }
        if let latest, latest.session != snapshot.session || latest.generation != snapshot.generation { cutRoute() }
        latest = snapshot
        self.eligible = eligible
        dropObsoleteTurns()
        endOldInterruption()
        // Held or stale turns are not planned at all, so a stage that was never
        // spoken can still be spoken once it is current and allowed again.
        guard enabled, holds.isEmpty else { return }
        planner.language = language
        if eligible || snapshot.state != .active, let prompt = planner.next(for: snapshot) {
            if prompt.priority == .turn { lost = nil }
            enqueue(prompt)
        } else {
            speakLost()
        }
    }

    private func speakLost() {
        guard enabled, holds.isEmpty, current == nil, let prompt = lost, isCurrent(prompt, speaking: false), let latest else { return }
        // Not sooner: this runs at every launch, and iOS may take long to say which voices it has.
        planner.language = language
        guard let text = planner.resumePrompt(for: latest) else { return }
        lost = nil
        say(VoicePrompt(text: text, priority: .turn, session: prompt.session, generation: prompt.generation,
                        step: prompt.step))
    }

    /// The current instruction again; refused when it isn't current or the headset is gone. The rider
    /// asked for it, so an interruption is taken to be over. True when it is being spoken.
    @discardableResult
    func repeatCurrent(eligible: Bool) -> Bool {
        planner.language = language
        guard enabled, !holds.contains(.speakerFallback), eligible, let latest,
              let text = planner.repeatPrompt(for: latest) else { return false }
        self.eligible = eligible
        endInterruption()
        (pending, lost) = (nil, nil)
        stopSpeaking()
        say(VoicePrompt(text: text, priority: .turn, session: latest.session, generation: latest.generation,
                        step: latest.step?.sequence))
        report()
        return current != nil
    }

    /// Said once though the voice is off: the rider has just turned it off from the handlebar and isn't looking.
    func confirm(_ line: SpokenLine) {
        endOldInterruption()
        guard holds.isEmpty else { return }
        (pending, announcement) = (nil, nil)
        stopSpeaking()
        say(VoicePrompt(text: line.text(in: language), priority: .status, session: SessionID(), generation: RouteGeneration(0)))
        report()
    }

    /// A sample outside a ride (the parked rehearsal), on whatever output is selected.
    /// It replaces a sample still playing and is refused while audio is held.
    func speakSample(_ text: String) {
        endOldInterruption()
        guard holds.isEmpty else { return }
        pending = nil
        stopSpeaking()
        say(VoicePrompt(text: text, priority: .status, session: SessionID(), generation: RouteGeneration(0)))
        sampleTag = current?.tag
        report()
    }

    /// The screen it was for has closed.
    func stopSample() {
        guard let sampleTag, current?.tag == sampleTag else { return }
        stopSpeaking()
        goOn()
    }

    /// News, for instance about the group. Waits for directions to finish and never delays one. What is
    /// about the route being ridden is dropped with it.
    func announce(_ line: SpokenLine, aboutRoute: Bool = false, importance: Importance = .essential,
                  validUntil: ContinuousClock.Instant? = nil, whileRelevant: (() -> Bool)? = nil,
                  didStart: (() -> Void)? = nil) {
        guard style != .essential || importance != .routine else { return }
        announce(Announcement(line: line, isAboutRoute: aboutRoute, importance: importance,
                              validUntil: validUntil, whileRelevant: whileRelevant, didStart: didStart))
        report()
    }

    private func announce(_ news: Announcement) {
        endOldInterruption()
        guard enabled, holds.isEmpty else { return }
        guard (style != .essential || news.importance != .routine),
              news.validUntil.map({ now() < $0 }) ?? true, news.whileRelevant?() ?? true else {
            if current == nil { announcement = nil; audio.deactivate() }
            return
        }
        guard current == nil else {
            if let waiting = announcement, waiting.importance.rawValue > news.importance.rawValue,
               waiting.validUntil.map({ now() < $0 }) ?? true, waiting.whileRelevant?() ?? true { return }
            announcement = news
            return
        }
        announcement = nil
        say(VoicePrompt(text: news.line.text(in: language), priority: .status, session: SessionID(), generation: RouteGeneration(0)))
        announcing = current == nil ? nil : news
        if announcing != nil { news.didStart?() }
    }

    /// A call never silences directions. The interruption it causes (in either order) is ignored.
    func callChanged(_ active: Bool) {
        callActive = active
        // The ringtone may have kept a direction from being heard.
        if !active { activationFailed = false }
        setHold(.interruption, false)
        report()
    }

    /// Explicit permission to use the phone speaker after the headset went away.
    func allowSpeaker() {
        setHold(.speakerFallback, false)
        report()
    }

    // MARK: Scheduling

    private func enqueue(_ prompt: VoicePrompt) {
        guard let current else { return say(prompt) }
        // A turn for another maneuver replaces one still being spoken: the rider has moved on.
        let supersedes = prompt.priority == .turn && current.prompt.priority == .turn
            && prompt.step != current.prompt.step
        if prompt.priority > current.prompt.priority || supersedes || announcing != nil {
            pending = nil
            stopSpeaking()
            say(prompt)
        } else if pending == nil || prompt.priority >= pending!.priority {
            pending = prompt
        }
    }

    /// The crash alarm has the audio to itself.
    func setCrashAlarmActive(_ on: Bool) {
        guard holds.contains(.crashAlarm) != on else { return }
        setHold(.crashAlarm, on)
        report()
    }

    private func say(_ prompt: VoicePrompt) {
        guard !holds.contains(.crashAlarm) else {
            if prompt.priority == .turn { lost = prompt }
            return
        }
        guard audio.activate() else {
            activationFailed = true
            if prompt.priority == .turn { lost = prompt }
            return
        }
        activationFailed = false
        if audio.isExternalOutput != isExternalOutput { routeChanged(.other) }
        guard !holds.contains(.speakerFallback) else {
            if prompt.priority == .turn { lost = prompt }
            return
        }
        nextTag += 1
        current = (nextTag, prompt)
        watchdog = timers.schedule(after: .seconds(30)) { [weak self, tag = nextTag] in
            guard let self, current?.tag == tag else { return }
            speech.stop()
            finished(tag)
        }
        let asleep = lastSound.map { now() - $0 > Self.headsetSleepsAfter } ?? true
        speech.speak(prompt.text, tag: nextTag, wake: asleep && audio.isExternalOutput ? wake : .off, lead: wakeLead)
        lastSound = now()
    }

    private func finished(_ tag: Int) {
        guard current?.tag == tag else { return }
        watchdog?.cancel()
        watchdog = nil
        (current, announcing) = (nil, nil)
        lastSound = now()
        let next = pending
        pending = nil
        if let next, holds.isEmpty, isCurrent(next, speaking: false) { say(next) } else { goOn() }
        report()
    }

    /// Nothing is being said any more: news that waited, or quiet.
    private func goOn() {
        if let announcement { announce(announcement) } else { audio.deactivate() }
    }

    /// The headset that played this is awake.
    private func stopSpeaking() {
        guard current != nil else { return }
        watchdog?.cancel()
        watchdog = nil
        lastSound = now()
        (current, announcing) = (nil, nil)
        speech.stop()
    }

    /// Whether a turn prompt may be (or keep being) spoken. Status prompts always may.
    /// Not yet started: eligible guidance on the same route and still the same maneuver.
    /// Already speaking: eligible guidance on the same route; the next maneuver's own
    /// prompt replaces it (see `enqueue`), passing the turn alone does not.
    private func isCurrent(_ prompt: VoicePrompt, speaking: Bool) -> Bool {
        guard prompt.priority == .turn else { return true }
        guard eligible, let latest, latest.session == prompt.session,
              latest.generation == prompt.generation else { return false }
        return speaking || (latest.state == .active && latest.step?.sequence == prompt.step)
    }

    private func dropObsoleteTurns() {
        if let pending, !isCurrent(pending, speaking: false) {
            planner.unheard(pending.step)
            self.pending = nil
        }
        if let lost, !isCurrent(lost, speaking: false) {
            planner.unheard(lost.step)
            self.lost = nil
        }
        if let current, !isCurrent(current.prompt, speaking: true) {
            planner.unheard(current.prompt.step)
            stopSpeaking()
            goOn()
        }
    }

    private func cutRoute() {
        (lost, pending) = (nil, nil)
        if announcement?.isAboutRoute == true { announcement = nil }
        if announcing?.isAboutRoute ?? true { stopSpeaking() }
        if current == nil { goOn() }
    }

    /// Stops talking. A turn cut that way is said again when it can be.
    private func cutOff() {
        if let cut = pending ?? current?.prompt, cut.priority == .turn { lost = cut }
        silence()
    }

    private func silence() {
        pending = nil
        announcement = nil
        stopSpeaking()
        audio.deactivate()
    }

    private func endInterruption() {
        holds.remove(.interruption)
        interruptedAt = nil
    }

    private func endOldInterruption() {
        if let interruptedAt, now() - interruptedAt >= Self.interruptionLimit { endInterruption() }
    }

    private func setHold(_ hold: Hold, _ on: Bool) {
        if hold == .interruption { interruptedAt = on ? now() : nil }
        if on {
            holds.insert(hold)
            cutOff()
        } else {
            holds.remove(hold)
            speakLost()
        }
    }

    private func interruption(_ began: Bool) {
        // The call cut what was being said, and nothing reports that it ended.
        if began, callActive { return cutOff() }
        if !began { activationFailed = false }
        setHold(.interruption, began)
        report()
    }

    private func audioWasReset() {
        cutOff()
        speech.rebuild()
        retry()
    }

    private func routeChanged(_ change: AudioRouteChange) {
        let wasExternal = isExternalOutput
        let isExternal = audio.isExternalOutput
        isExternalOutput = isExternal
        outputName = audio.outputName
        isHandsFreeOutput = audio.isHandsFreeOutput
        switch change {
        case _ where wasExternal && !isExternal:
            setHold(.speakerFallback, true)
        // Picked by hand in Control Center, it isn't reported as added.
        case _ where isExternal && holds.contains(.speakerFallback):
            setHold(.speakerFallback, false)
        default:
            break
        }
        report()
    }
}

// MARK: Real clients

enum HeadsetChime {
    static let seconds = 0.15
    /// One soft note that fades in and out, as a small WAV file.
    static let wave = wave(seconds: seconds, amplitude: 0.25)

    static func wave(seconds: Double, amplitude: Double) -> Data {
        let rate = 22_050.0, count = Int(seconds * rate)
        let samples = (0..<count).map { i -> Int16 in
            let time = Double(i) / rate
            return Int16(sin(2 * .pi * 880 * time) * pow(sin(.pi * time / seconds), 2) * amplitude * Double(Int16.max))
        }
        var data = Data()
        func add<T: FixedWidthInteger>(_ value: T) { withUnsafeBytes(of: value.littleEndian) { data.append(contentsOf: $0) } }
        data.append(contentsOf: Array("RIFF".utf8)); add(UInt32(36 + count * 2)); data.append(contentsOf: Array("WAVEfmt ".utf8))
        add(UInt32(16)); add(UInt16(1)); add(UInt16(1)); add(UInt32(rate)); add(UInt32(rate * 2)); add(UInt16(2)); add(UInt16(16))
        data.append(contentsOf: Array("data".utf8)); add(UInt32(count * 2))
        samples.forEach { add($0) }
        return data
    }
}

@MainActor
final class SystemSpeechClient: NSObject, SpeechClient, AVSpeechSynthesizerDelegate {
    private final class AssociationKey: Sendable {}
    private nonisolated static let utteranceIDKey = AssociationKey()
    private nonisolated static var utteranceIDPointer: UnsafeRawPointer {
        UnsafeRawPointer(Unmanaged.passUnretained(utteranceIDKey).toOpaque())
    }

    var onFinish: ((Int) -> Void)?
    private let make: () -> AVSpeechSynthesizer
    private var synthesizer: AVSpeechSynthesizer
    private var tags: [UUID: Int] = [:]
    var voiceIdentifier: String? {
        didSet { if voiceIdentifier != oldValue { voice = nil } }
    }
    /// Looking through the installed voices takes a moment, so the answer is kept until they change.
    private var voice: AVSpeechSynthesisVoice?
    private var voicesChanged: NotificationToken?
    private var tone: AVAudioPlayer?
    private var silentWake: (lead: Duration, data: Data)?

    init(_ make: @escaping () -> AVSpeechSynthesizer = { AVSpeechSynthesizer() }) {
        self.make = make
        synthesizer = make()
        super.init()
        synthesizer.delegate = self
        voicesChanged = NotificationToken(AVSpeechSynthesizer.availableVoicesDidChangeNotification) { [weak self] _ in
            MainActor.assumeIsolated { self?.voice = nil }
        }
        Task.detached(priority: .utility) { [weak self] in
            let best = SpokenVoice.best(of: SpokenVoice.installed())?.id
            await self?.prepare(best)
        }
    }

    private func prepare(_ best: String?) {
        if voice == nil, voiceIdentifier == nil, let best { voice = AVSpeechSynthesisVoice(identifier: best) }
    }

    private func currentVoice() -> AVSpeechSynthesisVoice? {
        if let voice { return voice }
        voice = voiceIdentifier.flatMap(AVSpeechSynthesisVoice.init(identifier:))
            ?? SpokenVoice.best(of: SpokenVoice.installed()).flatMap { AVSpeechSynthesisVoice(identifier: $0.id) }
            ?? AVSpeechSynthesisVoice(language: "en-IN") ?? AVSpeechSynthesisVoice(language: "en-GB")
        return voice
    }

    var language: SpeechLanguage { SpeechLanguage(code: currentVoice()?.language) }

    func speak(_ text: String, tag: Int, wake: HeadsetWake, lead: Duration) {
        let utterance = AVSpeechUtterance(string: text)
        utterance.voice = currentVoice()
        utterance.rate = AVSpeechUtteranceDefaultSpeechRate
        // The delegate can read this immutable token on any queue, and it outlives address reuse.
        let id = UUID()
        objc_setAssociatedObject(utterance, Self.utteranceIDPointer, id, .OBJC_ASSOCIATION_RETAIN)
        tags[id] = tag
        if wake == .silent, silentWake?.lead != lead {
            silentWake = (lead, HeadsetChime.wave(seconds: lead.seconds, amplitude: 0.001))
        }
        let sound: Data? = switch wake {
        case .off: nil
        case .silent: silentWake?.data
        case .chime: HeadsetChime.wave
        }
        if let sound, let player = try? AVAudioPlayer(data: sound) {
            tone = player
            player.play()
            utterance.preUtteranceDelay = lead.seconds
        }
        synthesizer.speak(utterance)
    }

    func stop() {
        // Cancelled utterances may not all report back; their tags are retired here.
        tags.removeAll()
        tone?.stop()
        synthesizer.stopSpeaking(at: .immediate)
    }

    func rebuild() {
        tags.removeAll()
        synthesizer.delegate = nil
        synthesizer = make()
        synthesizer.delegate = self
        tone = nil
    }

    nonisolated func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didFinish utterance: AVSpeechUtterance) {
        enqueueCompletion(of: utterance)
    }

    nonisolated func speechSynthesizer(_ synthesizer: AVSpeechSynthesizer, didCancel utterance: AVSpeechUtterance) {
        enqueueCompletion(of: utterance)
    }

    private nonisolated func enqueueCompletion(of utterance: AVSpeechUtterance) {
        guard let id = objc_getAssociatedObject(utterance, Self.utteranceIDPointer) as? UUID else { return }
        DispatchQueue.main.async { [weak self] in self?.done(id) }
    }

    private func done(_ id: UUID) {
        guard let tag = tags.removeValue(forKey: id) else { return }
        onFinish?(tag)
    }
}

@MainActor
final class SystemAudioSessionClient: AudioSessionClient {
    static let category: AVAudioSession.Category = .playback
    static let mode: AVAudioSession.Mode = .voicePrompt
    static let options: AVAudioSession.CategoryOptions = [.duckOthers, .interruptSpokenAudioAndMixWithOthers]

    var onInterruption: ((Bool) -> Void)?
    var onRouteChange: ((AudioRouteChange) -> Void)?
    var onReset: (() -> Void)?
    private let session = AVAudioSession.sharedInstance()
    private var observers: [NotificationToken] = []
    private var active = false

    init() {
        observers = [
            NotificationToken(AVAudioSession.interruptionNotification) { [weak self] note in
                let type = (note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt).flatMap(AVAudioSession.InterruptionType.init(rawValue:))
                let reason = (note.userInfo?[AVAudioSessionInterruptionReasonKey] as? UInt).flatMap(AVAudioSession.InterruptionReason.init(rawValue:))
                // A headset that went away is a route change, and nothing would report the end of this.
                guard type == .began || type == .ended, reason != .routeDisconnected else { return }
                MainActor.assumeIsolated { self?.onInterruption?(type == .began) }
            },
            NotificationToken(AVAudioSession.routeChangeNotification) { [weak self] note in
                let raw = note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt
                let change: AudioRouteChange = switch raw.flatMap(AVAudioSession.RouteChangeReason.init(rawValue:)) {
                case .oldDeviceUnavailable: .outputLost
                case .newDeviceAvailable: .outputAdded
                default: .other
                }
                MainActor.assumeIsolated { self?.onRouteChange?(change) }
            },
            NotificationToken(AVAudioSession.mediaServicesWereResetNotification) { [weak self] _ in
                MainActor.assumeIsolated {
                    self?.active = false
                    self?.onReset?()
                }
            },
        ]
    }

    private var externalOutput: AVAudioSessionPortDescription? {
        session.currentRoute.outputs.first { ![.builtInSpeaker, .builtInReceiver].contains($0.portType) }
    }

    var outputName: String { externalOutput?.portName ?? "iPhone" }
    var isExternalOutput: Bool { externalOutput != nil }
    var isHandsFreeOutput: Bool { session.currentRoute.outputs.contains { $0.portType == .bluetoothHFP } }

    func activate() -> Bool {
        do {
            if !active || session.category != Self.category || session.mode != Self.mode || session.categoryOptions != Self.options {
                try session.setCategory(Self.category, mode: Self.mode, options: Self.options)
            }
            try session.setActive(true)
            active = true
            return true
        } catch {
            try? session.setActive(false, options: .notifyOthersOnDeactivation)
            active = false
            return false
        }
    }

    func deactivate() {
        guard active else { return }
        active = false
        try? session.setActive(false, options: .notifyOthersOnDeactivation)
    }
}
