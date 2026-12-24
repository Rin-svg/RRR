package com.rrr.app.emulation

import com.rrr.app.compatibility.Device
import kotlin.math.sqrt

/**
 * État complet du périphérique. Un paquet perdu est corrigé par le paquet suivant.
 */
sealed interface InputState {

    data class Keyboard(
        val pressedKeys: Set<KeyboardKey> = emptySet(),
    ) : InputState

    data class Mouse(
        val buttons: Set<MouseButton> = emptySet(),
        val deltaX: Int = 0,
        val deltaY: Int = 0,
        val wheel: Int = 0,
        val horizontalWheel: Int = 0,
        /** Position cumulée depuis le début de la session : le mouvement perdu est rattrapé. */
        val cumulativeX: Long = 0,
        val cumulativeY: Long = 0,
        /** Molettes cumulées depuis le début de la session (protocole RRR STATE). */
        val cumulativeWheelVertical: Long = 0,
        val cumulativeWheelHorizontal: Long = 0,
    ) : InputState

    data class Gamepad(
        val buttons: Set<GamepadButton> = emptySet(),
        val leftStick: Stick = Stick.CENTER,
        val rightStick: Stick = Stick.CENTER,
        val leftTrigger: Float = 0f,
        val rightTrigger: Float = 0f,
    ) : InputState
}

/** Stick normalisé : x vers la droite, y vers le bas, longueur bornée à 1. */
data class Stick(val x: Float, val y: Float) {
    companion object {
        val CENTER = Stick(0f, 0f)

        fun of(x: Float, y: Float): Stick {
            val cx = x.coerceIn(-1f, 1f)
            val cy = y.coerceIn(-1f, 1f)
            val length = sqrt(cx * cx + cy * cy)
            return if (length > 1f) Stick(cx / length, cy / length) else Stick(cx, cy)
        }
    }
}

/** Contrat de départ (README). */
interface InputEmulator<E> {
    val device: Device
    fun apply(event: E): InputState
    fun releaseAll(): InputState
}
