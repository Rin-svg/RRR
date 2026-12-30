package com.rrr.app.connection.protocol

import com.rrr.app.connection.ConnectionState
import com.rrr.app.connection.ConnectionStateMachine
import com.rrr.app.connection.Device
import com.rrr.app.connection.GamepadState
import com.rrr.app.connection.InputState
import com.rrr.app.connection.KeyboardState
import com.rrr.app.connection.MouseState
import com.rrr.app.connection.UnicodeTextState
import com.rrr.app.connection.PairingCodeReceiver
import com.rrr.app.connection.RrrError
import com.rrr.app.connection.RrrErrorCode
import com.rrr.app.connection.Target
import com.rrr.app.connection.Transport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Completes HELLO/PAIR and returns a fresh phone-side session only after mutual key confirmation.
 * The implementation must not reuse a session ID, PRK, or cipher after reconnecting.
 */
fun interface SecureRrrSessionFactory {
    suspend fun establish(
        target: Target,
        requestPairingCode: suspend () -> CharArray,
    ): EstablishedRrrSession
}

data class EstablishedRrrSession(
    val channel: RrrFrameChannel,
    val cipher: RrrSessionCipher,
    val ignoredHandshakeFrames: List<ByteArray> = emptyList(),
) {
    init {
        require(cipher.role == SessionRole.PHONE) {
            "Android RRR transports require phone-side session keys"
        }
    }
}

data class RrrSessionPolicy(
    val connectionAttemptTimeoutMillis: Long = 90_000,
    val openRetryDelaysMillis: List<Int> = listOf(500, 1000, 2000),
    val openFinalTimeoutMillis: Int = 2000,
    val stateIntervalMillis: Long = 50,
    val pingIntervalMillis: Long = 1000,
    val peerTimeoutMillis: Long = 3500,
    val reconnectDelaysMillis: List<Long> = listOf(500, 1000, 2000),
    val releaseTimeoutMillis: Long = 250,
    /**
     * Keepalive du canal stream (RFCOMM) : un PING n'est envoyé qu'après cette durée sans
     * aucune trame dans les deux sens. Le jeu envoie déjà des états bien plus souvent, seuls
     * le repos sont protégés ainsi contre la veille de l'adaptateur Bluetooth (Android ou PC).
     * La cadence [pingIntervalMillis] reste appliquée telle quelle en Wi-Fi et en USB.
     */
    val rfcommIdleKeepaliveMillis: Long = 2_000,
    /**
     * Cadence d'envoi des mouvements souris cumulés sur le canal stream (RFCOMM Bluetooth) :
     * 8 ms (~120 Hz) avec flush immédiat des clics/molettes. Wi-Fi et USB inchangés.
     */
    val rfcommMouseMoveIntervalMillis: Long = 8,
    /**
     * §4.5 : en UDP, après un nouvel appui, renvoi du dernier état envoyé à +10 et +20 ms
     * (avec un nouveau numéro de séquence) seulement si la file est vide.
     */
    val udpPressResendDelaysMillis: List<Long> = listOf(10L, 20L),
    /**
     * §4.4 : en UDP, un texte Unicode est scellé une seule fois puis envoyé à l'identique
     * à 0, 5 et 15 ms, sans rien intercaler.
     */
    val unicodeResendDelaysMillis: List<Long> = listOf(0L, 5L, 15L),
    /**
     * §7.2 : en RFCOMM, tant qu'une entrée est maintenue, renvoi du dernier état toutes les
     * 250 ms (le veilleur compagnon relâche après 1 s si maintenu, 5 s au repos).
     */
    val rfcommHeldResendIntervalMillis: Long = 250L,
    /**
     * §7.3 : au-delà de 500 ms sans battement de l'interface (UI figée), le transport envoie
     * l'état neutre et cesse les renvois.
     */
    val uiHeartbeatTimeoutMillis: Long = 500L,
) {
    init {
        require(connectionAttemptTimeoutMillis > 0)
        require(openRetryDelaysMillis.all { it > 0 })
        require(openFinalTimeoutMillis > 0)
        require(stateIntervalMillis > 0)
        require(pingIntervalMillis >= stateIntervalMillis)
        require(peerTimeoutMillis > pingIntervalMillis)
        require(reconnectDelaysMillis.all { it > 0 })
        require(releaseTimeoutMillis > 0)
        require(rfcommIdleKeepaliveMillis > 0)
        require(rfcommMouseMoveIntervalMillis > 0)
        require(udpPressResendDelaysMillis.all { it > 0 })
        require(unicodeResendDelaysMillis.isNotEmpty() && unicodeResendDelaysMillis.first() == 0L)
        require(rfcommHeldResendIntervalMillis > 0)
        require(uiHeartbeatTimeoutMillis > 0)
    }
}

/** Vrai si [next] contient au moins un nouvel appui discret absent de [previous] (§4.5). */
internal fun hasNewPress(previous: InputState?, next: InputState): Boolean = when (next) {
    is GamepadState -> {
        val prevButtons = (previous as? GamepadState)?.buttons ?: 0
        val prevDpad = (previous as? GamepadState)?.dpad ?: 0
        ((next.buttons and prevButtons.inv()) != 0) || (next.dpad != 0 && next.dpad != prevDpad)
    }
    is MouseState -> {
        val prevButtons = (previous as? MouseState)?.buttons ?: 0
        (next.buttons and prevButtons.inv()) != 0
    }
    is KeyboardState -> {
        val prevMods = (previous as? KeyboardState)?.modifiers ?: 0
        val prevUsages = (previous as? KeyboardState)?.usages?.toSet() ?: emptySet()
        ((next.modifiers and prevMods.inv()) != 0) || next.usages.any { it !in prevUsages }
    }
    is UnicodeTextState -> false
}

/**
 * Vrai si [input] impose au compagnon de retenir les entrées (appui maintenu, stick dévié,
 * molette de texte tenue). Sur UDP, cela justifie l'état périodique STATE qui alimente le
 * veilleur de libération du compagnon (250 ms sans trame). Sur RFCOMM, les états ne sont
 * jamais rejoués périodiquement : la liaison stream fiable livre chaque transition une seule
 * fois, le compagnon garde l'appui jusqu'au STATE neutre ou à la fermeture du canal, et le
 * keepalive léger [RrrSessionPolicy.rfcommIdleKeepaliveMillis] suffit au repos.
 */
internal fun requiresHold(input: InputState): Boolean = when (input) {
    is GamepadState ->
        input.buttons != 0 ||
            input.dpad != 0 ||
            input.leftX.toInt() != 0 ||
            input.leftY.toInt() != 0 ||
            input.rightX.toInt() != 0 ||
            input.rightY.toInt() != 0 ||
            input.leftTrigger != 0 ||
            input.rightTrigger != 0
    // La souris transporte des deltas : seule la pression des boutons doit être maintenue.
    is MouseState -> input.buttons != 0
    is KeyboardState -> input.modifiers != 0 || input.usages.isNotEmpty()
    // Le texte Unicode est injecté en une fois, sans état à maintenir.
    is UnicodeTextState -> false
}

class RrrSessionTransport(
    private val device: Device,
    private val sessionFactory: SecureRrrSessionFactory,
    private val policy: RrrSessionPolicy = RrrSessionPolicy(),
    private val secureRandom: SecureRandom = SecureRandom(),
    private val clockMillis: () -> Long = { System.nanoTime() / 1_000_000L },
) : Transport, PairingCodeReceiver, AutoCloseable {
    private val stateMachine = ConnectionStateMachine()
    override val state: StateFlow<ConnectionState> = stateMachine.state
    private val mutableLatencyMs = MutableStateFlow<Double?>(null)
    /** Dernier aller-retour PING/PONG mesuré, en millisecondes. */
    val latencyMs: StateFlow<Double?> = mutableLatencyMs.asStateFlow()
    private val rttStats = com.rrr.app.ui.LatencyStats()
    private val mutableRttDiagnostics = MutableStateFlow(com.rrr.app.ui.LatencyStats.Snapshot())
    /** Percentiles p50/p95 de l'aller-retour PING/PONG (§12.1). */
    val rttDiagnostics: StateFlow<com.rrr.app.ui.LatencyStats.Snapshot> = mutableRttDiagnostics.asStateFlow()

    private val rootJob = SupervisorJob()
    private val scope = CoroutineScope(rootJob + Dispatchers.IO)
    private val failures = Channel<SessionFailure>(Channel.CONFLATED)
    private val sessionMutex = Mutex()
    private val closed = AtomicBoolean(false)
    private val currentInput = AtomicReference(neutralInput(device))
    private val lastSentState = AtomicReference<InputState>(neutralInput(device))
    private val uiHeartbeatArmed = AtomicBoolean(false)
    private val lastUiHeartbeatAtMillis = AtomicLong(0L)
    private val uiFrozenNeutralized = AtomicBoolean(false)
    private val pendingPairingCode = AtomicReference<CompletableDeferred<CharArray>?>(null)
    private val pendingPings = ConcurrentHashMap<List<Byte>, Long>()
    private val expiredPings = ConcurrentHashMap<List<Byte>, Long>()
    private val lastPongAtMillis = AtomicLong()
    /** Dernière trame quelconque (envoyée ou reçue, PING de keepalive compris). */
    private val lastAnyActivityAtMillis = AtomicLong()
    /**
     * Dernière preuve réelle de liaison : toute trame reçue et toute trame envoyée sauf les
     * PING de keepalive, qui n'éprouvent que notre propre écriture, pas la réponse du PC.
     */
    private val lastLinkAliveAtMillis = AtomicLong()
    private val gamepadEncodeBuffer = ByteArray(RrrStateCodec.GAMEPAD_PAYLOAD_SIZE)
    private var target: Target? = null
    @Volatile
    private var activeSession: ActiveSession? = null

    /**
     * Fournit les identifiants cryptographiques éphémères dérivés de la session J-PAKE active
     * pour chiffrer/authentifier le flux audio v2 (cahier §5.3).
     */
    fun currentAudioCredentials(): com.rrr.app.connection.audio.AudioSessionCredentials? {
        val session = activeSession ?: return null
        return try {
            com.rrr.app.connection.audio.AudioSessionCredentials(
                sessionId = session.established.cipher.sessionId,
                audioKey = session.established.cipher.copyAudioKey(),
                micKey = session.established.cipher.copyMicKey(),
            )
        } catch (_: Exception) {
            null
        }
    }
    private var sessionWorker: Job? = null
    @Volatile
    private var disconnectRequested = false
    @Volatile
    private var recoveryAttempt: Job? = null

    init {
        scope.launch {
            for (failure in failures) {
                val attempt = launch { recover(failure) }
                recoveryAttempt = attempt
                attempt.join()
                if (recoveryAttempt === attempt) {
                    recoveryAttempt = null
                }
            }
        }
    }

    override suspend fun connect(target: Target) {
        sessionMutex.withLock {
            check(!closed.get()) { "RRR session transport is closed" }
            check(
                state.value == ConnectionState.Disconnected ||
                    state.value is ConnectionState.Error,
            ) {
                "RRR session transport is already connecting or connected"
            }
            transition(ConnectionState.Connecting)
            this.target = target
            disconnectRequested = false
            currentInput.set(neutralInput(device))

            try {
                val session = openSession(target)
                if (closed.get() || disconnectRequested) {
                    disposeSession(session.established, sendRelease = false)
                    throw CancellationException("RRR connection was cancelled")
                }
                activeSession = session
                transition(ConnectionState.Connected)
                startSessionWorker(session)
            } catch (exception: kotlinx.coroutines.TimeoutCancellationException) {
                if (
                    !closed.get() &&
                    (state.value == ConnectionState.Connecting || state.value == ConnectionState.Pairing)
                ) {
                    transition(ConnectionState.Error(errorFor(exception)))
                }
                throw exception
            } catch (exception: CancellationException) {
                if (
                    !closed.get() &&
                    (state.value == ConnectionState.Connecting || state.value == ConnectionState.Pairing)
                ) {
                    transition(ConnectionState.Disconnected)
                }
                throw exception
            } catch (exception: Exception) {
                if (
                    !closed.get() &&
                    (state.value == ConnectionState.Connecting || state.value == ConnectionState.Pairing)
                ) {
                    transition(ConnectionState.Error(errorFor(exception)))
                }
                throw exception
            }
        }
    }

    override suspend fun send(input: InputState) {
        val session = activeSession
        check(state.value == ConnectionState.Connected) {
            "RRR session is not connected"
        }
        checkNotNull(session) { "Connected RRR session has no active transport" }
        val snapshot = snapshotInput(input)
        if (snapshot !is GamepadState) {
            RrrStateCodec.encode(device, snapshot)
        }
        if (snapshot !is UnicodeTextState) {
            if (currentInput.getAndSet(snapshot) == snapshot) return
        }
        session.enqueueInput(snapshot)
    }

    /**
     * §7.3 : battement de vie de l'interface (appelé toutes les 100 ms depuis ControlScreen).
     * Une fois activé, un silence de plus de [RrrSessionPolicy.uiHeartbeatTimeoutMillis] provoque
     * l'envoi immédiat de l'état neutre et l'arrêt des renvois périodiques.
     */
    fun reportUiHeartbeat() {
        lastUiHeartbeatAtMillis.set(clockMillis())
        uiHeartbeatArmed.set(true)
        uiFrozenNeutralized.set(false)
    }

    private fun monotonicMillis(): Long = clockMillis()

    /**
     * Envoie immédiatement un état neutre (arrière-plan, perte de focus), sans attendre
     * la file ni la durée minimale d'appui (§7.3).
     */
    fun sendSafetyNeutralImmediate() {
        val neutral = neutralize(device, lastSentState.get())
        currentInput.set(neutral)
        val session = activeSession ?: return
        session.clearPendingAndEnqueue(neutral)
    }

    override suspend fun disconnect() {
        disconnectRequested = true
        pendingPairingCode.getAndSet(null)?.cancel()
        recoveryAttempt?.cancel()
        sessionMutex.withLock {
            val previousState = state.value
            if (previousState != ConnectionState.Disconnected) {
                transition(ConnectionState.Disconnected)
            }
            sessionWorker?.cancel()
            val session = activeSession
            activeSession = null
            session?.closeQueue()
            val cleanupFailure = session?.let {
                disposeSession(it.established, sendRelease = true)
            }
            sessionWorker?.cancelAndJoin()
            sessionWorker = null
            currentInput.set(neutralInput(device))
            mutableLatencyMs.value = null
            if (cleanupFailure != null) {
                throw cleanupFailure
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        disconnectRequested = true
        pendingPairingCode.getAndSet(null)?.cancel()
        sessionWorker?.cancel()
        sessionWorker = null
        val session = activeSession
        activeSession = null
        session?.closeQueue()
        try {
            session?.established?.channel?.close()
        } finally {
            session?.established?.cipher?.close()
            if (state.value != ConnectionState.Disconnected) {
                transition(ConnectionState.Disconnected)
            }
            failures.close()
            mutableLatencyMs.value = null
            scope.cancel()
        }
    }

    private suspend fun openSession(target: Target): ActiveSession {
        val established = withTimeout(policy.connectionAttemptTimeoutMillis) {
            sessionFactory.establish(target, ::requestPairingCode)
        }
        try {
            val openFrame = established.cipher.seal(
                RrrMessageType.OPEN,
                byteArrayOf(device.wireValue.toByte()),
            )
            established.channel.send(openFrame)
            val retryDelays = if (established.channel.supportsDatagramRetransmission) {
                policy.openRetryDelaysMillis
            } else {
                emptyList()
            }
            for (retryDelay in retryDelays) {
                val response = receiveBefore(
                    established.channel,
                    retryDelay,
                    established.ignoredHandshakeFrames,
                )
                if (response != null) {
                    validateReady(established, response)
                    return ActiveSession(
                        established = established,
                        readyFrame = RrrFrameCodec.encodeUdp(response),
                    )
                }
                established.channel.send(openFrame)
            }

            val finalResponse = receiveBefore(
                established.channel,
                policy.openFinalTimeoutMillis,
                established.ignoredHandshakeFrames,
            ) ?: throw SocketTimeoutException("RRR companion did not acknowledge OPEN")
            validateReady(established, finalResponse)
            return ActiveSession(
                established = established,
                readyFrame = RrrFrameCodec.encodeUdp(finalResponse),
            )
        } catch (exception: Exception) {
            withContext(NonCancellable) {
                disposeSession(established, sendRelease = false)?.let(exception::addSuppressed)
            }
            throw exception
        }
    }

    override fun submitPairingCode(code: String): Boolean {
        if (code.length != PAIRING_CODE_LENGTH || code.any { it !in '0'..'9' }) {
            return false
        }
        val request = pendingPairingCode.get() ?: return false
        val value = code.toCharArray()
        if (request.complete(value)) {
            return true
        }
        value.fill('\u0000')
        return false
    }

    private suspend fun requestPairingCode(): CharArray {
        check(state.value == ConnectionState.Connecting) {
            "A new pairing code can only be requested while connecting"
        }
        val request = CompletableDeferred<CharArray>()
        check(pendingPairingCode.compareAndSet(null, request)) {
            "A pairing code request is already active"
        }
        try {
            transition(ConnectionState.Pairing)
            return withTimeout(PAIRING_CODE_TIMEOUT_MILLIS) {
                request.await()
            }
        } finally {
            pendingPairingCode.compareAndSet(request, null)
            if (state.value == ConnectionState.Pairing) {
                transition(ConnectionState.Connecting)
            }
        }
    }

    private suspend fun receiveBefore(
        channel: RrrFrameChannel,
        timeoutMillis: Int,
        ignoredFrames: List<ByteArray>,
    ): RrrFrame? {
        val deadline = System.nanoTime() + timeoutMillis * NANOS_PER_MILLI
        while (true) {
            val remainingMillis = ((deadline - System.nanoTime() + NANOS_PER_MILLI - 1) /
                NANOS_PER_MILLI).toInt()
            if (remainingMillis <= 0) return null
            val frame = try {
                withTimeoutOrNull(remainingMillis.toLong()) {
                    channel.receive(remainingMillis)
                }
            } catch (exception: SocketTimeoutException) {
                null
            } ?: return null
            val encoded = RrrFrameCodec.encodeUdp(frame)
            if (ignoredFrames.none { it.contentEquals(encoded) }) {
                return frame
            }
        }
    }

    private fun validateReady(established: EstablishedRrrSession, frame: RrrFrame) {
        if (
            frame.type !in setOf(RrrMessageType.READY, RrrMessageType.ERROR) ||
            frame.sequence != 0uL
        ) {
            throw RrrProtocolException("Invalid first protected session response")
        }
        val plaintext = established.cipher.open(frame)
        when (frame.type) {
            RrrMessageType.READY -> {
                if (plaintext.isNotEmpty()) {
                    throw RrrProtocolException("READY payload must be empty")
                }
            }
            RrrMessageType.ERROR -> {
                if (plaintext.size != Short.SIZE_BYTES) {
                    throw RrrProtocolException("Malformed authenticated ERROR")
                }
                throw companionError(plaintext, waitingForReady = true)
            }
            else -> throw RrrProtocolException("Expected READY or ERROR after OPEN")
        }
    }

    private fun startSessionWorker(session: ActiveSession) {
        pendingPings.clear()
        expiredPings.clear()
        val startedAt = monotonicMillis()
        lastPongAtMillis.set(startedAt)
        lastAnyActivityAtMillis.set(startedAt)
        lastLinkAliveAtMillis.set(startedAt)
        mutableLatencyMs.value = null
        sessionWorker = scope.launch {
            try {
                kotlinx.coroutines.coroutineScope {
                    launch { receiveLoop(session) }
                    launch { heartbeatLoop(session) }
                }
            } catch (exception: CancellationException) {
                throw exception
            } catch (exception: Exception) {
                if (activeSession === session && !disconnectRequested) {
                    println("RRR session worker failed (${exception.javaClass.simpleName}: ${exception.message})")
                    failures.trySend(SessionFailure(session, exception))
                }
            }
        }
    }

    private suspend fun receiveLoop(session: ActiveSession) {
        while (true) {
            val frame = try {
                session.established.channel.receive()
            } catch (exception: SocketTimeoutException) {
                continue
            }

            val encoded = RrrFrameCodec.encodeUdp(frame)
            if (session.established.ignoredHandshakeFrames.any { it.contentEquals(encoded) }) {
                continue
            }
            if (encoded.contentEquals(session.readyFrame)) {
                continue
            }

            val plaintext = session.established.cipher.openIfFresh(frame) ?: continue
            val receivedAt = monotonicMillis()
            lastAnyActivityAtMillis.set(receivedAt)
            lastLinkAliveAtMillis.set(receivedAt)
            when (frame.type) {
                RrrMessageType.PONG -> {
                    if (plaintext.size != PING_TOKEN_SIZE) {
                        throw RrrProtocolException("Malformed PONG")
                    }
                    val token = plaintext.toList()
                    val pingSentAt = pendingPings.remove(token)
                    val wasExpired = expiredPings.remove(token) != null
                    if (pingSentAt != null || wasExpired) {
                        val now = monotonicMillis()
                        lastPongAtMillis.set(now)
                        if (pingSentAt != null) {
                            val rtt = (now - pingSentAt).toDouble()
                            mutableLatencyMs.value = rtt
                            rttStats.record(rtt)
                            mutableRttDiagnostics.value = rttStats.snapshot()
                        }
                    }
                }
                RrrMessageType.ERROR -> {
                    if (plaintext.size != Short.SIZE_BYTES) {
                        throw RrrProtocolException("Malformed authenticated ERROR")
                    }
                    throw companionError(plaintext)
                }
                else -> throw RrrProtocolException("Unexpected ${frame.type} in an active session")
            }
        }
    }

    private suspend fun heartbeatLoop(session: ActiveSession) {
        val streamChannel = !session.established.channel.supportsDatagramRetransmission
        var nextPingAt = monotonicMillis() + if (streamChannel) {
            policy.rfcommIdleKeepaliveMillis
        } else {
            policy.pingIntervalMillis
        }
        var nextStateAt = monotonicMillis() + policy.stateIntervalMillis
        var nextRfcommHeldAt = monotonicMillis() + policy.rfcommHeldResendIntervalMillis
        var nextRfcommMouseAt = 0L
        var pendingRfcommMouse: MouseState? = null
        var lastSentMouse: MouseState? = null
        val pendingPressResends = ArrayDeque<Long>()
        while (true) {
            val now = monotonicMillis()
            // §7.3 : si l'UI ne bat plus depuis uiHeartbeatTimeoutMillis, envoyer neutre et
            // stopper les renvois périodiques (sur tous les transports).
            if (uiHeartbeatArmed.get() && !uiFrozenNeutralized.get()) {
                val silentMs = now - lastUiHeartbeatAtMillis.get()
                if (silentMs >= policy.uiHeartbeatTimeoutMillis) {
                    uiFrozenNeutralized.set(true)
                    pendingPressResends.clear()
                    pendingRfcommMouse = null
                    val neutral = neutralize(device, lastSentState.get())
                    currentInput.set(neutral)
                    sendState(session, neutral)
                    if (neutral is MouseState) {
                        lastSentMouse = neutral
                    }
                }
            }
            // En stream, toute trame réelle (envoyée ou reçue, hors PING de keepalive) prouve
            // que la liaison vit : les états de jeu évitent ainsi un faux timeout quand les
            // PONG sont tardifs, tandis qu'un compagnon figé, qui ne répond jamais aux PING
            // de repos, reste détecté au bout de peerTimeoutMillis.
            val lastLinkAliveAt = if (streamChannel) {
                lastLinkAliveAtMillis
            } else {
                lastPongAtMillis
            }
            if (now - lastLinkAliveAt.get() >= policy.peerTimeoutMillis) {
                val timeout = SocketTimeoutException("RRR companion heartbeat timed out")
                try {
                    withTimeout(policy.releaseTimeoutMillis) {
                        sendReleaseMessages(session.established, CLOSE_ABANDONED)
                    }
                } catch (exception: Exception) {
                    timeout.addSuppressed(exception)
                } finally {
                    try {
                        session.established.channel.close()
                    } catch (exception: Exception) {
                        timeout.addSuppressed(exception)
                    }
                }
                throw timeout
            }

            var nextDeadline = minOf(nextStateAt, nextPingAt)
            if (streamChannel && requiresHold(lastSentState.get())) {
                nextDeadline = minOf(nextDeadline, nextRfcommHeldAt)
            }
            if (!streamChannel && pendingPressResends.isNotEmpty()) {
                nextDeadline = minOf(nextDeadline, pendingPressResends.first())
            }
            if (pendingRfcommMouse != null) {
                nextDeadline = minOf(nextDeadline, nextRfcommMouseAt)
            }
            if (uiHeartbeatArmed.get() && !uiFrozenNeutralized.get()) {
                nextDeadline = minOf(nextDeadline, lastUiHeartbeatAtMillis.get() + policy.uiHeartbeatTimeoutMillis)
            }
            val waitUntilSend = nextDeadline - now
            val changedInput = session.pollInput() ?: if (waitUntilSend > 0) {
                withTimeoutOrNull(waitUntilSend) {
                    session.waitForInput()
                }
            } else {
                null
            }

            suspend fun dispatchInput(item: InputState) {
                val previousSent = lastSentState.get()
                if (streamChannel && item is MouseState) {
                    val prev = lastSentMouse
                    val isDiscrete = prev == null ||
                        item.buttons != prev.buttons ||
                        item.wheelVertical != prev.wheelVertical ||
                        item.wheelHorizontal != prev.wheelHorizontal
                    val dispatchNow = monotonicMillis()
                    if (isDiscrete || dispatchNow >= nextRfcommMouseAt) {
                        pendingRfcommMouse = null
                        sendState(session, item)
                        lastSentMouse = item
                        nextRfcommMouseAt = monotonicMillis() + policy.rfcommMouseMoveIntervalMillis
                        nextRfcommHeldAt = monotonicMillis() + policy.rfcommHeldResendIntervalMillis
                    } else {
                        pendingRfcommMouse = item
                    }
                } else {
                    val flushedMouse = pendingRfcommMouse
                    if (flushedMouse != null) {
                        pendingRfcommMouse = null
                        sendState(session, flushedMouse)
                        lastSentMouse = flushedMouse
                        nextRfcommMouseAt = monotonicMillis() + policy.rfcommMouseMoveIntervalMillis
                    }
                    sendState(session, item)
                    if (item is MouseState) {
                        lastSentMouse = item
                    }
                    if (!streamChannel && item !is UnicodeTextState && hasNewPress(previousSent, item)) {
                        val base = monotonicMillis()
                        pendingPressResends.clear()
                        for (extraDelay in policy.udpPressResendDelaysMillis) {
                            pendingPressResends.addLast(base + extraDelay)
                        }
                    }
                    if (streamChannel) {
                        nextRfcommHeldAt = monotonicMillis() + policy.rfcommHeldResendIntervalMillis
                    }
                }
            }

            if (changedInput != null) {
                dispatchInput(changedInput)
                // Vide rapidement toute rafale restante (boutons déjà ordonnés, sticks/souris fusionnés).
                while (true) {
                    val next = session.pollInput() ?: break
                    dispatchInput(next)
                }
            }

            val afterInput = monotonicMillis()
            val readyMouse = pendingRfcommMouse
            if (streamChannel && readyMouse != null && afterInput >= nextRfcommMouseAt) {
                pendingRfcommMouse = null
                sendState(session, readyMouse)
                lastSentMouse = readyMouse
                nextRfcommMouseAt = afterInput + policy.rfcommMouseMoveIntervalMillis
                nextRfcommHeldAt = afterInput + policy.rfcommHeldResendIntervalMillis
            }

            // §4.5 : en UDP, renvois +10/+20 ms du dernier état envoyé après un nouvel appui,
            // seulement si la file est vide et que l'UI n'est pas figée.
            if (!streamChannel && !uiFrozenNeutralized.get()) {
                while (pendingPressResends.isNotEmpty() && afterInput >= pendingPressResends.first()) {
                    pendingPressResends.removeFirst()
                    if (session.isEmpty()) {
                        sendState(session, lastSentState.get())
                    }
                }
            }

            if (afterInput >= nextStateAt) {
                if (!streamChannel && !uiFrozenNeutralized.get()) {
                    // §4.5 : renvoyer le dernier état réellement envoyé (jamais currentInput qui
                    // peut devancer la file).
                    sendState(session, lastSentState.get())
                }
                nextStateAt = afterInput + policy.stateIntervalMillis
            }

            // §7.2 : en RFCOMM, renvoyer le dernier état toutes les 250 ms tant qu'une entrée
            // est maintenue (permet au veilleur compagnon de couper en 1 s en cas de gel).
            if (streamChannel && !uiFrozenNeutralized.get() && afterInput >= nextRfcommHeldAt) {
                val held = lastSentState.get()
                if (requiresHold(held)) {
                    sendState(session, held)
                }
                nextRfcommHeldAt = afterInput + policy.rfcommHeldResendIntervalMillis
            }

            if (afterInput >= nextPingAt) {
                val idleFor = afterInput - lastAnyActivityAtMillis.get()
                if (!streamChannel || idleFor >= policy.rfcommIdleKeepaliveMillis) {
                    val token = ByteArray(PING_TOKEN_SIZE).also(secureRandom::nextBytes)
                    pendingPings[token.toList()] = afterInput
                    expireOldPings(afterInput)
                    session.established.channel.send(
                        session.established.cipher.seal(RrrMessageType.PING, token),
                    )
                    // Le PING de keepalive éveille la liaison mais ne prouve pas que le
                    // compagnon répond : il retarde le prochain sans rétablir la preuve de vie.
                    lastAnyActivityAtMillis.set(afterInput)
                }
                nextPingAt = if (streamChannel) {
                    lastAnyActivityAtMillis.get() + policy.rfcommIdleKeepaliveMillis
                } else {
                    afterInput + policy.pingIntervalMillis
                }
            }
        }
    }

    private suspend fun sendState(session: ActiveSession, input: InputState) {
        val streamChannel = !session.established.channel.supportsDatagramRetransmission
        if (input is UnicodeTextState && !streamChannel) {
            // §4.4 : sceller une fois, envoyer les mêmes octets à 0, 5 et 15 ms, sans rien intercaler.
            val payload = RrrStateCodec.encode(device, input)
            val sealedFrame = session.established.cipher.seal(RrrMessageType.STATE, payload)
            var previousDelay = 0L
            for (targetDelay in policy.unicodeResendDelaysMillis) {
                val wait = targetDelay - previousDelay
                if (wait > 0L) delay(wait)
                session.established.channel.send(sealedFrame)
                previousDelay = targetDelay
            }
            val sentAt = monotonicMillis()
            lastAnyActivityAtMillis.set(sentAt)
            lastLinkAliveAtMillis.set(sentAt)
            return
        }
        val payload = if (input is GamepadState) {
            RrrStateCodec.encodeGamepadInto(input, gamepadEncodeBuffer)
            gamepadEncodeBuffer
        } else {
            RrrStateCodec.encode(device, input)
        }
        session.established.channel.send(
            session.established.cipher.seal(
                RrrMessageType.STATE,
                payload,
            ),
        )
        if (input !is UnicodeTextState) {
            lastSentState.set(snapshotInput(input))
        }
        val sentAt = monotonicMillis()
        lastAnyActivityAtMillis.set(sentAt)
        lastLinkAliveAtMillis.set(sentAt)
    }

    private fun expireOldPings(now: Long) {
        pendingPings.entries
            .filter { now - it.value >= policy.peerTimeoutMillis }
            .forEach { (token, sentAt) ->
                expiredPings[token] = sentAt
                if (!pendingPings.remove(token, sentAt)) {
                    expiredPings.remove(token, sentAt)
                }
            }
        expiredPings.entries
            .filter { now - it.value >= policy.peerTimeoutMillis * 2 }
            .forEach { expiredPings.remove(it.key, it.value) }
    }

    private suspend fun recover(failure: SessionFailure) {
        sessionMutex.withLock {
            if (
                disconnectRequested ||
                state.value != ConnectionState.Connected ||
                activeSession !== failure.session
            ) {
                return
            }
            transition(ConnectionState.Reconnecting)
            sessionWorker?.cancel()
            activeSession = null
            failure.session.closeQueue()
            withContext(NonCancellable) {
                disposeSession(
                    failure.session.established,
                    sendRelease = true,
                    closeReason = CLOSE_ABANDONED,
                )
                    ?.let(failure.cause::addSuppressed)
            }
            sessionWorker?.cancelAndJoin()
            sessionWorker = null
            currentInput.set(neutralInput(device))

            if (!errorFor(failure.cause).retryable) {
                transition(ConnectionState.Error(errorFor(failure.cause)))
                return
            }

            val reconnectTarget = target
            if (reconnectTarget == null) {
                transition(ConnectionState.Error(errorFor(failure.cause)))
                return
            }

            var lastFailure: Exception = failure.cause
            for (backoff in policy.reconnectDelaysMillis) {
                if (disconnectRequested) {
                    transitionDisconnected()
                    return
                }
                delay(backoff)
                if (disconnectRequested) {
                    transitionDisconnected()
                    return
                }
                try {
                    val replacement = openSession(reconnectTarget)
                    if (disconnectRequested) {
                        disposeSession(replacement.established, sendRelease = false)
                        transitionDisconnected()
                        return
                    }
                    activeSession = replacement
                    currentInput.set(neutralInput(device))
                    transition(ConnectionState.Connected)
                    startSessionWorker(replacement)
                    return
                } catch (exception: CancellationException) {
                    throw exception
                } catch (exception: Exception) {
                    println("RRR reconnect failed (${exception.javaClass.simpleName})")
                    lastFailure = exception
                }
            }
            transition(ConnectionState.Error(errorFor(lastFailure)))
        }
    }

    private suspend fun disposeSession(
        session: EstablishedRrrSession,
        sendRelease: Boolean,
        closeReason: Byte = CLOSE_USER,
    ): Exception? {
        var failure: Exception? = null
        if (sendRelease) {
            try {
                withTimeout(policy.releaseTimeoutMillis) {
                    sendReleaseMessages(session, closeReason)
                }
            } catch (exception: Exception) {
                failure = exception
            }
        }
        try {
            session.cipher.close()
        } catch (exception: Exception) {
            failure = failure?.also { it.addSuppressed(exception) } ?: exception
        }
        try {
            session.channel.close()
        } catch (exception: Exception) {
            failure = failure?.also { it.addSuppressed(exception) } ?: exception
        }
        return failure
    }

    private suspend fun sendReleaseMessages(
        session: EstablishedRrrSession,
        closeReason: Byte,
    ) {
        val neutral = neutralize(device, currentInput.get())
        session.channel.send(
            session.cipher.seal(
                RrrMessageType.STATE,
                RrrStateCodec.encode(device, neutral),
            ),
        )
        session.channel.send(
            session.cipher.seal(RrrMessageType.CLOSE, byteArrayOf(closeReason)),
        )
    }

    private fun transitionDisconnected() {
        if (state.value != ConnectionState.Disconnected) {
            transition(ConnectionState.Disconnected)
        }
    }

    private fun transition(next: ConnectionState) {
        check(stateMachine.transitionTo(next)) {
            "Illegal RRR connection state transition: ${state.value} -> $next"
        }
    }

    private fun errorFor(exception: Exception): RrrError {
        println("RRR session error: $exception")
        if (exception is CompanionErrorException) {
            val code = when {
                exception.remoteCode == 0x0001 || exception.remoteCode == 0x0002 -> RrrErrorCode.MALFORMED_MESSAGE
                exception.remoteCode == 0x0003 -> RrrErrorCode.DEVICE_MODE_UNSUPPORTED
                // §10.1 : 0x0008 reçu en attendant READY signifie « PC déjà utilisé ».
                exception.remoteCode == 0x0008 && exception.waitingForReady -> RrrErrorCode.PC_BUSY
                exception.remoteCode == 0x0008 -> RrrErrorCode.DEVICE_MODE_UNSUPPORTED
                exception.remoteCode == 0x0004 -> RrrErrorCode.PAIRING_REJECTED
                exception.remoteCode == 0x0005 -> RrrErrorCode.AUTHENTICATION_FAILED
                exception.remoteCode == 0x0006 -> RrrErrorCode.DRIVER_MISSING
                else -> RrrErrorCode.COMPANION_UNREACHABLE
            }
            return RrrError(code, retryable = code == RrrErrorCode.COMPANION_UNREACHABLE)
        }
        val code = when (exception) {
            is SecurityException -> RrrErrorCode.AUTHENTICATION_FAILED
            is RrrProtocolException -> RrrErrorCode.MALFORMED_MESSAGE
            is SocketTimeoutException -> RrrErrorCode.TIMEOUT
            is kotlinx.coroutines.TimeoutCancellationException -> RrrErrorCode.TIMEOUT
            else -> RrrErrorCode.COMPANION_UNREACHABLE
        }
        return RrrError(
            code = code,
            retryable = code == RrrErrorCode.TIMEOUT ||
                code == RrrErrorCode.COMPANION_UNREACHABLE,
        )
    }

    private fun companionError(
        payload: ByteArray,
        waitingForReady: Boolean = false,
    ): CompanionErrorException {
        val code = ((payload[0].toInt() and 0xff) shl 8) or
            (payload[1].toInt() and 0xff)
        return CompanionErrorException(code, waitingForReady)
    }

    private class CompanionErrorException(
        val remoteCode: Int,
        val waitingForReady: Boolean = false,
    ) : IOException("RRR companion returned error code 0x${remoteCode.toString(16)}")

    /**
     * File d'entrée du canal : conflation en tête de file (règle
     * [RrrInputConflation.coalescible]) et suivi des appuis retenus. Exposée en internal pour
     * les tests unitaires de conflation RFCOMM.
     */
    internal class ActiveSession(
        val established: EstablishedRrrSession,
        val readyFrame: ByteArray,
    ) {
        private val lock = Any()
        private val queue = ArrayDeque<InputState>()
        private val signal = Channel<Unit>(Channel.CONFLATED)
        /** Canal stream (RFCOMM) : active la fusion des mouvements souris en attente. */
        private val streamChannel = !established.channel.supportsDatagramRetransmission
        // Dernier état connu par type : sur UDP, tant qu'un appui est retenu, l'état
        // périodique alimente le veilleur de libération du compagnon (250 ms sans trame).
        private var gamepadHeld = false
        private var mouseHeld = false
        private var keyboardHeld = false
        @Volatile
        private var closed = false

        fun enqueueInput(item: InputState) {
            synchronized(lock) {
                if (closed) return
                when (item) {
                    is GamepadState -> gamepadHeld = requiresHold(item)
                    is MouseState -> mouseHeld = requiresHold(item)
                    is KeyboardState -> keyboardHeld = requiresHold(item)
                    is UnicodeTextState -> Unit
                }
                // Conflation en tête de file : seuls les états analogiques récents remplacent
                // l'état conservé, jamais au-delà — les appuis et les touches restent ordonnés.
                // La fusion souris conserve la sommation exacte des déplacements (le cumul le
                // plus récent contient déjà tous les deltas), sans jamais fusionner un
                // changement de bouton.
                if (
                    queue.isNotEmpty() &&
                    RrrInputConflation.coalescible(queue.last(), item, streamChannel)
                ) {
                    queue[queue.lastIndex] =
                        RrrInputConflation.merge(queue.last(), item, streamChannel)
                    signal.trySend(Unit)
                    return
                }
                queue.addLast(item)
            }
            signal.trySend(Unit)
        }

        /** Vrai si le compagnon doit encore retenir des entrées (appuis ou sticks maintenus). */
        fun holdsInput(): Boolean = synchronized(lock) {
            gamepadHeld || mouseHeld || keyboardHeld
        }

        fun isEmpty(): Boolean = synchronized(lock) { queue.isEmpty() }

        fun clearPendingAndEnqueue(item: InputState) {
            synchronized(lock) {
                if (closed) return
                queue.clear()
                queue.addLast(item)
            }
            signal.trySend(Unit)
        }

        fun pollInput(): InputState? = synchronized(lock) {
            if (queue.isEmpty()) null else queue.removeFirst()
        }

        suspend fun waitForInput(): InputState? {
            pollInput()?.let { return it }
            signal.receive()
            return pollInput()
        }

        fun closeQueue() {
            synchronized(lock) {
                closed = true
                queue.clear()
            }
            signal.close()
        }
    }

    private data class SessionFailure(
        val session: ActiveSession,
        val cause: Exception,
    )

    companion object {
        private const val PAIRING_CODE_LENGTH = 6
        private const val PAIRING_CODE_TIMEOUT_MILLIS = 60_000L
        private const val NANOS_PER_MILLI = 1_000_000L
        private const val PING_TOKEN_SIZE = 8
        private const val CLOSE_USER: Byte = 0
        private const val CLOSE_ABANDONED: Byte = 3

        private fun neutralInput(device: Device): InputState = when (device) {
            Device.KEYBOARD -> KeyboardState(0, emptyList())
            Device.MOUSE -> MouseState(0, 0, 0, 0, 0)
            Device.DESKTOP -> KeyboardState(0, emptyList())
            Device.XBOX, Device.PS4, Device.PS5, Device.ARCADE_XBOX, Device.ARCADE_PS4 ->
                GamepadState(0, 0, 0, 0, 0, 0, 0, 0)
        }

        private fun neutralize(device: Device, input: InputState): InputState = when {
            device in setOf(Device.MOUSE, Device.DESKTOP) && input is MouseState ->
                input.copy(buttons = 0)
            else -> neutralInput(device)
        }

        private fun snapshotInput(input: InputState): InputState = when (input) {
            is KeyboardState -> input.copy(usages = input.usages.toList())
            is UnicodeTextState -> input.copy()
            is MouseState -> input.copy()
            is GamepadState -> input.copy()
        }

        private val Device.wireValue: Int
            get() = when (this) {
                Device.KEYBOARD -> 0x01
                Device.MOUSE -> 0x02
                Device.DESKTOP -> 0x03
                Device.XBOX -> 0x10
                Device.PS4 -> 0x11
                Device.PS5 -> 0x12
                Device.ARCADE_XBOX -> 0x13
                Device.ARCADE_PS4 -> 0x14
            }

    }
}
