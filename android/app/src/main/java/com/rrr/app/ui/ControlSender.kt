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
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/** Compteurs et latences de diagnostic Android (§12.1) : aucune donnée saisie. */
data class ControlSenderDiagnostics(
    val submittedStates: Long = 0L,
    val sentStates: Long = 0L,
    val conflatedStates: Long = 0L,
    val gamepadButtonDowns: Long = 0L,
    val gamepadButtonUps: Long = 0L,
    val touchToSendP50Ms: Double? = null,
    val touchToSendP95Ms: Double? = null,
)

/**
 * Envoie chaque changement d'état au transport, applique la durée minimale d'appui (40 ms, §3.4),
 * fusionne selon §3.3, et renvoie le dernier état complet toutes les 50 ms (watchdog 250 ms côté PC).
 */
@Stable
class ControlSender(
    private val transport: Transport,
    private val scope: CoroutineScope,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    private val minPressDurationMs: Long = MinPressDurationFilter.MIN_PRESS_DURATION_MS,
) {
    private val minPressFilter = MinPressDurationFilter(
        minPressDurationMs = minPressDurationMs,
        nowMillis = nowMillis,
    )
    private val filterLock = Any()

    @Volatile
    private var latest: ConnectionInputState? = null
    private val _txCount = MutableStateFlow(0L)
    val txCount: StateFlow<Long> = _txCount.asStateFlow()
    private var txEvents = 0L
    private var lastTxNotificationMs = 0L

    // Diagnostics : compteurs agrégés + p50/p95 toucher → envoi (zéro donnée saisie).
    private val _diagnostics = MutableStateFlow(ControlSenderDiagnostics())
    val diagnostics: StateFlow<ControlSenderDiagnostics> = _diagnostics.asStateFlow()
    private val touchToSendLatency = LatencyStats()
    private val statsLock = Any()
    private var submittedStates = 0L
    private var sentStates = 0L
    private var conflatedStates = 0L
    private var gamepadButtonDowns = 0L
    private var gamepadButtonUps = 0L
    private var lastGamepadButtons: Set<GamepadButton> = emptySet()

    // File FIFO unique (§3.3) :
    // - Manette : fusion si buttons et dpad identiques ;
    // - Souris : fusion si buttons et molettes identiques ;
    // - Clavier / Texte Unicode : jamais fusionnés.
    private class QueuedItem(
        val state: ConnectionInputState,
        val submittedAtNanos: Long,
        val isSafetyRelease: Boolean = false,
    )

    private val queueLock = Any()
    private val queue = ArrayDeque<QueuedItem>()
    private val queueSignal = Channel<Unit>(Channel.CONFLATED)
    private val dueSignal = Channel<Unit>(Channel.CONFLATED)
    private val sendJob = scope.launch(Dispatchers.IO) {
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
    private val dueFlushJob = scope.launch(Dispatchers.IO) {
        while (currentCoroutineContext().isActive) {
            val delayMs = synchronized(filterLock) { minPressFilter.nextDueDelayMillis() }
            if (delayMs == null) {
                dueSignal.receive()
                continue
            }
            if (delayMs > 0L) {
                withTimeoutOrNull(delayMs) { dueSignal.receive() }
            }
            val dueStates = synchronized(filterLock) { minPressFilter.flushDue() }
            for (due in dueStates) {
                latest = due
                enqueue(due, submittedAtNanos = 0L, isSafetyRelease = false)
            }
        }
    }

    /** Annule proprement les coroutines internes (appelé quand le transport change). */
    fun close() {
        sendJob.cancel()
        dueFlushJob.cancel()
        queueSignal.close()
        dueSignal.close()
        synchronized(queueLock) { queue.clear() }
    }

    val isDemoMode: Boolean = transport is PlaceholderTransport

    fun submit(state: EmulationInputState) {
        val submittedAtNanos = System.nanoTime()
        txEvents++
        maybePublishTxCount()
        updateStats {
            submittedStates++
            if (state is EmulationInputState.Gamepad) {
                val previous = lastGamepadButtons
                gamepadButtonDowns += state.buttons.count { it !in previous }
                gamepadButtonUps += previous.count { it !in state.buttons }
                lastGamepadButtons = state.buttons
            }
        }
        val wireState = toConnection(state)
        val filtered = synchronized(filterLock) {
            minPressFilter.filter(wireState).toEmit
        }
        if (filtered.isNotEmpty()) {
            latest = filtered.last()
        }
        for (item in filtered) {
            enqueue(item, submittedAtNanos = submittedAtNanos, isSafetyRelease = false)
        }
        if (synchronized(filterLock) { minPressFilter.nextDueDelayMillis() != null }) {
            dueSignal.trySend(Unit)
        }
    }

    /**
     * Relâchement de sécurité (§3.4, §7.3) : contourne la durée minimale d'appui (arrière-plan,
     * perte de focus, fermeture d'écran, changement de mode clavier) et part immédiatement.
     */
    fun submitSafetyRelease(state: EmulationInputState) {
        val wireState = toConnection(state)
        val immediate = synchronized(filterLock) {
            minPressFilter.forceSafetyRelease(wireState)
        }
        latest = immediate
        updateStats {
            submittedStates++
            if (state is EmulationInputState.Gamepad) {
                val previous = lastGamepadButtons
                gamepadButtonUps += previous.count { it !in state.buttons }
                lastGamepadButtons = state.buttons
            }
        }
        enqueue(immediate, submittedAtNanos = 0L, isSafetyRelease = true)
        dueSignal.trySend(Unit)
    }

    /** Envoie une seule fois un caractère Unicode (non rejoué par la boucle 50 ms). */
    fun submitUnicode(text: String) {
        if (text.isEmpty()) return
        val submittedAtNanos = System.nanoTime()
        txEvents++
        maybePublishTxCount()
        updateStats { submittedStates++ }
        enqueue(UnicodeTextState(text), submittedAtNanos = submittedAtNanos, isSafetyRelease = false)
    }

    /**
     * Boucle historique de renvoi : la répétition périodique est désormais gérée côté transport
     * à partir du dernier état effectivement envoyé (§4.5). Conservée pour compatibilité d'appel
     * et pour rafraîchir périodiquement la notification de compteur UI.
     */
    suspend fun resendLoop() {
        while (currentCoroutineContext().isActive) {
            delay(RESEND_INTERVAL_MS)
            maybePublishTxCount()
            // Si le transport est un Placeholder/test sans boucle périodique interne, on ne
            // pollue pas la file : RrrSessionTransport gère la redondance UDP/RFCOMM.
        }
    }

    private fun enqueue(
        item: ConnectionInputState,
        submittedAtNanos: Long,
        isSafetyRelease: Boolean,
    ) {
        synchronized(queueLock) {
            if (!isSafetyRelease && queue.isNotEmpty()) {
                val tail = queue.last().state
                val canConflateMouse = item is MouseState &&
                    tail is MouseState &&
                    tail.buttons == item.buttons &&
                    tail.wheelVertical == item.wheelVertical &&
                    tail.wheelHorizontal == item.wheelHorizontal
                // §3.3 : manette fusionnée si boutons et D-pad identiques.
                val canConflateGamepad = item is GamepadState &&
                    tail is GamepadState &&
                    tail.buttons == item.buttons &&
                    tail.dpad == item.dpad
                if (canConflateMouse || canConflateGamepad) {
                    queue[queue.lastIndex] = QueuedItem(item, submittedAtNanos, isSafetyRelease = false)
                    updateStats { conflatedStates++ }
                    queueSignal.trySend(Unit)
                    return
                }
            }
            queue.addLast(QueuedItem(item, submittedAtNanos, isSafetyRelease))
        }
        queueSignal.trySend(Unit)
    }

    private fun maybePublishTxCount() {
        val current = txEvents
        if (current == _txCount.value) return
        val nowMs = nowMillis()
        if (nowMs - lastTxNotificationMs >= NOTIFY_INTERVAL_MS) {
            lastTxNotificationMs = nowMs
            _txCount.value = current
        }
    }

    private fun updateStats(change: () -> Unit) {
        synchronized(statsLock) {
            change()
            val lat = touchToSendLatency.snapshot()
            _diagnostics.value = ControlSenderDiagnostics(
                submittedStates = submittedStates,
                sentStates = sentStates,
                conflatedStates = conflatedStates,
                gamepadButtonDowns = gamepadButtonDowns,
                gamepadButtonUps = gamepadButtonUps,
                touchToSendP50Ms = lat.p50Ms,
                touchToSendP95Ms = lat.p95Ms,
            )
        }
    }

    private suspend fun sendIfConnected(queued: QueuedItem) {
        if (transport.state.value != ConnectionState.Connected) return
        try {
            transport.send(queued.state)
            if (queued.submittedAtNanos > 0L) {
                val elapsedMs = (System.nanoTime() - queued.submittedAtNanos) / 1_000_000.0
                touchToSendLatency.record(elapsedMs)
            }
            updateStats { sentStates++ }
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
