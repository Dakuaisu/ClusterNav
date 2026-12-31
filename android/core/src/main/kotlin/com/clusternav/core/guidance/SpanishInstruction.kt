package com.clusternav.core.guidance

import java.text.Normalizer
import java.util.Locale

internal object SpanishInstruction {
    private val openings = setOf(
        "baja", "cambio", "continua", "da", "dirigete", "dobla", "en", "entra", "gira", "giro", "has", "haz",
        "incorporate", "llegaste", "mantente", "media", "realiza", "retorno", "sal", "sigue", "toma", "tu", "vuelta"
    )
    private val infinitives = mapOf(
        "girar" to "gira", "doblar" to "dobla", "dar" to "da", "tomar" to "toma", "salir" to "sal",
        "mantenerte" to "mantente", "continuar" to "continua", "seguir" to "sigue", "incorporarte" to "incorporate",
        "hacer" to "haz", "realizar" to "realiza", "entrar" to "entra"
    )
    private val ordinals = mapOf(
        "primera" to 1, "segunda" to 2, "tercera" to 3, "cuarta" to 4,
        "quinta" to 5, "sexta" to 6, "septima" to 7, "octava" to 8
    )

    private val prepRegex = Regex("^\\s*(?:preparate|usa (?:el|los|la|las) .*?) para (\\w+)")
    private val firstWordRegex = Regex("^\\s*(\\w+)")
    private val tailRegex = Regex(" ((por|hacia)(?! la (derecha|izquierda|\\S+ salida)\\b)|para|cerca de|en(?! (u|la (rotonda|glorieta|redoma))\\b)) .*")
    private val sideRegex = Regex("\\b(?:a|de|por|hacia) (?:la|mano) (derecha|izquierda)\\b")
    private val onwardRegex = Regex("\\b(continua|sigue|recto|derecho)\\b")
    private val uTurnRegex = Regex("\\b(cambio de sentido|media vuelta|(vuelta|giro) en u)\\b|^\\s*(\\w+ (un|el) )?retorno\\b")
    private val roundaboutRegex = Regex("\\b(rotonda|glorieta|redoma)\\b")
    private val arriveRegex = Regex("\\bdestino\\b|^\\s*(has llegado|llegaste)\\b")
    private val keepRegex = Regex("\\bmantente\\b")
    private val mergeRegex = Regex("\\bincorpora(te|rte) a\\b|^\\s*entra (a|en) (?!(u|la (rotonda|glorieta|redoma)))")
    private val rampRegex = Regex("\\bsalida\\b|^\\s*(sal|baja) del\\b")
    private val sharpRegex = Regex("\\bcerrad[ao]\\b")
    private val slightRegex = Regex("\\b(abierta|amplia|levemente|ligeramente)\\b")
    private val turnRegex = Regex("\\b(gira|dobla|vuelta|curva)\\b")
    private val dirigeteRegex = Regex("^\\s*dirigete\\b")
    private val exitRegex = Regex("(\\w+|\\d\\.?(?:[aª]|ra|da|ta|ma|va)) salida\\b")
    private val numericExitRegex = Regex("(\\d)\\.?(?:[aª]|ra|da|ta|ma|va)")
    private val roadMarkerRegex = Regex(" (por(?! la (derecha|izquierda|\\S+ salida)\\b)|hacia|en direcci[oó]n a) |\\bincorp[oó]ra(te|rte) a ", RegexOption.IGNORE_CASE)
    private val roadKeepRegex = Regex("por |incorp", RegexOption.IGNORE_CASE)
    private val diacriticRegex = Regex("\\p{InCombiningDiacriticalMarks}+")

    private fun fold(text: String): String =
        diacriticRegex.replace(Normalizer.normalize(text, Normalizer.Form.NFD), "").lowercase(Locale.ROOT)

    fun cues(instructions: String): ManeuverClassifier.Cues? {
        var whole = fold(instructions)
        val prep = prepRegex.find(whole)
        if (prep != null) {
            val form = infinitives[prep.groupValues[1]]
            if (form != null) whole = form + whole.substring(prep.range.last + 1)
        }
        val first = firstWordRegex.find(whole)?.groupValues?.get(1) ?: return null
        if (first !in openings) return null

        val text = tailRegex.replace(whole, "")
        val sides = sideRegex.findAll(text).map { it.groupValues[1] }.toSet()
        val onward = onwardRegex.containsMatchIn(text)
        val side = if (sides.size == 1) {
            if ("izquierda" in sides) ManeuverClassifier.Side.LEFT else ManeuverClassifier.Side.RIGHT
        } else {
            null
        }
        val kind = when {
            uTurnRegex.containsMatchIn(text) -> ManeuverClassifier.Kind.U_TURN
            roundaboutRegex.containsMatchIn(text) -> ManeuverClassifier.Kind.ROUNDABOUT
            arriveRegex.containsMatchIn(text) -> ManeuverClassifier.Kind.ARRIVE
            keepRegex.containsMatchIn(text) -> ManeuverClassifier.Kind.KEEP
            mergeRegex.containsMatchIn(whole) -> ManeuverClassifier.Kind.MERGE
            rampRegex.containsMatchIn(text) -> ManeuverClassifier.Kind.RAMP
            sharpRegex.containsMatchIn(text) -> ManeuverClassifier.Kind.SHARP
            slightRegex.containsMatchIn(text) -> ManeuverClassifier.Kind.SLIGHT
            turnRegex.containsMatchIn(text) -> ManeuverClassifier.Kind.TURN
            onward || dirigeteRegex.containsMatchIn(text) -> ManeuverClassifier.Kind.STRAIGHT
            else -> null
        }
        if (side == null && kind != null && kind in setOf(
                ManeuverClassifier.Kind.TURN,
                ManeuverClassifier.Kind.SLIGHT,
                ManeuverClassifier.Kind.SHARP,
                ManeuverClassifier.Kind.KEEP
            )
        ) {
            return null
        }
        val exitMatch = exitRegex.find(text)?.groupValues?.get(1)
        val exit = exitMatch?.let { word ->
            ordinals[word] ?: numericExitRegex.matchEntire(word)?.groupValues?.get(1)?.toIntOrNull()
        }
        return ManeuverClassifier.Cues(kind = kind, side = side, continues = onward, exit = exit)
    }

    fun road(instructions: String): String? {
        val marker = roadMarkerRegex.find(instructions) ?: return null
        if (!roadKeepRegex.containsMatchIn(marker.value)) return null
        val name = instructions.substring(marker.range.last + 1).trim()
        return name.ifEmpty { null }
    }
}
