package com.rrr.app.emulation

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Comportement réel du levier d'une manette arcade (stick de combat) :
 * - le levier est numérique : un microswitch se ferme dès que le bras sort de sa zone morte ;
 * - la porte octogonale donne 8 directions franches (N, NE, E, SE, S, SW, W, NW) ;
 * - une direction cardinale envoie un axe plein (1.0), une diagonale envoie (0.707, 0.707) ;
 * - le levier alimente en même temps la croix directionnelle et le stick gauche, comme
 *   un stick arcade XInput / DualShock 4 réel.
 */
object ArcadeStick {
    /** Déflection minimale (0..1) pour qu'un microswitch s'enclenche. */
    const val ENGAGE_THRESHOLD = 0.38f

    private const val DIAGONAL = 0.70710677f

    /** Convertit la position brute du doigt (-1..1) en direction numérique du levier. */
    fun hold(rawX: Float, rawY: Float): Stick {
        val x = rawX.coerceIn(-1f, 1f)
        val y = rawY.coerceIn(-1f, 1f)
        if (hypot(x, y) < ENGAGE_THRESHOLD) return Stick.CENTER
        return when (octantOf(x, y)) {
            0 -> Stick(1f, 0f)
            1 -> Stick(DIAGONAL, DIAGONAL)
            2 -> Stick(0f, 1f)
            3 -> Stick(-DIAGONAL, DIAGONAL)
            4 -> Stick(-1f, 0f)
            5 -> Stick(-DIAGONAL, -DIAGONAL)
            6 -> Stick(0f, -1f)
            7 -> Stick(DIAGONAL, -DIAGONAL)
            else -> Stick.CENTER
        }
    }

    /**
     * Secteur de 45° de la porte octogonale : 0 = E, 1 = SE, 2 = S, 3 = SO,
     * 4 = O, 5 = NO, 6 = N, 7 = NE. -1 si le levier est au repos.
     */
    fun octantOf(x: Float, y: Float): Int {
        if (x == 0f && y == 0f) return -1
        val sector = (atan2(y.toDouble(), x.toDouble()) / (PI / 4.0)).roundToInt()
        return ((sector % 8) + 8) % 8
    }

    /** Valeur de croix directionnelle du protocole RRR (0 repos, 1 haut, 2 haut-droite, ...). */
    fun dpad(direction: Stick): Int {
        val up = direction.y <= -0.5f
        val down = direction.y >= 0.5f
        val left = direction.x <= -0.5f
        val right = direction.x >= 0.5f
        return when {
            up && right -> 2
            down && right -> 4
            down && left -> 6
            up && left -> 8
            up -> 1
            right -> 3
            down -> 5
            left -> 7
            else -> 0
        }
    }

    /** Boutons de croix à maintenir pour une valeur `dpad` du protocole. */
    fun dpadButtons(dpad: Int): Set<GamepadButton> = when (dpad) {
        1 -> setOf(GamepadButton.DPAD_UP)
        2 -> setOf(GamepadButton.DPAD_UP, GamepadButton.DPAD_RIGHT)
        3 -> setOf(GamepadButton.DPAD_RIGHT)
        4 -> setOf(GamepadButton.DPAD_DOWN, GamepadButton.DPAD_RIGHT)
        5 -> setOf(GamepadButton.DPAD_DOWN)
        6 -> setOf(GamepadButton.DPAD_DOWN, GamepadButton.DPAD_LEFT)
        7 -> setOf(GamepadButton.DPAD_LEFT)
        8 -> setOf(GamepadButton.DPAD_UP, GamepadButton.DPAD_LEFT)
        else -> emptySet()
    }
}
