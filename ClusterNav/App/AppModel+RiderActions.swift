import Foundation
import RideCore

/// What a button on the handlebar does. The rider is looking at the road, so the answer is spoken.
extension AppModel {
    private static let nothingToRepeat = SpokenLine("There's no direction to repeat right now.", "Ahora no hay ninguna indicación que repetir.")
    private static let noRoute = SpokenLine("There's no route on this ride.", "Este viaje no tiene ruta.")
    private static let groupLater = SpokenLine("No connection. Your group hears it when you're back online.",
                                               "Sin conexión. Tu grupo lo sabrá cuando vuelvas a tener señal.")
    private static let noGroup = SpokenLine("You're not in a group ride.", "No estás en un viaje en grupo.")
    private static let helpFirst = SpokenLine("Your call for help hasn't got out yet, so I didn't send that.",
                                              "Tu llamada de ayuda aún no ha salido, así que no he enviado eso.")
    private static let voiceOn = SpokenLine("Spoken directions on.", "Indicaciones por voz activadas.")
    private static let voiceOff = SpokenLine("Spoken directions off.", "Indicaciones por voz desactivadas.")
    private static let noZoom = SpokenLine("The map can't zoom right now.", "Ahora no se puede cambiar el zoom del mapa.")

    var takesHandlebarPresses: Bool { isRiding || stage == .freeRide }

    func perform(_ action: RiderAction, isRepeat: Bool = false) {
        guard takesHandlebarPresses else { return }
        switch action {
        case .repeatInstruction, .skipStop, .roadBlocked:
            isRiding ? performOnRoute(action) : voice.announce(Self.noRoute)
        case .toggleVoice:
            voiceEnabled.toggle()
            voiceEnabled ? voice.announce(Self.voiceOn) : voice.confirm(Self.voiceOff)
        case .recentreMap:
            if !isInBackground() { provider?.recenter() }
        case .zoomIn: zoomMap(by: -1, isRepeat)
        case .zoomOut: zoomMap(by: 1, isRepeat)
        case .tellGroupFuel, .tellGroupWait, .tellGroupPullOver, .tellGroupGoOn, .tellGroupAllGood:
            action.note.map(tellGroup)
        }
    }

    /// The map answers by moving. Only a fresh press is told that it can't.
    private func zoomMap(by steps: Int, _ isRepeat: Bool) {
        guard !isInBackground(), provider?.zoomMap(by: steps) != true, !isRepeat else { return }
        voice.announce(Self.noZoom)
    }

    private func performOnRoute(_ action: RiderAction) {
        switch action {
        case .repeatInstruction: if !repeatInstruction() { voice.announce(Self.nothingToRepeat) }
        case .skipStop: voice.announce(skipStopByVoice())
        // It has its own guard against a second tap, shared with the button on the Lock Screen.
        case .roadBlocked: blockRoadFromLockScreen()
        default: break
        }
    }

    private func tellGroup(_ note: GroupMessage.Note) {
        guard group.isActive else { return voice.announce(Self.noGroup) }
        guard group.say(note) else { return voice.announce(Self.helpFirst) }
        guard group.connection == .online else { return voice.announce(Self.groupLater) }
        voice.announce(SpokenLine("Telling your group: \(GroupRide.label(note)).", "Aviso a tu grupo: \(GroupRide.label(note, in: .spanish))."))
    }
}
