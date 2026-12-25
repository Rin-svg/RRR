package com.rrr.app.ui

import androidx.compose.runtime.Stable
import com.rrr.app.connection.ConnectionState
import com.rrr.app.connection.GamepadState
import com.rrr.app.connection.InputState as ConnectionInputState
import com.rrr.app.connection.KeyboardState
import com.rrr.app.connection.MouseState
import com.rrr.app.connection.PlaceholderTransport
import com.rrr.app.connection.Transport
import com.rrr.app.connection.UnicodeTextState
import com.rrr.app.emulation.GamepadButton
import com.rrr.app.emulation.InputState as EmulationInputState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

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
    private var txEvents = 0L
    private var lastTxNotificationMs = 0L

    // File FIFO avec fusion (conflation) des mouvements souris purs consécutifs :
    // aucun retard cumulé si le réseau ralentit, tout en préservant strictement
    // l'ordre des transitions discrètes (boutons, molette, clavier, Unicode).
    private val queueLock = Any()
    private val queue = ArrayDeque<ConnectionInputState>()
    private val queueSignal = Channel<Unit>(Channel.CONFLATED)

    init {
        scope.launch(Dispatchers.IO) {
            while (currentCoroutineContext().isActive) {
                queueSignal.receive()
                while (true) {
                    val next = synchronized(queueLock) {
                        if (queue.isEmpty()) null else queue.removeFirst()
                    } ?: break
                    sendIfConnected(next)
                }
            }
        }
    }

    val isDemoMode: Boolean = transport is PlaceholderTransport

    fun submit(state: EmulationInputState) {
        latest = state
        txEvents++
        maybePublishTxCount()
        enqueue(toConnection(state))
    }

    /** Envoie une seule fois un caractère Unicode (non rejoué par la boucle 50 ms). */
    fun submitUnicode(text: String) {
        if (text.isEmpty()) return
        txEvents++
        maybePublishTxCount()
        enqueue(UnicodeTextState(text))
    }

    suspend fun resendLoop() {
        while (currentCoroutineContext().isActive) {
            delay(RESEND_INTERVAL_MS)
            maybePublishTxCount()
            latest?.let { enqueue(toConnection(it)) }
        }
    }

    private fun enqueue(item: ConnectionInputState) {
        synchronized(queueLock) {
            if (queue.isNotEmpty()) {
                val tail = queue.last()
                val canConflateMouse = item is MouseState &&
                    tail is MouseState &&
                    tail.buttons == item.buttons &&
                    tail.wheelVertical == item.wheelVertical &&
                    tail.wheelHorizontal == item.wheelHorizontal
                val canConflateGamepad = item is GamepadState &&
                    tail is GamepadState &&
                    tail.buttons == item.buttons &&
                    tail.dpad == item.dpad
                if (canConflateMouse || canConflateGamepad) {
                    queue[queue.lastIndex] = item
                    queueSignal.trySend(Unit)
                    return
                }
            }
            queue.addLast(item)
        }
        queueSignal.trySend(Unit)
    }

    private fun maybePublishTxCount() {
        val current = txEvents
        if (current == _txCount.value) return
        val nowMs = System.nanoTime() / 1_000_000L
        if (nowMs - lastTxNotificationMs >= NOTIFY_INTERVAL_MS) {
            lastTxNotificationMs = nowMs
            _txCount.value = current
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
        private const val NOTIFY_INTERVAL_MS = 250L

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
                // Le protocole transporte des cumuls 32 bits : on enveloppe (mod 2^32)
                // plutôt que de saturer, afin que le delta signé calculé côté PC reste exact
                // même après un très grand nombre de mouvements.
                x = wrapToInt32(state.cumulativeX),
                y = wrapToInt32(state.cumulativeY),
                wheelVertical = wrapToInt32(state.cumulativeWheelVertical),
                wheelHorizontal = wrapToInt32(state.cumulativeWheelHorizontal),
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
                leftTrigger = (state.leftTrigger * 255f).roundToInt().coerceIn(0, 255),
                rightTrigger = (state.rightTrigger * 255f).roundToInt().coerceIn(0, 255),
            )
        }

        private fun wrapToInt32(value: Long): Int = (value and 0xffff_ffffL).toInt()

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
            GamepadButton.TOUCHPAD -> 0x0800
            GamepadButton.MUTE -> 0x1000
            GamepadButton.SHARE -> 0x2000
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
