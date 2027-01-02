import Foundation

public enum VoiceStyle: String, Sendable, Codable, CaseIterable {
    /// Every stage, with road names (the original behaviour).
    case detailed
    /// No early 1 km warning and no road names: shorter, fewer interruptions.
    case concise
    /// One nearby cue for each turn, without road names.
    case essential
}

public struct VoicePrompt: Sendable, Equatable {
    public enum Priority: Int, Sendable, Comparable {
        case turn, status
        public static func < (a: Self, b: Self) -> Bool { a.rawValue < b.rawValue }
    }

    public var text: String
    /// Status changes (rerouting, GPS lost, arrival) replace pending turn prompts.
    public var priority: Priority
    /// Which route the prompt belongs to; a prompt for another session or
    /// generation is obsolete and must not be spoken.
    public var session: SessionID
    public var generation: RouteGeneration
    /// The maneuver a turn prompt is about (its sequence in the route).
    public var step: Int?

    public init(text: String, priority: Priority, session: SessionID, generation: RouteGeneration, step: Int? = nil) {
        self.text = text
        self.priority = priority
        self.session = session
        self.generation = generation
        self.step = step
    }
}

/// Decides when to speak and what to say, from the same snapshots that drive the
/// dashboard. Each distance stage is spoken at most once per maneuver; a maneuver is
/// identified by session, route generation and its position in the route.
public struct VoicePromptPlanner: Sendable {
    public static let farMetres = 1_200
    public static let farFloorMetres = 700
    public static let midMetres = 300
    public static let essentialMetres = 200
    public static let nowMetres = 60

    private struct StepKey: Equatable {
        var session: SessionID
        var generation: RouteGeneration
        var maneuver: Maneuver
        var direction: RoundaboutDirection?
        var exit: Int?
        var road: String?
        var sequence: Int?
    }

    private enum Stage: Int, Comparable {
        case none, far, mid, now
        static func < (a: Stage, b: Stage) -> Bool { a.rawValue < b.rawValue }
    }

    private var step: StepKey?
    private var stage: Stage = .none
    private var arrival: (session: SessionID, generation: RouteGeneration)?
    /// Off the route is one episode until the rider is on one again, also while GPS comes and goes.
    private var saidRerouting = false
    /// Near the limit of what counts as a position, it is lost and found every second.
    private var saidLost = false
    private var foundAt: MonotonicInstant?
    static let foundFor: Duration = .seconds(15)
    public var style: VoiceStyle
    public var language: SpeechLanguage

    public init(style: VoiceStyle = .detailed, language: SpeechLanguage = .english) {
        self.style = style
        self.language = language
    }

    private func say(_ english: String, _ spanish: String) -> String { language == .spanish ? spanish : english }
    private func spoken(_ metres: Int) -> String { Self.spoken(metres, in: language) }

    public mutating func prompt(for snapshot: NavigationSnapshot) -> String? {
        next(for: snapshot)?.text
    }

    public mutating func next(for snapshot: NavigationSnapshot) -> VoicePrompt? {
        let status = snapshot.state != .active
        return plan(snapshot).map {
            VoicePrompt(text: $0, priority: status ? .status : .turn, session: snapshot.session,
                        generation: snapshot.generation, step: status ? nil : snapshot.step?.sequence)
        }
    }

    /// Essential has one cue for each turn. Dropped before it was heard, it is due again.
    public mutating func unheard(_ sequence: Int?) {
        if style == .essential, let sequence, step?.sequence == sequence { stage = .none }
    }

    /// The current instruction again, on request. Nil unless guidance is active.
    public func repeatPrompt(for snapshot: NavigationSnapshot) -> String? {
        guard snapshot.state == .active, let next = snapshot.step, next.maneuver != .unsupported else { return nil }
        if next.maneuver == .straight { return straight(next.distanceMetres) }
        // Less than what the shortest distance is rounded from.
        if next.distanceMetres < 25 { return now(snapshot, next) }
        return ahead(next.distanceMetres, phrase(next) + chained(snapshot))
    }

    /// The current instruction for a cue that was due but not heard: worded as the
    /// final cue when the maneuver is that close, otherwise with the current distance.
    public func resumePrompt(for snapshot: NavigationSnapshot) -> String? {
        guard let text = repeatPrompt(for: snapshot), let next = snapshot.step else { return nil }
        if next.maneuver != .straight, next.distanceMetres <= Self.nowMetres { return now(snapshot, next) }
        return text
    }

    private func straight(_ metres: Int) -> String { say("Continue straight for", "Continúa recto durante") + " \(spoken(metres))." }
    private func ahead(_ metres: Int, _ what: String) -> String { say("In", "En") + " \(spoken(metres)), \(what)." }
    private func now(_ snapshot: NavigationSnapshot, _ next: GuidanceStep) -> String {
        if next.maneuver == .arrival { return say("You are arriving at your destination.", "Estás llegando a tu destino.") }
        return say("Now", "Ahora") + ", \(phrase(next) + chained(snapshot))."
    }

    private mutating func plan(_ snapshot: NavigationSnapshot) -> String? {
        if snapshot.state != .arrived { arrival = nil }
        if snapshot.state == .noLocation {
            foundAt = nil
        } else if saidLost {
            let found = foundAt ?? snapshot.observedAt
            foundAt = found
            if snapshot.observedAt.duration(since: found) >= Self.foundFor { (saidLost, foundAt) = (false, nil) }
        }
        switch snapshot.state {
        case .rerouting:
            defer { saidRerouting = true }
            return saidRerouting ? nil : say("Rerouting.", "Recalculando la ruta.")
        case .noLocation:
            defer { saidLost = true }
            return saidLost ? nil : say("GPS signal lost.", "Se perdió la señal de GPS.")
        case .arrived:
            saidRerouting = false
            if arrival?.session == snapshot.session, arrival?.generation == snapshot.generation { return nil }
            arrival = (snapshot.session, snapshot.generation)
            return say("You have arrived.", "Has llegado a tu destino.")
        case .active:
            saidRerouting = false
        default:
            step = nil
            stage = .none
            (saidRerouting, saidLost, foundAt) = (false, false, nil)
            return nil
        }
        guard let next = snapshot.step, next.maneuver != .unsupported else { return nil }

        let key = StepKey(session: snapshot.session, generation: snapshot.generation, maneuver: next.maneuver,
                          direction: next.roundaboutDirection, exit: next.roundaboutExit, road: next.roadText, sequence: next.sequence)
        if key != step {
            step = key
            stage = .none
        }
        let d = next.distanceMetres
        let phrase = phrase(next)

        if style == .essential {
            guard next.maneuver != .straight, d <= Self.essentialMetres, stage < .now else { return nil }
            stage = .now
            return d <= Self.nowMetres ? now(snapshot, next) : ahead(d, phrase + chained(snapshot))
        }
        if next.maneuver == .straight {
            guard stage == .none, d >= 1_000 else { return nil }
            stage = .now
            return straight(d)
        }
        if d <= Self.nowMetres {
            guard stage < .now else { return nil }
            stage = .now
            return now(snapshot, next)
        }
        if d <= Self.midMetres {
            guard stage < .mid else { return nil }
            stage = .mid
            return ahead(d, phrase + chained(snapshot))
        }
        if style == .detailed, d <= Self.farMetres, d >= Self.farFloorMetres {
            guard stage < .far else { return nil }
            stage = .far
            return ahead(d, phrase)
        }
        return nil
    }

    /// ", then turn right" for a turn that follows at once.
    private func chained(_ snapshot: NavigationSnapshot) -> String {
        snapshot.followingStep.map { say(", then ", ", y luego ") + Self.phrase($0, roads: false, in: language) } ?? ""
    }

    func phrase(_ step: GuidanceStep) -> String {
        Self.phrase(step, roads: style == .detailed, in: language)
    }

    public static func phrase(_ step: GuidanceStep, roads: Bool = true, in language: SpeechLanguage = .english) -> String {
        let road = roads ? step.roadText : nil
        if language == .spanish { return SpanishPhrases.phrase(step, road: road) }
        let onto = road.map { " onto \($0)" } ?? ""
        switch step.maneuver {
        case .turnLeft: return "turn left" + onto
        case .turnRight: return "turn right" + onto
        case .slightLeft: return "bear left" + onto
        case .slightRight: return "bear right" + onto
        case .sharpLeft: return "turn sharp left" + onto
        case .sharpRight: return "turn sharp right" + onto
        case .keepLeft: return "keep left" + onto
        case .keepRight: return "keep right" + onto
        case .forkLeft: return "keep left at the fork" + onto
        case .forkRight: return "keep right at the fork" + onto
        case .rampLeft: return "take the exit on the left" + onto
        case .rampRight: return "take the exit on the right" + onto
        case .merge: return "merge" + onto
        case .uTurnLeft, .uTurnRight: return "make a U-turn"
        case .roundaboutClockwise, .roundaboutCounterClockwise:
            let exit: String
            if let number = step.roundaboutExit, let word = ordinals[number] {
                exit = "take the \(word) exit" + (step.roundaboutDirection.map { ", " + heading($0) } ?? "")
            } else {
                exit = roundabout(step.roundaboutDirection)
            }
            return "at the roundabout, " + exit + (road.map { ", towards \($0)" } ?? "")
        case .ferry: return "take the ferry"
        case .ferryTrain: return "take the train ferry"
        case .arrival: return "you will arrive at your destination"
        case .straight: return "continue straight" + onto
        case .unsupported: return "follow the route"
        }
    }

    static let ordinals = [1: "first", 2: "second", 3: "third", 4: "fourth", 5: "fifth", 6: "sixth",
                           7: "seventh", 8: "eighth"]

    /// Where the numbered exit leads, after the exit number.
    static func heading(_ direction: RoundaboutDirection) -> String {
        switch direction {
        case .straight: "straight on"
        case .left: "to the left"
        case .right: "to the right"
        case .slightLeft: "bearing left"
        case .slightRight: "bearing right"
        case .sharpLeft: "sharp left"
        case .sharpRight: "sharp right"
        case .uTurn: "all the way round"
        }
    }

    static func roundabout(_ direction: RoundaboutDirection?) -> String {
        switch direction {
        case .straight: "go straight on"
        case .left: "take the exit on the left"
        case .right: "take the exit on the right"
        case .slightLeft: "bear left"
        case .slightRight: "bear right"
        case .sharpLeft: "take the sharp left exit"
        case .sharpRight: "take the sharp right exit"
        case .uTurn: "go all the way round"
        case nil: "take your exit"
        }
    }

    /// "300 metres" (nearest 50) or "1.5 kilometres".
    public static func spoken(_ metres: Int, in language: SpeechLanguage = .english) -> String {
        let spanish = language == .spanish
        if metres < 975 {
            let rounded = max(50, Int((Double(metres) / 50).rounded()) * 50)
            return "\(rounded) \(spanish ? "metros" : "metres")"
        }
        let km = (Double(metres) / 100).rounded() / 10, unit = spanish ? "kilómetro" : "kilometre"
        if km == km.rounded() {
            let whole = Int(km)
            return whole == 1 ? "1 \(unit)" : "\(whole) \(unit)s"
        }
        let number = String(format: "%.1f", km)
        return "\(spanish ? number.replacingOccurrences(of: ".", with: ",") : number) \(unit)s"
    }
}
