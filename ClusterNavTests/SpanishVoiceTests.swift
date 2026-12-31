import Foundation
import RideCore
import Testing
@testable import ClusterNav

/// With a Spanish voice nothing may be spoken in English.
@MainActor
struct SpanishVoiceTests {
    let h = RideHarness()

    init() { h.speech.language = .spanish }

    private func option(_ seconds: Double, tolls: Bool) -> RouteOption {
        RouteOption(id: 0, name: "", distanceMetres: 9_000, expectedSeconds: seconds, hasTolls: tolls, hasHighways: false)
    }

    @Test func aRideIsSpokenInTheVoicesLanguage() {
        h.startRide()
        h.emit(metres: 300)
        h.speech.finish()
        h.model.repeatInstruction()
        h.speech.finish()
        h.emit(metres: 40)
        h.speech.finish()
        h.emit(.rerouting)
        h.speech.finish()
        h.emit(.arrived)
        #expect(h.speech.texts == ["En 300 metros, gira a la izquierda.", "En 300 metros, gira a la izquierda.", "Ahora, gira a la izquierda.",
                                   "Recalculando la ruta.", "Has llegado a tu destino."])
    }

    @Test func aVoiceChosenDuringTheRideIsFollowedAtOnce() {
        h.startRide()
        h.emit(metres: 300)
        h.speech.finish()
        h.speech.language = .english
        h.emit(metres: 40)
        #expect(h.speech.texts == ["En 300 metros, gira a la izquierda.", "Now, turn left."])
    }

    @Test func bendsAndFasterRoutesAreSpokenToo() {
        h.startRide()
        h.spy.sharpBend = SharpBend(isLeft: true, isHairpin: true, distanceMetres: 90, isHeavy: true, along: 500)
        h.emit(metres: 2_000)
        #expect(h.speech.texts.last == "Curva muy cerrada a la izquierda.")
        h.speech.finish()
        h.spy.sharpBend = nil
        h.timers.advance(by: .seconds(299))
        h.emit(metres: 2_000)
        h.wait(1)
        h.speech.finish()
        let offer = FasterRouteOffer(handle: PreparedRouteHandle(id: UUID()), option: option(300, tolls: true), savedSeconds: 360, forkAlong: 5_000)
        h.spy.checks.last?.answer(RouteCheck(offer: offer))
        #expect(h.speech.texts.last == "Hay una ruta más rápida. Ahorra unos 6 minutos. Tiene peajes. Cambiaremos pronto, a menos que canceles.")
    }

    @Test func theLockScreenAnswersInSpanishAndSiriInEnglish() {
        h.startRide(stop: h.fuel)
        h.emit(metres: 2_000)
        #expect(h.model.blockRoadByVoice().spanish == "Ahora no puedo buscar un desvío.")
        h.wait()
        h.model.skipFromLockScreen(stop: h.model.ride?.itinerary.stop?.id.uuidString ?? "")
        #expect(h.speech.texts.last == "Saltando Fuel. Buscando una ruta a Office.")
        h.spy.pendingRoute?(.success(h.spy.options))
        #expect(h.model.skipStopByVoice() == SpokenLine("There's no stop left to skip.", "No queda ninguna parada por saltar."))
    }

    @Test func theRehearsalAndTheSampleUseTheVoicesLanguage() {
        h.model.setSimulationMode(true)
        h.model.propose(h.office, label: "Office")
        h.model.confirmDestination(label: "Office", saveAsFavourite: false)
        h.model.hearRehearsalCue(h.model.rehearsalSteps[1])
        #expect(h.speech.texts.last == "En 400 metros, gira a la izquierda por First Cross.")
        h.model.testVoice(VoicePickerView.sample)
        #expect(h.speech.texts.last == "En 300 metros, gira a la izquierda por Calle Mayor.")
    }

    @Test func groupNewsHasBothLanguages() {
        for kind in [GroupMessage.Note.fuel, .wait, .goOn, .pullOver, .allGood, .help] {
            #expect(GroupRide.label(kind) != GroupRide.label(kind, in: .spanish))
        }
        #expect(GroupRide.called("", in: .spanish) == "Alguien del grupo" && GroupRide.called("Ana", in: .spanish) == "Ana")
        let north = RouteApproach(metres: 100, bearing: 350), west = RouteApproach(metres: 100, bearing: 315)
        #expect(north.compass(in: .spanish) == "norte" && west.compass(in: .spanish) == "noroeste" && west.compass == "north-west")
    }
}
