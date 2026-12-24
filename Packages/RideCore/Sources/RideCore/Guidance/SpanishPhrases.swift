/// What `VoicePromptPlanner` says about a turn, in words used in Spain and Latin America alike.
enum SpanishPhrases {
    static func phrase(_ step: GuidanceStep, road: String?) -> String {
        let along = road.map { " por \($0)" } ?? ""
        switch step.maneuver {
        case .turnLeft: return "gira a la izquierda" + along
        case .turnRight: return "gira a la derecha" + along
        case .slightLeft: return "gira levemente a la izquierda" + along
        case .slightRight: return "gira levemente a la derecha" + along
        case .sharpLeft: return "haz un giro cerrado a la izquierda" + along
        case .sharpRight: return "haz un giro cerrado a la derecha" + along
        case .keepLeft: return "mantente a la izquierda" + along
        case .keepRight: return "mantente a la derecha" + along
        case .forkLeft: return "mantente a la izquierda en la bifurcación" + along
        case .forkRight: return "mantente a la derecha en la bifurcación" + along
        case .rampLeft: return "toma la salida de la izquierda" + along
        case .rampRight: return "toma la salida de la derecha" + along
        case .merge: return "incorpórate a \(road ?? "la vía")"
        case .uTurnLeft, .uTurnRight: return "haz un giro en U"
        case .roundaboutClockwise, .roundaboutCounterClockwise:
            let exit = if let number = step.roundaboutExit, let word = ordinals[number] {
                "toma la \(word) salida" + (step.roundaboutDirection.map { ", " + heading($0) } ?? "")
            } else {
                roundabout(step.roundaboutDirection)
            }
            return "en la rotonda, " + exit + (road.map { ", por \($0)" } ?? "")
        case .ferry: return "toma el ferri"
        case .ferryTrain: return "toma el tren lanzadera"
        case .arrival: return "llegarás a tu destino"
        case .straight: return "continúa recto" + along
        case .unsupported: return "sigue la ruta"
        }
    }

    private static let ordinals = [1: "primera", 2: "segunda", 3: "tercera", 4: "cuarta", 5: "quinta", 6: "sexta",
                                   7: "séptima", 8: "octava"]

    private static func heading(_ direction: RoundaboutDirection) -> String {
        switch direction {
        case .straight: "recto"
        case .left: "a la izquierda"
        case .right: "a la derecha"
        case .slightLeft: "levemente a la izquierda"
        case .slightRight: "levemente a la derecha"
        case .sharpLeft: "muy a la izquierda"
        case .sharpRight: "muy a la derecha"
        case .uTurn: "dando toda la vuelta"
        }
    }

    private static func roundabout(_ direction: RoundaboutDirection?) -> String {
        switch direction {
        case .straight: "sigue recto"
        case .left: "toma la salida de la izquierda"
        case .right: "toma la salida de la derecha"
        case .slightLeft: "sal levemente a la izquierda"
        case .slightRight: "sal levemente a la derecha"
        case .sharpLeft: "toma la salida muy a la izquierda"
        case .sharpRight: "toma la salida muy a la derecha"
        case .uTurn: "da toda la vuelta"
        case nil: "toma tu salida"
        }
    }
}
