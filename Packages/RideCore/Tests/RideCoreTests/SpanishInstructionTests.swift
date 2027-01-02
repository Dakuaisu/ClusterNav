import Testing
@testable import RideCore

/// Apple's wording with invented names.
@Suite("Spanish instructions")
struct SpanishInstructionTests {
    typealias Cues = ManeuverClassifier.Cues

    private func cues(_ text: String) -> Cues { ManeuverClassifier.cues(text) }

    @Test(arguments: [
        ("Gira a la derecha por Calle del Molino", Cues(kind: .turn, side: .right)),
        ("Da vuelta a la izquierda por Calle del Molino", Cues(kind: .turn, side: .left)),
        ("Dobla a la izquierda hacia Calle 5", Cues(kind: .turn, side: .left)),
        ("Gira a la derecha para entrar en el aparcamiento", Cues(kind: .turn, side: .right)),
        ("Toma una curva abierta a la derecha por Calle del Molino", Cues(kind: .slight, side: .right)),
        ("Da una vuelta amplia a la izquierda", Cues(kind: .slight, side: .left)),
        ("Gira levemente a la derecha", Cues(kind: .slight, side: .right)),
        ("Toma una curva cerrada a la izquierda por Calle del Molino", Cues(kind: .sharp, side: .left)),
        ("Da una vuelta cerrada a la derecha", Cues(kind: .sharp, side: .right)),
        ("Mantente a la izquierda en Avenida del Puerto hacia Aeropuerto", Cues(kind: .keep, side: .left)),
        ("Mantente a la derecha para incorporarte a X-10", Cues(kind: .keep, side: .right)),
        ("Incorpórate a Autopista del Valle", Cues(kind: .merge)),
        ("Toma la salida para incorporarte a X-10 en dirección a Montes", Cues(kind: .merge)),
            ("Toma la salida 7-B de la izquierda por Avenida del Puerto", Cues(kind: .ramp, side: .left)),
            ("Toma la rampa de la derecha", Cues(kind: .ramp, side: .right)),
        ("Continúa por Avenida del Puerto", Cues(kind: .straight, continues: true)),
        ("Sigue recto", Cues(kind: .straight, continues: true)),
        ("Has llegado cerca de Avenida del Puerto", Cues(kind: .arrive)),
        ("Llegaste al destino", Cues(kind: .arrive)),
        ("Tu destino está a la derecha", Cues(kind: .arrive, side: .right)),
        ("Prepárate para girar a la derecha por Calle del Molino", Cues(kind: .turn, side: .right)),
        ("Prepárate para mantenerte a la izquierda", Cues(kind: .keep, side: .left)),
        ("Prepárate para tomar la salida 12", Cues(kind: .ramp)),
        ("Usa los dos carriles de la izquierda para girar a la izquierda por Avenida del Puerto", Cues(kind: .turn, side: .left)),
        ("Dirígete al norte por Calle de la Derecha", Cues(kind: .straight)),
        ("Entra en Autopista del Valle", Cues(kind: .merge)),
    ])
    func readsTheInstruction(_ text: String, _ expected: Cues) {
        #expect(cues(text) == expected)
    }

    @Test func readsRoundabouts() {
        for ring in ["rotonda", "glorieta", "redoma"] {
            for (word, exit) in [("primera", 1), ("segunda", 2), ("tercera", 3), ("cuarta", 4), ("séptima", 7), ("2ª", 2), ("2.ª", 2),
                                 ("1ra", 1), ("2da", 2), ("3ra", 3), ("4ta", 4), ("7ma", 7), ("8va", 8)] {
                #expect(cues("En la \(ring), toma la \(word) salida por Calle del Molino") == Cues(kind: .roundabout, exit: exit), "\(ring) \(word)")
                #expect(cues("En la \(ring), sal por la \(word) salida hacia Montes") == Cues(kind: .roundabout, exit: exit), "\(ring) \(word)")
            }
            #expect(cues("En la \(ring), continúa por Calle del Molino") == Cues(kind: .roundabout, continues: true))
            #expect(cues("Sal de la \(ring) por Calle del Molino").kind == .roundabout)
            #expect(cues("Entra en la \(ring) y toma la tercera salida") == Cues(kind: .roundabout, exit: 3))
        }
        #expect(cues("En la rotonda, gira a la derecha en dirección a Montes") == Cues(kind: .roundabout, side: .right))
        #expect(cues("En la glorieta, da vuelta a la izquierda hacia Montes") == Cues(kind: .roundabout, side: .left))
    }

    @Test(arguments: ["Realiza un cambio de sentido en Calle del Molino", "Haz un cambio de sentido", "Da vuelta en U en Calle del Molino",
                      "Vuelta en U", "Media vuelta", "Retorno", "Toma el retorno"])
    func readsUTurns(_ text: String) {
        #expect(cues(text) == Cues(kind: .uTurn))
    }

    @Test func namesOfRoadsAndPlacesAreNotInstructions() {
        #expect(cues("Gira a la derecha por Calle de la Izquierda") == Cues(kind: .turn, side: .right))
        #expect(cues("Gira a la izquierda por Avenida Glorieta del Sol") == Cues(kind: .turn, side: .left))
        #expect(cues("Mantente a la derecha hacia Retorno Norte") == Cues(kind: .keep, side: .right))
        #expect(cues("Continúa por Calle Salida Vieja") == Cues(kind: .straight, continues: true))
        #expect(cues("Gira a la derecha en Plaza de la Rotonda por Calle del Molino") == Cues(kind: .turn, side: .right))
        #expect(cues("Turn right onto Avenida Glorieta") == Cues(kind: .turn, side: .right))
        #expect(cues("Continue onto Calle Salida Vieja").kind == .straight)
    }

    @Test func derechoIsStraightOnAndDerechaIsRight() {
        #expect(cues("Sigue derecho por Calle del Molino") == Cues(kind: .straight, continues: true))
        #expect(cues("Gira a mano derecha") == Cues(kind: .turn, side: .right))
    }

    @Test(arguments: ["Gire à direita na Rua do Moinho", "Gira a destra in Via del Mulino", "Gira a la dreta per Carrer del Molí",
                      "Tournez à droite sur Rue du Moulin", "In 300 metres, turn right", ""])
    func otherLanguagesAreLeftAlone(_ text: String) {
        #expect(SpanishInstruction.cues(text) == nil)
    }

    @Test func findsTheRoad() {
        let roads = [
            ("Gira a la derecha por Calle del Molino", "Calle del Molino"),
            ("Toma la salida 3 por X-30 en dirección a Montes, X-31", "X-30 en dirección a Montes, X-31"),
            ("Mantente a la izquierda para incorporarte a X-10 hacia Montes", "X-10 hacia Montes"),
            ("Incorpórate a Autopista del Valle", "Autopista del Valle"),
            ("Gira a la derecha por la izquierda", nil),
            ("Toma la salida 12 en dirección a Villa por Montes", nil),
            ("Mantente a la derecha hacia Montes", nil), ("Gira a la derecha", nil), ("En la rotonda, sal por la segunda salida", nil),
            ("Turn right onto Calle por Hacer", "Calle por Hacer"),
        ]
        for (text, road) in roads { #expect(GuidanceEngine.road(text) == road, "\(text)") }
    }

    @Test func aSpanishRouteIsGuidedLikeTheEnglishOne() throws {
        func maneuvers(_ route: PlannedRoute) throws -> [GuidanceEngine.PlannedManeuver] {
            try #require(GuidanceEngine(route: route, session: SessionID(), generation: RouteGeneration(0),
                                        configuration: GuidanceEngineConfiguration(drivingSide: .right))).maneuvers
        }
        var city = cityRoute
        for (i, text) in ["", "Gira a la derecha por First Cross", "Da vuelta a la izquierda por Second Main", "Has llegado al destino"].enumerated() {
            city.steps[i].instructions = text
        }
        #expect(try maneuvers(city) == maneuvers(cityRoute))
        for sweep in [90.0, 180, 270] {
            let english = roundaboutRoute(radius: 40, sweep: sweep, drivingSide: .right)
            let spanish = roundaboutRoute(radius: 40, sweep: sweep, instructions: "En la redoma, toma la segunda salida por Exit Road", drivingSide: .right)
            #expect(try maneuvers(spanish) == maneuvers(english), "\(sweep)")
        }
    }
}
