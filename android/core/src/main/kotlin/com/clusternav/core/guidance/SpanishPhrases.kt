package com.clusternav.core.guidance

import com.clusternav.core.domain.GuidanceStep
import com.clusternav.core.protocol.Maneuver
import com.clusternav.core.protocol.RoundaboutDirection

internal object SpanishPhrases {
    private val ordinals = mapOf(
        1 to "primera", 2 to "segunda", 3 to "tercera", 4 to "cuarta",
        5 to "quinta", 6 to "sexta", 7 to "séptima", 8 to "octava"
    )

    fun phrase(step: GuidanceStep, road: String?): String {
        val along = road?.let { " por $it" } ?: ""
        return when (step.maneuver) {
            Maneuver.TURN_LEFT -> "gira a la izquierda$along"
            Maneuver.TURN_RIGHT -> "gira a la derecha$along"
            Maneuver.SLIGHT_LEFT -> "gira levemente a la izquierda$along"
            Maneuver.SLIGHT_RIGHT -> "gira levemente a la derecha$along"
            Maneuver.SHARP_LEFT -> "haz un giro cerrado a la izquierda$along"
            Maneuver.SHARP_RIGHT -> "haz un giro cerrado a la derecha$along"
            Maneuver.KEEP_LEFT -> "mantente a la izquierda$along"
            Maneuver.KEEP_RIGHT -> "mantente a la derecha$along"
            Maneuver.FORK_LEFT -> "mantente a la izquierda en la bifurcación$along"
            Maneuver.FORK_RIGHT -> "mantente a la derecha en la bifurcación$along"
            Maneuver.RAMP_LEFT -> "toma la salida de la izquierda$along"
            Maneuver.RAMP_RIGHT -> "toma la salida de la derecha$along"
            Maneuver.MERGE -> "incorpórate a ${road ?: "la vía"}"
            Maneuver.U_TURN_LEFT, Maneuver.U_TURN_RIGHT -> "haz un giro en U"
            Maneuver.ROUNDABOUT_CLOCKWISE, Maneuver.ROUNDABOUT_COUNTER_CLOCKWISE -> {
                val word = step.roundaboutExit?.let { ordinals[it] }
                val exit = if (word != null) {
                    "toma la $word salida" + (step.roundaboutDirection?.let { ", ${heading(it)}" } ?: "")
                } else {
                    roundabout(step.roundaboutDirection)
                }
                "en la rotonda, $exit" + (road?.let { ", por $it" } ?: "")
            }
            Maneuver.FERRY -> "toma el ferri"
            Maneuver.FERRY_TRAIN -> "toma el tren lanzadera"
            Maneuver.ARRIVAL -> "llegarás a tu destino"
            Maneuver.STRAIGHT -> "continúa recto$along"
            Maneuver.UNSUPPORTED -> "sigue la ruta"
        }
    }

    private fun heading(direction: RoundaboutDirection): String = when (direction) {
        RoundaboutDirection.STRAIGHT -> "recto"
        RoundaboutDirection.LEFT -> "a la izquierda"
        RoundaboutDirection.RIGHT -> "a la derecha"
        RoundaboutDirection.SLIGHT_LEFT -> "levemente a la izquierda"
        RoundaboutDirection.SLIGHT_RIGHT -> "levemente a la derecha"
        RoundaboutDirection.SHARP_LEFT -> "muy a la izquierda"
        RoundaboutDirection.SHARP_RIGHT -> "muy a la derecha"
        RoundaboutDirection.U_TURN -> "dando toda la vuelta"
    }

    private fun roundabout(direction: RoundaboutDirection?): String = when (direction) {
        RoundaboutDirection.STRAIGHT -> "sigue recto"
        RoundaboutDirection.LEFT -> "toma la salida de la izquierda"
        RoundaboutDirection.RIGHT -> "toma la salida de la derecha"
        RoundaboutDirection.SLIGHT_LEFT -> "sal levemente a la izquierda"
        RoundaboutDirection.SLIGHT_RIGHT -> "sal levemente a la derecha"
        RoundaboutDirection.SHARP_LEFT -> "toma la salida muy a la izquierda"
        RoundaboutDirection.SHARP_RIGHT -> "toma la salida muy a la derecha"
        RoundaboutDirection.U_TURN -> "da toda la vuelta"
        null -> "toma tu salida"
    }
}
