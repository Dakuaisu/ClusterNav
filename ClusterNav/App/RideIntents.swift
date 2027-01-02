import AppIntents
import Foundation
import RideCore

/// Voice actions that answer without opening the app, so they work from a helmet headset
/// with the phone locked.
struct RideStatusIntent: AppIntent {
    static let title: LocalizedStringResource = "Ride status"
    static let description = IntentDescription("Says how far is left, when you arrive and the next turn.")

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        .result(dialog: "\(AppModel.shared.spokenRideStatus())")
    }
}

/// For an automation too: iOS doesn't start an app again for Bluetooth after the rider swiped it away, but it does for this.
struct ConnectBikeIntent: AppIntent {
    static let title: LocalizedStringResource = "Connect to my bike"
    static let description = IntentDescription("Connects to the bike you chose before, without opening the app.")

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        .result(dialog: "\(await AppModel.shared.connectBikeByVoice())")
    }
}

struct SkipStopIntent: AppIntent {
    static let title: LocalizedStringResource = "Skip the next stop"
    static let description = IntentDescription("Leaves out the next stop and finds a route to whatever comes after it.")

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        .result(dialog: "\(AppModel.shared.skipStopByVoice().english)")
    }
}

/// Asking for help is left out: mishearing that one would alarm everybody.
enum SpokenGroupMessage: String, AppEnum {
    case fuel, wait, pullOver, goOn, allGood

    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Group message"
    static let caseDisplayRepresentations: [SpokenGroupMessage: DisplayRepresentation] = [
        .fuel: "I'm stopping for fuel", .wait: "wait for me", .pullOver: "I'm pulling over",
        .goOn: "go on without me", .allGood: "all good",
    ]

    var note: GroupMessage.Note {
        switch self {
        case .fuel: .fuel
        case .wait: .wait
        case .pullOver: .pullOver
        case .goOn: .goOn
        case .allGood: .allGood
        }
    }
}

struct TellGroupIntent: AppIntent {
    static let title: LocalizedStringResource = "Tell my group"
    static let description = IntentDescription("Sends a short message to everyone in your group ride.")

    @Parameter(title: "Message") var message: SpokenGroupMessage

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        .result(dialog: "\(await AppModel.shared.tellGroupByVoice(message.note))")
    }
}

enum SpokenHazard: String, AppEnum {
    case pothole, gravel, water, police, roadblock

    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Hazard"
    static let caseDisplayRepresentations: [SpokenHazard: DisplayRepresentation] = [
        .pothole: "Pothole", .gravel: "Gravel", .water: "Water", .police: "Police", .roadblock: "Roadblock",
    ]

    var kind: GroupMessage.HazardKind {
        switch self {
        case .pothole: .pothole
        case .gravel: .gravel
        case .water: .water
        case .police: .police
        case .roadblock: .roadblock
        }
    }
}

struct MarkHazardIntent: AppIntent {
    static let title: LocalizedStringResource = "Mark a hazard"
    static let description = IntentDescription("Marks a hazard at your position for your group ride.")

    @Parameter(title: "Hazard") var hazard: SpokenHazard

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        .result(dialog: "\(AppModel.shared.markHazard(hazard.kind) ? "Marked for your group." : "Couldn't mark that now.")")
    }
}

struct FindParkedBikeIntent: AppIntent {
    static let title: LocalizedStringResource = "Find my parked bike"
    static let description = IntentDescription("Shows where the bike was left, with walking directions.")
    static let openAppWhenRun = true

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        .result(dialog: "\(AppModel.shared.showParkedBike())")
    }
}

struct FavouriteEntity: AppEntity {
    static let typeDisplayRepresentation: TypeDisplayRepresentation = "Favourite"
    static let defaultQuery = FavouriteQuery()
    let id: UUID
    let name: String
    var displayRepresentation: DisplayRepresentation { DisplayRepresentation(title: "\(name)") }
}

struct FavouriteQuery: EntityQuery {
    @MainActor
    func entities(for identifiers: [UUID]) async throws -> [FavouriteEntity] {
        identifiers.compactMap(AppModel.shared.savedPlace).map { FavouriteEntity(id: $0.id, name: $0.label) }
    }

    @MainActor
    func suggestedEntities() async throws -> [FavouriteEntity] {
        AppModel.shared.spokenPlaces.map { FavouriteEntity(id: $0.id, name: $0.label) }
    }
}

struct RideHomeIntent: AppIntent {
    static let title: LocalizedStringResource = "Ride home"
    static let description = IntentDescription("Finds the fastest route to your saved Home and starts the ride.")
    static let openAppWhenRun = true

    @MainActor
    func perform() async throws -> some IntentResult {
        SavedPlaceShortcutHandoff.shared.enqueue(ride: .home)
        return .result()
    }
}

struct RideToFavouriteIntent: AppIntent {
    static let title: LocalizedStringResource = "Ride to a favourite"
    static let description = IntentDescription("Finds the fastest route to Home, Work or a favourite and starts the ride.")
    static let openAppWhenRun = true

    @Parameter(title: "Favourite", requestValueDialog: "Which favourite?") var favourite: FavouriteEntity

    @MainActor
    func perform() async throws -> some IntentResult {
        SavedPlaceShortcutHandoff.shared.enqueue(ride: .favourite(favourite.id))
        return .result()
    }
}

/// Siri may mishear a name, so this one only shows the route.
struct RideToPlaceIntent: AppIntent {
    static let title: LocalizedStringResource = "Ride to a place"
    static let description = IntentDescription("Looks a place up in Apple Maps and shows the route to it. You start the ride yourself.")
    static let openAppWhenRun = true

    @Parameter(title: "Destination", requestValueDialog: "Where to?") var query: String

    static var parameterSummary: some ParameterSummary { Summary("Ride to \(\.$query)") }

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        .result(dialog: "\(await AppModel.shared.showRouteByVoice(to: query))")
    }
}

struct StartFreeRideIntent: AppIntent {
    static let title: LocalizedStringResource = "Just ride"
    static let description = IntentDescription("Starts a ride without a destination.")
    static let openAppWhenRun = true

    @MainActor
    func perform() async throws -> some IntentResult {
        SavedPlaceShortcutHandoff.shared.enqueue(ride: .free)
        return .result()
    }
}

struct ReportBlockedRoadIntent: AppIntent {
    static let title: LocalizedStringResource = "Road blocked"
    static let description = IntentDescription("Looks for a way round the next 500 metres of your route.")

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        .result(dialog: "\(AppModel.shared.blockRoadByVoice().english)")
    }
}

struct FindFuelIntent: AppIntent {
    static let title: LocalizedStringResource = "Find fuel"
    static let description = IntentDescription("Says which fuel stop along your route adds the least time.")

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        .result(dialog: "\(await AppModel.shared.findFuelByVoice())")
    }
}

struct EndRideIntent: AppIntent {
    static let title: LocalizedStringResource = "End ride"
    static let description = IntentDescription("Ends the ride, and leaves your group ride too.")

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        .result(dialog: "\(AppModel.shared.endRideByVoice())")
    }
}

struct PreviewFavouriteIntent: AppIntent {
    static let title: LocalizedStringResource = "Preview route to a favourite"
    static let description = IntentDescription("Open a route preview to a favourite. Starting the ride requires a separate tap.")
    static let openAppWhenRun = true

    @Parameter(title: "Favourite") var favourite: FavouriteEntity

    @MainActor
    func perform() async throws -> some IntentResult {
        SavedPlaceShortcutHandoff.shared.enqueue(favourite: favourite.id)
        return .result()
    }
}

extension AppModel {
    static let notRiding = "You're not on a ride."
    /// The app's one model. Siri can ask before any screen exists, and then creates it.
    static let shared = AppModel()

    /// iOS gives an action about half a minute.
    func connectBikeByVoice(wait: @MainActor () async -> Void = { try? await Task.sleep(for: .seconds(1)) }) async -> String {
        guard bike.rememberedBikeID != nil else { return "Choose your bike on the Bike tab first." }
        for _ in 0..<20 {
            guard !Task.isCancelled else { return "Connection cancelled." }
            switch bike.state {
            case .ready: return "Your bike is connected."
            case .unavailable: return "Turn Bluetooth on and allow it for ClusterNav first."
            case .needsCode, .checkingCode, .needsModel: return "Open the app to finish connecting."
            case .failed(.serviceNotFound), .failed(.refused): return "Check the dashboard connection on the Bike tab."
            default: bike.connectRemembered()
            }
            await wait()
        }
        return bike.state.isReady ? "Your bike is connected." : "I can't reach your bike yet. Is the ignition on?"
    }

    func spokenRideStatus() -> String {
        catchUp()
        if case .atStop = stage { return "You're at your stop. Continue in the app when you're ready." }
        if let freeRide {
            let time = Format.duration(clock.wallNow.timeIntervalSince(freeRide.startedAt))
            return "You've ridden \(Format.distance(freeRide.metres)) in \(time)."
        }
        guard isRiding else { return Self.notRiding }
        if let approach = currentApproach {
            return "Your route is \(VoicePromptPlanner.spoken(Int(approach.metres))) to the \(approach.compass)."
        }
        if guidance?.state == .arrived { return "You have arrived." }
        guard health.directionEligible, let guidance, let metres = guidance.remainingMetres,
              let seconds = guidance.remainingSeconds else { return health.primary.message }
        let label = ride?.activeTarget.label ?? ""
        let arrival = clock.wallNow.addingTimeInterval(Double(seconds)).formatted(date: .omitted, time: .shortened)
        var text = "\(Format.distance(Double(metres))) to \(label.isEmpty ? "your destination" : label), arriving at \(arrival)."
        if let step = guidance.step, step.maneuver != .unsupported, step.maneuver != .arrival {
            text += " In \(VoicePromptPlanner.spoken(step.distanceMetres)), \(VoicePromptPlanner.phrase(step))."
        }
        return text
    }

    /// Siri answers in English, like the rest of the app; the Lock Screen button in the voice's language.
    func skipStopByVoice() -> SpokenLine {
        guard isRiding, let ride else { return SpokenLine(Self.notRiding, "No estás en un viaje.") }
        guard ride.phase == .toStop, let stop = ride.itinerary.stop, case .success(let next) = ItineraryPolicy.skipStop(ride) else {
            return SpokenLine("There's no stop left to skip.", "No queda ninguna parada por saltar.")
        }
        skipStop()
        if case .failed(_, let message) = routeOperation { return SpokenLine(message, "No se pudo saltar la parada.") }
        let after = next.activeTarget.label
        return SpokenLine(
            "Skipping \(stop.label.isEmpty ? "the stop" : stop.label). Finding a route to \(after.isEmpty ? "what comes next" : after).",
            "Saltando \(stop.label.isEmpty ? "la parada" : stop.label). Buscando una ruta a \(after.isEmpty ? "tu siguiente destino" : after).")
    }

    func blockRoadByVoice() -> SpokenLine {
        guard isRiding else { return SpokenLine(Self.notRiding, "No estás en un viaje.") }
        let before = blocked.count
        reportBlockedRoad(metres: 500)
        if case .failed(.manual, let message) = routeOperation, blocked.count > before {
            return SpokenLine(message, "Ahora no puedo buscar un desvío.")
        }
        return blocked.count > before
            ? SpokenLine("Looking for a way round the next 500 metres.", "Buscando un desvío para los próximos 500 metros.")
            : SpokenLine("I can't look for a way round right now.", "Ahora no puedo buscar un desvío.")
    }

    func findFuelByVoice() async -> String {
        guard isRiding else { return Self.notRiding }
        findStops(.fuel)
        // Siri gives up on an answer that takes much longer than this.
        for _ in 0..<40 {
            guard case .searching(.fuel) = stopSearch, !Task.isCancelled else { break }
            try? await Task.sleep(for: .milliseconds(200))
        }
        switch stopSearch {
        case .results(.fuel, let stops):
            guard let stop = stops.first else { return "I found no fuel in the next 30 kilometres." }
            let ahead = stop.aheadMetres.map { ", \(VoicePromptPlanner.spoken(Int($0))) ahead" } ?? ""
            let minutes = max(1, Int((stop.addedSeconds / 60).rounded()))
            return "\(stop.name)\(ahead), adds about \(minutes) \(minutes == 1 ? "minute" : "minutes"). You can add it as a stop in the ride details."
        case .failed(let message): return message
        case .searching(.fuel): return "That is taking too long. The result will be in the ride details."
        case .idle, .searching, .results: return "The search for fuel was stopped."
        }
    }

    func endRideByVoice() -> String {
        let atStop = if case .atStop = stage { true } else { false }
        guard isRiding || atStop || freeRide != nil else { return Self.notRiding }
        let grouped = group.isActive
        stopNavigation()
        return grouped ? "Ride ended. You've left the group." : "Ride ended."
    }

    func tellGroupByVoice(_ note: GroupMessage.Note) async -> String {
        guard group.isActive else { return "You're not in a group ride." }
        guard group.say(note) else { return "Your call for help hasn't got out yet, so I didn't send that." }
        for _ in 0..<15 {
            guard group.noteIsWaiting, group.connection != .offline, !Task.isCancelled else { break }
            try? await Task.sleep(for: .milliseconds(200))
        }
        guard group.isActive else { return "You've left the group ride." }
        return group.noteIsWaiting ? "No connection. It will be sent if you're back online soon." : "Sent to your group."
    }

    func showParkedBike() -> String {
        selectedTab = .bike
        guard let spot = parked.spot else { return "No parked spot is saved." }
        let left = spot.savedAt.formatted(.relative(presentation: .named))
        let moved = spot.connectedSince ? " The bike has connected since then, so it may have moved." : ""
        guard let here = provider?.lastFix?.sample, clock.wallNow.timeIntervalSince(here.timestamp) < 60 else {
            return "You left your bike \(left). It's on the map.\(moved)"
        }
        let way = RouteApproach(metres: here.coordinate.distance(to: spot.coordinate),
                                bearing: here.coordinate.bearing(to: spot.coordinate))
        return "Your bike is \(Format.distance(way.metres)) to the \(way.compass). You left it \(left).\(moved)"
    }
}
