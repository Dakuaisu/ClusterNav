import Foundation

/// Apple's Spanish instructions, in the wording of Spain ("gira", "rotonda") and of Latin America
/// ("da vuelta", "glorieta"), and a few words other apps and riders use.
enum SpanishInstruction {
    /// No English instruction begins with one of these.
    private static let openings: Set<String> = [
        "baja", "cambio", "continua", "da", "dirigete", "dobla", "en", "entra", "gira", "giro", "has", "haz", "incorporate", "llegaste",
        "mantente", "media", "realiza", "retorno", "sal", "sigue", "toma", "tu", "vuelta",
    ]
    /// "Prepárate para girar": the instruction itself follows in another form.
    private static let infinitives = ["girar": "gira", "doblar": "dobla", "dar": "da", "tomar": "toma", "salir": "sal", "mantenerte": "mantente",
                                      "continuar": "continua", "seguir": "sigue", "incorporarte": "incorporate", "hacer": "haz",
                                      "realizar": "realiza", "entrar": "entra"]
    private static let ordinals = ["primera": 1, "segunda": 2, "tercera": 3, "cuarta": 4, "quinta": 5, "sexta": 6,
                                   "septima": 7, "octava": 8]

    /// Nil when the instruction isn't Spanish.
    static func cues(_ instructions: String) -> ManeuverClassifier.Cues? {
        var whole = instructions.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: Locale(identifier: "en_US_POSIX"))
        if let start = whole.prefixMatch(of: /\s*(?:preparate|usa (?:el|los|la|las) .*?) para (\w+)/), let form = infinitives[String(start.1)] {
            whole = form + whole[start.range.upperBound...]
        }
        guard let first = whole.prefixMatch(of: /\s*(\w+)/), openings.contains(String(first.1)) else { return nil }
        // Names of roads and places come last and can contain any of the words looked for.
        let text = whole.replacing(/\ ((por|hacia)(?! la (derecha|izquierda|\S+ salida)\b)|para|cerca de|en(?! (u|la (rotonda|glorieta|redoma))\b)) .*/, with: "")
        let sides = Set(text.matches(of: /\b(?:a|de|por|hacia) (?:la|mano) (derecha|izquierda)\b/).map(\.1))
        let onward = text.contains(/\b(continua|sigue|recto|derecho)\b/)

        var cues = ManeuverClassifier.Cues()
        cues.side = sides.count == 1 ? (sides.contains("izquierda") ? .left : .right) : nil
        cues.continues = onward
        cues.kind = if text.contains(/\b(cambio de sentido|media vuelta|(vuelta|giro) en u)\b|^\s*(\w+ (un|el) )?retorno\b/) {
            .uTurn
        } else if text.contains(/\b(rotonda|glorieta|redoma)\b/) {
            .roundabout
        } else if text.contains(/\bdestino\b|^\s*(has llegado|llegaste)\b/) {
            .arrive
        } else if text.contains(/\bmantente\b/) {
            .keep
        } else if whole.contains(/\bincorpora(te|rte) a\b|^\s*entra (a|en) (?!(u|la (rotonda|glorieta|redoma)))/) {
            .merge
        } else if text.contains(/\b(salida|rampa)\b|^\s*(sal|baja) del\b/) {
            .ramp
        } else if text.contains(/\bcerrad[ao]\b/) {
            .sharp
        } else if text.contains(/\b(abierta|amplia|levemente|ligeramente)\b/) {
            .slight
        } else if text.contains(/\b(gira|dobla|vuelta|curva)\b/) {
            .turn
        } else {
            onward || text.contains(/^\s*dirigete\b/) ? .straight : nil
        }
        // "Gira" is Italian and Catalan too, but then the word for the side is another one.
        if cues.side == nil, let kind = cues.kind, [.turn, .slight, .sharp, .keep].contains(kind) { return nil }
        if let exit = text.firstMatch(of: /(\w+|\d\.[aª]) salida\b/)?.1 {
            cues.exit = ordinals[String(exit)] ?? exit.wholeMatch(of: /(\d)\.?(?:[aª]|ra|da|ta|ma|va)/).flatMap { Int($0.1) }
        }
        return cues
    }

    /// "Calle Mayor en dirección a Soria" in "Gira a la derecha por Calle Mayor en dirección a Soria".
    static func road(_ instructions: String) -> String? {
        let options: String.CompareOptions = [.regularExpression, .caseInsensitive]
        guard let marker = instructions.range(of: #" (por(?! la (derecha|izquierda|\S+ salida)\b)|hacia|en direcci[oó]n a) |\bincorp[oó]ra(te|rte) a "#, options: options),
              instructions[marker].range(of: "por |incorp", options: options) != nil else { return nil }
        let name = instructions[marker.upperBound...].trimmingCharacters(in: .whitespaces)
        return name.isEmpty ? nil : name
    }
}
