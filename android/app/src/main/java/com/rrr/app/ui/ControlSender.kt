package com.rrr.app.ui

import androidx.compose.runtime.Stable
import com.rrr.app.connection.ConnectionState
import com.rrr.app.connection.GamepadState
import com.rrr.app.connection.InputState as ConnectionInputState
import com.rrr.app.connection.KeyboardState
import com.rrr.app.connection.MouseState
import com.rrr.app.connection.PlaceholderTransport
import com.rrr.app.connection.Transport
import com.rrr.app.emulation.GamepadButton
import com.rrr.app.emulation.InputState as EmulationInputState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Envoie chaque changement d'état au transport, et renvoie le dernier état complet
 * toutes les 50 ms (protocole RRR : STATE toutes les 50 ms, watchdog 200 ms côté PC).
 *
 * Expose [isDemoMode] et [txCount] pour afficher un retour d'état réel à l'écran.
 */
@Stable
class ControlSender(
    private val transport: Transport,
    private val scope: CoroutineScope,
) {
    private var latest: EmulationInputState? = null
    private val _txCount = MutableStateFlow(0L)
    val txCount: StateFlow<Long> = _txCount.asStateFlow()

    val isDemoMode: Boolean = transport is PlaceholderTransport

    fun submit(state: EmulationInputState) {
        latest = state
        _txCount.value = _txCount.value + 1L
        scope.launch { sendIfConnected(toConnection(state)) }
    }

    suspend fun resendLoop() {
        while (currentCoroutineContext().isActive) {
            delay(RESEND_INTERVAL_MS)
            latest?.let { sendIfConnected(toConnection(it)) }
        }
    }

    private suspend fun sendIfConnected(input: ConnectionInputState) {
        if (transport.state.value != ConnectionState.Connected) return
        try {
            transport.send(input)
        } catch (exception: IllegalStateException) {
            if (transport.state.value == ConnectionState.Connected) throw exception
        }
    }

    companion object {
        const val RESEND_INTERVAL_MS = 50L

        internal fun toConnection(state: EmulationInputState): ConnectionInputState = when (state) {
            is EmulationInputState.Keyboard -> KeyboardState(
                modifiers = state.pressedKeys
                    .filter { it.isModifier }
                    .fold(0) { acc, k -> acc or k.modifierBit },
                usages = state.pressedKeys
                    .filter { !it.isModifier && it.usage in 0x04..0xdf }
                    .map { it.usage }
                    .distinct()
                    .sorted()
                    .take(32),
            )

            is EmulationInputState.Mouse -> MouseState(
                buttons = state.buttons.fold(0) { acc, b -> acc or b.hidBit } and 0x1f,
                x = state.cumulativeX.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt(),
                y = state.cumulativeY.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt(),
                wheelVertical = state.cumulativeWheelVertical
                    .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt(),
                wheelHorizontal = state.cumulativeWheelHorizontal
                    .coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt(),
            )

            // Convention protocole RRR (docs/protocole.md) et InputState emulation :
            // X négatif = gauche, Y négatif = haut ; dpad : 0 neutre, 1 haut .. 8 haut-gauche.
            is EmulationInputState.Gamepad -> GamepadState(
                buttons = state.buttons.fold(0) { acc, b -> acc or gamepadButtonBit(b) },
                dpad = gamepadDpad(state.buttons),
                leftX = (state.leftStick.x.coerceIn(-1f, 1f) * 32767f).toInt().toShort(),
                leftY = (state.leftStick.y.coerceIn(-1f, 1f) * 32767f).toInt().toShort(),
                rightX = (state.rightStick.x.coerceIn(-1f, 1f) * 32767f).toInt().toShort(),
                rightY = (state.rightStick.y.coerceIn(-1f, 1f) * 32767f).toInt().toShort(),
                leftTrigger = (state.leftTrigger * 255f).toInt().coerceIn(0, 255),
                rightTrigger = (state.rightTrigger * 255f).toInt().coerceIn(0, 255),
            )
        }

        private fun gamepadButtonBit(b: GamepadButton): Int = when (b) {
            GamepadButton.A -> 0x0001
            GamepadButton.B -> 0x0002
            GamepadButton.X -> 0x0004
            GamepadButton.Y -> 0x0008
            GamepadButton.LB -> 0x0010
            GamepadButton.RB -> 0x0020
            GamepadButton.BACK -> 0x0040
            GamepadButton.START -> 0x0080
            GamepadButton.LS -> 0x0100
            GamepadButton.RS -> 0x0200
            GamepadButton.GUIDE -> 0x0400
            else -> 0
        }

        /**
         * Encodage D-Pad conforme à docs/protocole.md :
         * 0 neutre, 1 haut, 2 haut-droite, 3 droite, 4 bas-droite,
         * 5 bas, 6 bas-gauche, 7 gauche, 8 haut-gauche.
         */
        private fun gamepadDpad(buttons: Set<GamepadButton>): Int {
            val up = GamepadButton.DPAD_UP in buttons
            val down = GamepadButton.DPAD_DOWN in buttons
            val left = GamepadButton.DPAD_LEFT in buttons
            val right = GamepadButton.DPAD_RIGHT in buttons
            return when {
                up && right -> 2
                up && left -> 8
                down && right -> 4
                down && left -> 6
                up -> 1
                right -> 3
                down -> 5
                left -> 7
                else -> 0
            }
        }
    }
}
