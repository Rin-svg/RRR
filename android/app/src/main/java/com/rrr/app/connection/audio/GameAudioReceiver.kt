package com.rrr.app.connection.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Profil réseau audio (cahier §3 & §4). */
enum class AudioProfile(
    val id: String,
    val initialTargetFrames: Int,
    val minTargetFrames: Int,
    val maxTargetFrames: Int,
    val maxFrames: Int,
) {
    /** Partage de connexion USB : 40 ms initial, plage 20–100 ms (trames de 5 ms). */
    USB("usb", initialTargetFrames = 8, minTargetFrames = 4, maxTargetFrames = 20, maxFrames = 40),

    /** Wi-Fi local : 70 ms initial, plage 40–180 ms (trames de 5 ms). */
    WIFI("wifi", initialTargetFrames = 14, minTargetFrames = 8, maxTargetFrames = 36, maxFrames = 64),
}

/** États explicites du lecteur audio (cahier §7.4). */
enum class AudioState {
    IDLE,
    INITIALIZING,
    WAITING,
    PREFILLING,
    PLAYING,
    UNDERRUN,
    RECONNECTING,
    PAUSED_FOCUS,
    PAUSED_NOISY,
    ERROR,
    STOPPED,
}

/**
 * Reçoit le flux audio du jeu PC (loopback WASAPI) sur UDP 45802 en **stéréo PCM 16 bits 48 kHz,
 * paquets de 5 ms (994 octets)** chiffrés et authentifiés en **AES-256-GCM** (protocole v2).
 */
class GameAudioReceiver(
    private val targetAddress: String,
    private val port: Int = DEFAULT_PORT,
    private val profile: AudioProfile = AudioProfile.WIFI,
    private val lowLatencyMode: Boolean = false,
    private val credentialsProvider: (() -> AudioSessionCredentials?)? = null,
    private val onError: ((String) -> Unit)? = null,
    private val onStateChanged: ((AudioState, String?) -> Unit)? = null,
    private val context: Context? = null,
) : Closeable {
    private val running = AtomicBoolean(false)
    private val pausedByFocus = AtomicBoolean(false)
    private val pausedByNoisy = AtomicBoolean(false)
    private val generation = AtomicInteger(0)

    @Volatile
    var state: AudioState = AudioState.IDLE
        private set

    @Volatile
    private var rxThread: Thread? = null

    @Volatile
    private var playThread: Thread? = null

    @Volatile
    private var activeSocket: DatagramSocket? = null

    @Volatile
    private var activeTrack: AudioTrack? = null

    @Volatile
    private var wifiLock: WifiManager.WifiLock? = null

    @Volatile
    private var activeJitterBuffer: AdaptiveJitterBuffer? = null

    @Volatile
    private var audioFocusRequest: AudioFocusRequest? = null

    @Volatile
    private var noisyReceiver: BroadcastReceiver? = null

    @Volatile
    private var deviceCallback: AudioDeviceCallback? = null

    @Volatile
    private var lastTrackUnderruns: Long = 0L

    @Volatile
    private var lastTrackBufferMs: Int = 0

    @Volatile
    private var lastOutputRoute: String = "unknown"

    @Volatile
    private var lastUsbInterface: String? = null

    @Volatile
    private var nativeSampleRateHz: Int = SAMPLE_RATE_HZ

    @Volatile
    private var lastStatusMessage: String? = null

    private val rejectedPackets = AtomicLong(0L)
    private val versionMismatchPackets = AtomicLong(0L)
    private val controlSequence = AtomicInteger(0)

    val isRunning: Boolean
        get() = running.get()

    val isPausedBySystem: Boolean
        get() = pausedByFocus.get() || pausedByNoisy.get()

    private fun transitionTo(newState: AudioState, message: String? = null) {
        state = newState
        lastStatusMessage = message
        onStateChanged?.invoke(newState, message)
    }

    /** Reprend la lecture après une pause casque débranché ou focus. */
    fun resumeFromSystemPause() {
        pausedByNoisy.set(false)
        pausedByFocus.set(false)
        try {
            activeTrack?.setVolume(1.0f)
        } catch (_: Exception) {
        }
        if (running.get()) {
            transitionTo(AudioState.PLAYING)
        }
    }

    /**
     * Génère un rapport diagnostic texte (sans aucun enregistrement audio) prêt à copier/exporter.
     */
    fun formatDiagnosticsReport(): String {
        val jb = activeJitterBuffer
        return buildString {
            appendLine("=== Rapport audio RRR (v2 AES-GCM stéréo 5 ms) ===")
            appendLine("État : $state ${lastStatusMessage?.let { "($it)" } ?: ""}")
            appendLine("Profil : ${profile.id.uppercase()} | Faible latence : $lowLatencyMode | Route : $lastOutputRoute")
            appendLine("Taux natif téléphone : $nativeSampleRateHz Hz | Tampon AudioTrack : $lastTrackBufferMs ms")
            lastUsbInterface?.let { appendLine("Interface USB détectée : $it") }
            if (jb != null) {
                appendLine("Paquets reçus : ${jb.receivedPackets} | perdus : ${jb.lostPackets} | hors-ordre/doublons : ${jb.outOfOrderPackets} | redondants utiles : ${jb.redundancyRecovered}")
                appendLine("Rejetés (sécurité) : ${rejectedPackets.get()} | incompatibles version : ${versionMismatchPackets.get()}")
                appendLine("Underruns gigue/AT : ${jb.underrunCount}/$lastTrackUnderruns | rattrapages : ${jb.catchUpCount} | PLC : ${jb.concealedFrames} | silences : ${jb.silenceFrames}")
                appendLine("Tampon : ${jb.smoothedBufferMs()}/${jb.targetBufferMs()} ms (min/max ${jb.minBufferMs()}/${jb.maxBufferMs()} ms) | dérive : ${jb.currentDriftPpm} ppm")
            } else {
                appendLine("Flux inactif.")
            }
        }
    }

    fun start(): Boolean {
        if (!running.compareAndSet(false, true)) return true
        val myGen = generation.incrementAndGet()
        pausedByFocus.set(false)
        pausedByNoisy.set(false)
        rejectedPackets.set(0L)
        versionMismatchPackets.set(0L)
        transitionTo(AudioState.INITIALIZING)

        val normalized = MicAudioStreamer.normalizeTargetAddress(targetAddress)
        if (normalized.isEmpty()) {
            running.set(false)
            transitionTo(AudioState.ERROR, "Adresse PC invalide.")
            return false
        }

        val credentials = credentialsProvider?.invoke()
        if (credentials == null) {
            running.set(false)
            val msg = "Session sécurisée requise : reconnectez-vous au PC pour l'audio."
            transitionTo(AudioState.ERROR, msg)
            onError?.invoke(msg)
            return false
        }

        val socket = try {
            DatagramSocket().apply {
                soTimeout = 250
                try {
                    receiveBufferSize = SOCKET_RECEIVE_BUFFER_BYTES
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
            credentials.close()
            running.set(false)
            val msg = "Impossible d'ouvrir la réception audio UDP."
            transitionTo(AudioState.ERROR, msg)
            onError?.invoke(msg)
            return false
        }

        // Phase 6 : détecter / vérifier l'interface de partage USB.
        lastUsbInterface = if (profile == AudioProfile.USB) findUsbTetheringInterfaceName() else null

        nativeSampleRateHz = queryNativeSampleRateHz(context)
        val outputRate = if (nativeSampleRateHz == SAMPLE_RATE_HZ || nativeSampleRateHz <= 0) SAMPLE_RATE_HZ else nativeSampleRateHz

        val minBuf = AudioTrack.getMinBufferSize(
            outputRate,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) {
            credentials.close()
            socket.close()
            running.set(false)
            val msg = "Sortie audio stéréo indisponible."
            transitionTo(AudioState.ERROR, msg)
            onError?.invoke(msg)
            return false
        }

        val minFramesBytes = if (outputRate == SAMPLE_RATE_HZ) FRAME_BYTES * TRACK_MIN_FRAMES else minBuf
        val trackBufferBytes = maxOf(minBuf, minFramesBytes)
        val track = try {
            val builder = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(outputRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setBufferSizeInBytes(trackBufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
            if (lowLatencyMode) {
                builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            }
            builder.build()
        } catch (_: Exception) {
            credentials.close()
            socket.close()
            running.set(false)
            val msg = "Impossible d'initialiser AudioTrack."
            transitionTo(AudioState.ERROR, msg)
            onError?.invoke(msg)
            return false
        }

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            credentials.close()
            socket.close()
            running.set(false)
            val msg = "AudioTrack non initialisé."
            transitionTo(AudioState.ERROR, msg)
            onError?.invoke(msg)
            return false
        }

        lastTrackUnderruns = 0L
        lastTrackBufferMs = track.bufferSizeInFrames.coerceAtLeast(0) * 1000 / outputRate
        lastOutputRoute = detectOutputRoute(context)
        Log.i("RRR_AUDIO", "start prof=${profile.id} rate=$outputRate minBuf=$minBuf trackFrames=${track.bufferSizeInFrames} trackMs=$lastTrackBufferMs lowLat=$lowLatencyMode route=$lastOutputRoute")
        Log.i("RRR_AUDIO", "requestedBuf=$trackBufferBytes frameBytes=$FRAME_BYTES")

        val jitterBuffer = AdaptiveJitterBuffer(
            capacityBytes = JITTER_CAPACITY_BYTES,
            targetBytes = profile.initialTargetFrames * FRAME_BYTES,
            maxBytes = profile.maxFrames * FRAME_BYTES,
            frameBytes = FRAME_BYTES,
            channels = CHANNELS,
            minTargetFrames = profile.minTargetFrames,
            maxTargetFrames = profile.maxTargetFrames,
        )
        activeJitterBuffer = jitterBuffer
        activeSocket = socket
        activeTrack = track
        acquireWifiLock()
        requestAudioFocus()
        registerNoisyReceiver()
        registerDeviceCallback()
        transitionTo(AudioState.WAITING, "Abonnement audio ${profile.id.uppercase()} chiffré...")

        val rx = Thread({
            setUrgentAudioPriority()
            val recvBuf = ByteArray(GameAudioProtocol.MAX_PACKET_BYTES)
            val plainBuf = ByteArray(FRAME_BYTES)
            val nonceScratch = ByteArray(GameAudioProtocol.NONCE_BYTES)
            val sendScratch = ByteArray(512)
            val sendNonce = ByteArray(GameAudioProtocol.NONCE_BYTES)
            val cipher = try { Cipher.getInstance("AES/GCM/NoPadding") } catch (_: Exception) { null }
            val keySpec = javax.crypto.spec.SecretKeySpec(credentials.keyBytes(), "AES")
            try {
                val destination = InetAddress.getByName(normalized)
                sendEncryptedControl(
                    socket, destination, credentials, "SUB mode=${profile.id}",
                    sendScratch, sendNonce, keySpec,
                )
                var lastKeepAliveMs = System.nanoTime() / 1_000_000L
                var lastDiagMs = lastKeepAliveMs
                val packet = DatagramPacket(recvBuf, recvBuf.size)

                while (running.get() && generation.get() == myGen) {
                    val loopNowMs = System.nanoTime() / 1_000_000L
                    if (loopNowMs - lastKeepAliveMs >= KEEPALIVE_INTERVAL_MS) {
                        sendEncryptedControl(
                            socket, destination, credentials, "SUB mode=${profile.id}",
                            sendScratch, sendNonce, keySpec,
                        )
                        lastKeepAliveMs = loopNowMs
                    }
                    if (loopNowMs - lastDiagMs >= DIAG_INTERVAL_MS) {
                        lastDiagMs = loopNowMs
                        lastOutputRoute = detectOutputRoute(context)
                        sendDiagnostics(socket, destination, credentials, jitterBuffer, sendScratch, sendNonce, keySpec)
                    }
                    try {
                        packet.setLength(recvBuf.size)
                        socket.receive(packet)
                        val arrivalMs = System.nanoTime() / 1_000_000L
                        val len = packet.length
                        if (GameAudioProtocol.hasKnownMagicButWrongVersion(recvBuf, len)) {
                            versionMismatchPackets.incrementAndGet()
                            val msg = "Version audio incompatible : mettez à jour l'APK ou le compagnon."
                            transitionTo(AudioState.ERROR, msg)
                            onError?.invoke(msg)
                            running.set(false)
                            break
                        }

                        val opened = GameAudioProtocol.openPacket(
                            key = credentials.keyBytes(),
                            expectedSessionId = credentials.sessionId,
                            packet = recvBuf,
                            packetLength = len,
                            fromPhone = false,
                            plaintextOut = plainBuf,
                            nonceScratch = nonceScratch,
                            cipherReuse = cipher,
                            keySpec = keySpec,
                        )
                        if (opened == null) {
                            rejectedPackets.incrementAndGet()
                            continue
                        }
                        val (header, plainLen) = opened
                        val isDiscontinuity = (header.flags.toInt() and GameAudioProtocol.FLAG_DISCONTINUITY.toInt()) != 0
                        val isRedundant = (header.flags.toInt() and GameAudioProtocol.FLAG_REDUNDANCY.toInt()) != 0
                        when (header.type) {
                            GameAudioProtocol.TYPE_AUDIO -> if (plainLen == FRAME_BYTES) {
                                jitterBuffer.writePcmFrame(
                                    seq = header.sequence,
                                    pcm = plainBuf,
                                    length = plainLen,
                                    arrivalTimeMs = arrivalMs,
                                    isSilence = false,
                                    discontinuity = isDiscontinuity,
                                    isRedundancy = isRedundant,
                                )
                            }
                            GameAudioProtocol.TYPE_SILENCE -> {
                                jitterBuffer.writePcmFrame(
                                    seq = header.sequence,
                                    pcm = plainBuf,
                                    length = 0,
                                    arrivalTimeMs = arrivalMs,
                                    isSilence = true,
                                    discontinuity = isDiscontinuity,
                                    isRedundancy = isRedundant,
                                )
                            }
                            else -> rejectedPackets.incrementAndGet()
                        }
                    } catch (_: SocketTimeoutException) {
                    }
                }
                try {
                    sendEncryptedControl(
                        socket, destination, credentials, "UNSUB",
                        sendScratch, sendNonce, keySpec,
                    )
                } catch (_: Exception) {
                }
            } catch (_: Exception) {
                if (running.get() && generation.get() == myGen) {
                    val msg = "Flux audio jeu interrompu."
                    transitionTo(AudioState.ERROR, msg)
                    onError?.invoke(msg)
                }
            } finally {
                credentials.close()
                if (generation.get() == myGen) {
                    running.set(false)
                }
            }
        }, "rrr-game-audio-rx").apply {
            isDaemon = true
        }

        val play = Thread({
            setUrgentAudioPriority()
            val outBuf = ByteArray(FRAME_BYTES)
            val zeroBuf = ByteArray(FRAME_BYTES)
            val lastOut = ByteArray(FRAME_BYTES)
            val rateConverter = if (outputRate != SAMPLE_RATE_HZ) StereoRateConverter(SAMPLE_RATE_HZ, outputRate) else null
            val convertedBuf = if (rateConverter != null) ByteArray((FRAME_BYTES * outputRate / SAMPLE_RATE_HZ) + 128) else null
            val speakerProtection = SpeakerProtection(outputRate)
            var speakerModeApplied = false
            var inUnderrun = false
            var underrunFaded = false
            var prevTrackUnderruns = readTrackUnderrunCount(track)
            var lastTrackAdjustMs = 0L
            var framesSinceCheck = 0
            try {
                transitionTo(AudioState.PREFILLING)
                val trackFramesAt48k = minOf(
                    TRACK_MAX_FRAMES,
                    maxOf(
                        8,
                        (track.bufferSizeInFrames.coerceAtLeast(0) * SAMPLE_RATE_HZ / outputRate + FRAME_SAMPLES_PER_CHANNEL - 1) / FRAME_SAMPLES_PER_CHANNEL,
                    ),
                )
                val prefillStartMs = System.nanoTime() / 1_000_000L
                while (running.get() && generation.get() == myGen && !jitterBuffer.isReadyForPlayback(extraFrames = trackFramesAt48k)) {
                    val waitedMs = System.nanoTime() / 1_000_000L - prefillStartMs
                    if (waitedMs >= PREFILL_TIMEOUT_MS) {
                        if (running.get() && generation.get() == myGen) {
                            val hint = if (profile == AudioProfile.WIFI) {
                                "Aucun son reçu (pare-feu UDP 45802 ou isolation client Wi-Fi ?)."
                            } else {
                                "Aucun son reçu via USB (vérifiez le partage USB et le compagnon)."
                            }
                            transitionTo(AudioState.ERROR, hint)
                            onError?.invoke(hint)
                        }
                        running.set(false)
                        return@Thread
                    }
                    Thread.sleep(2)
                }
                if (!running.get() || generation.get() != myGen) return@Thread

                track.play()
                transitionTo(AudioState.PLAYING)
                val maxTrackFrames = (FRAME_SAMPLES_PER_CHANNEL * TRACK_MAX_FRAMES) * outputRate / SAMPLE_RATE_HZ

                while (running.get() && generation.get() == myGen) {
                    if (pausedByFocus.get() || pausedByNoisy.get()) {
                        if (!underrunFaded) {
                            writeFadeOutFrameStereo(outBuf, lastOut, FADE_SAMPLES)
                            writeAll(track, outBuf, FRAME_BYTES, running)
                            java.util.Arrays.fill(lastOut, 0)
                            underrunFaded = true
                        } else {
                            writeAll(track, zeroBuf, FRAME_BYTES, running)
                        }
                        Thread.sleep(5)
                        continue
                    }

                    val writeBuf: ByteArray
                    if (jitterBuffer.readFrame(outBuf, lastOut, resumeFade = inUnderrun)) {
                        if (inUnderrun) {
                            inUnderrun = false
                            underrunFaded = false
                            transitionTo(AudioState.PLAYING)
                        }
                        writeBuf = outBuf
                    } else {
                        if (!inUnderrun) {
                            inUnderrun = true
                            underrunFaded = false
                            transitionTo(AudioState.UNDERRUN)
                        }
                        if (!underrunFaded) {
                            writeFadeOutFrameStereo(outBuf, lastOut, FADE_SAMPLES)
                            underrunFaded = true
                            writeBuf = outBuf
                        } else {
                            writeBuf = zeroBuf
                        }
                    }

                    // Haut-parleur interne : passe-haut + marge -3 dB + écrêtage doux pour
                    // supprimer les graves et la saturation qui font grésiller la membrane.
                    val speakerMode = lastOutputRoute == "speaker"
                    if (speakerMode != speakerModeApplied) {
                        speakerProtection.reset()
                        speakerModeApplied = speakerMode
                    }
                    val ok = if (rateConverter != null && convertedBuf != null) {
                        val nBytes = rateConverter.convert(writeBuf, FRAME_BYTES, convertedBuf)
                        if (nBytes > 0) {
                            if (speakerMode) speakerProtection.process(convertedBuf, nBytes)
                            writeAll(track, convertedBuf, nBytes, running)
                        } else true
                    } else {
                        if (speakerMode) speakerProtection.process(writeBuf, FRAME_BYTES)
                        writeAll(track, writeBuf, FRAME_BYTES, running)
                    }
                    if (!ok) break
                    System.arraycopy(writeBuf, 0, lastOut, 0, FRAME_BYTES)

                    // Ne sonde AudioTrack que toutes les 20 trames (100 ms) pour ne jamais charger le thread audio.
                    framesSinceCheck++
                    if (framesSinceCheck >= 20) {
                        framesSinceCheck = 0
                        val currentTrackUnderruns = readTrackUnderrunCount(track)
                        lastTrackUnderruns = currentTrackUnderruns
                        if (currentTrackUnderruns > prevTrackUnderruns) {
                            prevTrackUnderruns = currentTrackUnderruns
                            val nowMs = System.nanoTime() / 1_000_000L
                            if (
                                jitterBuffer.availableFrames() >= 4 &&
                                nowMs - lastTrackAdjustMs >= TRACK_GROW_COOLDOWN_MS
                            ) {
                                val currentFrames = track.bufferSizeInFrames
                                if (currentFrames in 1 until maxTrackFrames) {
                                    val stepFrames = (FRAME_SAMPLES_PER_CHANNEL * 4) * outputRate / SAMPLE_RATE_HZ
                                    val nextFrames = minOf(maxTrackFrames, currentFrames + stepFrames)
                                    try {
                                        track.setBufferSizeInFrames(nextFrames)
                                        lastTrackAdjustMs = nowMs
                                    } catch (_: Exception) {
                                    }
                                }
                            }
                        }
                        lastTrackBufferMs = track.bufferSizeInFrames.coerceAtLeast(0) * 1000 / outputRate
                    }
                }
            } catch (_: Exception) {
                if (running.get() && generation.get() == myGen) {
                    val msg = "Lecture audio jeu interrompue."
                    transitionTo(AudioState.ERROR, msg)
                    onError?.invoke(msg)
                }
            } finally {
                if (generation.get() == myGen) {
                    running.set(false)
                    releaseResources(track, socket)
                    if (activeTrack === track) activeTrack = null
                    if (activeSocket === socket) activeSocket = null
                }
            }
        }, "rrr-game-audio-play").apply {
            isDaemon = true
        }

        rxThread = rx
        playThread = play
        rx.start()
        play.start()
        return true
    }

    private fun sendEncryptedControl(
        socket: DatagramSocket,
        destination: InetAddress,
        credentials: AudioSessionCredentials,
        text: String,
        outputScratch: ByteArray,
        nonceScratch: ByteArray,
        keySpec: javax.crypto.spec.SecretKeySpec? = null,
    ) {
        try {
            val payload = text.toByteArray(Charsets.US_ASCII)
            val seq = controlSequence.getAndIncrement()
            val len = GameAudioProtocol.sealPacket(
                key = credentials.keyBytes(),
                sessionId = credentials.sessionId,
                type = GameAudioProtocol.TYPE_CONTROL,
                flags = 0,
                sequence = seq,
                timestampSamples = 0,
                plaintext = payload,
                plaintextLength = payload.size,
                fromPhone = true,
                output = outputScratch,
                nonceScratch = nonceScratch,
                keySpec = keySpec,
            )
            socket.send(DatagramPacket(outputScratch, len, destination, port))
        } catch (_: Exception) {
        }
    }

    private fun sendDiagnostics(
        socket: DatagramSocket,
        destination: InetAddress,
        credentials: AudioSessionCredentials,
        buffer: AdaptiveJitterBuffer,
        outputScratch: ByteArray,
        nonceScratch: ByteArray,
        keySpec: javax.crypto.spec.SecretKeySpec? = null,
    ) {
        val text = "RRR_DIAG rx=${buffer.receivedPackets}" +
            " lost=${buffer.lostPackets}" +
            " ooo=${buffer.outOfOrderPackets}" +
            " under=${buffer.underrunCount}" +
            " audunder=$lastTrackUnderruns" +
            " over=${buffer.catchUpCount}" +
            " rep=${buffer.repeatCount}" +
            " plc=${buffer.concealedFrames}" +
            " ms=${buffer.elapsedMs()}" +
            " min=${buffer.minBufferMs()}" +
            " max=${buffer.maxBufferMs()}" +
            " buf=${buffer.smoothedBufferMs()}" +
            " tgt=${buffer.targetBufferMs()}" +
            " tbuf=$lastTrackBufferMs" +
            " ratio=${buffer.currentDriftPpm}" +
            " route=$lastOutputRoute" +
            " prof=${profile.id}" +
            " start=${if (buffer.isStartupPhase()) 1 else 0}"
        Log.i("RRR_AUDIO", text)
        sendEncryptedControl(socket, destination, credentials, text, outputScratch, nonceScratch, keySpec)
    }

    private fun requestAudioFocus() {
        val appContext = context?.applicationContext ?: return
        val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val listener = AudioManager.OnAudioFocusChangeListener { focusChange ->
            when (focusChange) {
                AudioManager.AUDIOFOCUS_LOSS,
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                -> {
                    pausedByFocus.set(true)
                    if (running.get()) transitionTo(AudioState.PAUSED_FOCUS, "Audio mis en pause (appel / autre app).")
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    try { activeTrack?.setVolume(0.25f) } catch (_: Exception) {}
                }
                AudioManager.AUDIOFOCUS_GAIN -> {
                    pausedByFocus.set(false)
                    try { activeTrack?.setVolume(1.0f) } catch (_: Exception) {}
                    if (running.get() && !pausedByNoisy.get()) transitionTo(AudioState.PLAYING)
                }
            }
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_GAME)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build(),
                    )
                    .setWillPauseWhenDucked(false)
                    .setOnAudioFocusChangeListener(listener)
                    .build()
                audioFocusRequest = req
                audioManager.requestAudioFocus(req)
            } else {
                @Suppress("DEPRECATION")
                audioManager.requestAudioFocus(listener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
            }
        } catch (_: Exception) {
        }
    }

    private fun abandonAudioFocus() {
        val appContext = context?.applicationContext ?: return
        val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            }
        } catch (_: Exception) {
        }
        audioFocusRequest = null
    }

    private fun registerNoisyReceiver() {
        val appContext = context?.applicationContext ?: return
        if (noisyReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY && running.get()) {
                    pausedByNoisy.set(true)
                    transitionTo(AudioState.PAUSED_NOISY, "Casque débranché : audio mis en pause.")
                }
            }
        }
        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                appContext.registerReceiver(receiver, filter)
            }
            noisyReceiver = receiver
        } catch (_: Exception) {
        }
    }

    private fun unregisterNoisyReceiver() {
        val receiver = noisyReceiver ?: return
        noisyReceiver = null
        try {
            context?.applicationContext?.unregisterReceiver(receiver)
        } catch (_: Exception) {
        }
    }

    private fun registerDeviceCallback() {
        val appContext = context?.applicationContext ?: return
        if (deviceCallback != null) return
        val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                lastOutputRoute = detectOutputRoute(context)
            }
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                lastOutputRoute = detectOutputRoute(context)
            }
        }
        try {
            audioManager.registerAudioDeviceCallback(cb, Handler(Looper.getMainLooper()))
            deviceCallback = cb
        } catch (_: Exception) {
        }
    }

    private fun unregisterDeviceCallback() {
        val cb = deviceCallback ?: return
        deviceCallback = null
        try {
            val audioManager = context?.applicationContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            audioManager?.unregisterAudioDeviceCallback(cb)
        } catch (_: Exception) {
        }
    }

    private fun acquireWifiLock() {
        if (wifiLock != null || profile != AudioProfile.WIFI) return
        val appContext = context?.applicationContext ?: return
        try {
            val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            val lock = wifiManager.createWifiLock(mode, "rrr:game-audio")
            lock.setReferenceCounted(false)
            lock.acquire()
            wifiLock = lock
        } catch (_: Exception) {
        }
    }

    private fun releaseWifiLock() {
        try {
            wifiLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
        wifiLock = null
    }

    fun stop() {
        generation.incrementAndGet()
        val wasRunning = running.getAndSet(false)
        val socket = activeSocket
        val track = activeTrack
        val rx = rxThread
        val play = playThread
        rxThread = null
        playThread = null
        unregisterNoisyReceiver()
        unregisterDeviceCallback()
        abandonAudioFocus()
        if (wasRunning || socket != null || track != null) {
            socket?.close()
            try { rx?.join(250) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
            try { play?.join(250) } catch (_: InterruptedException) { Thread.currentThread().interrupt() }
            if (track != null && socket != null) {
                releaseResources(track, socket)
            }
            releaseWifiLock()
            activeSocket = null
            activeTrack = null
        }
        if (state != AudioState.ERROR) {
            transitionTo(AudioState.STOPPED)
        }
    }

    override fun close() {
        stop()
    }

    private fun releaseResources(track: AudioTrack, socket: DatagramSocket) {
        releaseWifiLock()
        try { track.stop() } catch (_: Exception) {}
        try { track.release() } catch (_: Exception) {}
        try { socket.close() } catch (_: Exception) {}
    }

    /**
     * Traitement de sortie pour le haut-parleur interne du téléphone :
     * - mixage mono (moyenne L+R) : le haut-parleur est mono, et la somme L+R non atténuée
     *   peut dépasser la pleine échelle et faire grésiller le mélangeur du téléphone,
     * - filtre passe-haut à 110 Hz (2e ordre, Butterworth) : retire les graves que la petite
     *   membrane ne peut pas reproduire et qui la font « grésiller », sans étouffer le médium,
     * - marge de -3 dB,
     * - écrêtage doux au-delà de 0,80 pleine échelle pour ne pas saturer l'amplificateur.
     * Traitement en place sur du PCM 16 bits stéréo entrelacé, sans allocation.
     */
    internal class SpeakerProtection(sampleRateHz: Int) {
        private val b0: Double
        private val b1: Double
        private val b2: Double
        private val a1: Double
        private val a2: Double
        private var z1 = 0.0
        private var z2 = 0.0

        init {
            val fs = sampleRateHz.coerceAtLeast(8_000).toDouble()
            val w0 = 2.0 * Math.PI * CUTOFF_HZ / fs
            val cos = Math.cos(w0)
            val alpha = Math.sin(w0) / (2.0 * Q)
            val a0 = 1.0 + alpha
            b0 = ((1.0 + cos) / 2.0) / a0
            b1 = (-(1.0 + cos)) / a0
            b2 = b0
            a1 = (-2.0 * cos) / a0
            a2 = (1.0 - alpha) / a0
        }

        fun reset() {
            z1 = 0.0
            z2 = 0.0
        }

        fun process(buffer: ByteArray, length: Int) {
            val frames = length / 4
            for (i in 0 until frames) {
                val base = i * 4
                val l = readSample(buffer, base).toDouble()
                val r = readSample(buffer, base + 2).toDouble()
                val mono = (l + r) * 0.5
                val y = b0 * mono + z1
                z1 = b1 * mono - a1 * y + z2
                z2 = b2 * mono - a2 * y
                val out = (softLimit(y * GAIN / FULL_SCALE) * FULL_SCALE).roundToInt()
                writeShortLe(buffer, base, out)
                writeShortLe(buffer, base + 2, out)
            }
        }

        private fun softLimit(value: Double): Double {
            val magnitude = abs(value)
            if (magnitude <= KNEE) return value
            val headroom = 1.0 - KNEE
            val limited = KNEE + headroom * kotlin.math.tanh((magnitude - KNEE) / headroom)
            return if (value < 0) -limited else limited
        }

        companion object {
            const val CUTOFF_HZ = 110.0
            private const val Q = 0.7071067811865476
            private const val GAIN = 0.70 // ~ -3 dB
            private const val KNEE = 0.80
            private const val FULL_SCALE = 32768.0
        }
    }

    /** Convertisseur linéaire stéréo léger pour les téléphones dont le taux natif != 48 kHz (§7.3). */
    internal class StereoRateConverter(
        srcRateHz: Int,
        dstRateHz: Int,
    ) {
        private val step = srcRateHz.toDouble() / dstRateHz.toDouble()
        private var pos = 0.0
        private var prevL = 0
        private var prevR = 0

        fun convert(srcBytes: ByteArray, srcLength: Int, dstBytes: ByteArray): Int {
            val srcFrames = srcLength / 4
            if (srcFrames <= 0) return 0
            val maxOutFrames = dstBytes.size / 4
            var outFrames = 0
            var p = pos
            while (outFrames < maxOutFrames) {
                val i0 = kotlin.math.floor(p).toInt()
                if (i0 + 1 >= srcFrames) break
                val frac = p - i0
                val l0 = if (i0 < 0) prevL else readSample(srcBytes, i0 * 4).toInt()
                val r0 = if (i0 < 0) prevR else readSample(srcBytes, i0 * 4 + 2).toInt()
                val l1 = readSample(srcBytes, (i0 + 1) * 4).toInt()
                val r1 = readSample(srcBytes, (i0 + 1) * 4 + 2).toInt()
                writeShortLe(dstBytes, outFrames * 4, (l0 + (l1 - l0) * frac).roundToInt())
                writeShortLe(dstBytes, outFrames * 4 + 2, (r0 + (r1 - r0) * frac).roundToInt())
                outFrames++
                p += step
            }
            prevL = readSample(srcBytes, (srcFrames - 1) * 4).toInt()
            prevR = readSample(srcBytes, (srcFrames - 1) * 4 + 2).toInt()
            pos = p - srcFrames
            return outFrames * 4
        }
    }

    /**
     * Tampon de gigue adaptatif stéréo 5 ms (zéro allocation sur le chemin chaud) :
     * - fenêtre de réordonnancement à emplacements fixes,
     * - support natif des marqueurs de silence et drapeaux de discontinuité,
     * - masquage de pertes (PLC) stéréo par autocorrélation + fondu doux vers le silence,
     * - re-préremplissage avec hystérésis (D2),
     * - cible adaptative RFC 3550 (montée rapide, descente après 30 s stables),
     * - régulateur PI Hermite ±0,5 % (stéréo en phase exacte, zone morte bit-exacte).
     */
    internal class AdaptiveJitterBuffer(
        capacityBytes: Int = JITTER_CAPACITY_BYTES,
        private val targetBytes: Int = JITTER_TARGET_BYTES,
        private val maxBytes: Int = JITTER_MAX_BYTES,
        private val frameBytes: Int = FRAME_BYTES,
        private val channels: Int = CHANNELS,
        private val fadeSamples: Int = FADE_SAMPLES,
        private val minTargetFrames: Int = AudioProfile.WIFI.minTargetFrames,
        private val maxTargetFrames: Int = AudioProfile.WIFI.maxTargetFrames,
        private val startupPhaseMs: Long = STARTUP_PHASE_MS,
        private val adaptiveTargetEnabled: Boolean = true,
        private val maxRebufferWaitFrames: Int = MAX_REBUFFER_WAIT_FRAMES,
        private val frameDurationMs: Int = FRAME_DURATION_MS,
    ) {
        private val frameSamplesPerChannel = frameBytes / (channels * 2)
        private val frameSamplesInterleaved = frameSamplesPerChannel * channels
        private val slotCount = nextPowerOfTwo((capacityBytes / frameBytes).coerceAtLeast(32))
        private val slotMask = slotCount - 1
        private val slots = Array(slotCount) { ByteArray(frameBytes) }
        private val slotSeq = IntArray(slotCount)
        private val slotOccupied = BooleanArray(slotCount)
        private val slotSilent = BooleanArray(slotCount)
        private val slotDiscontinuity = BooleanArray(slotCount)

        // Ring d'échantillons entrelacés (toujours aligné sur `channels`).
        private val sampleRingFrames = frameSamplesPerChannel * 16
        private val sampleRing = ShortArray(sampleRingFrames * channels)
        private var sampleReadFrame = 0
        private var sampleWriteFrame = 0
        private var sampleAvailableFrames = 0

        // Historique des derniers 20 ms pour le PLC et le fondu enchaîné.
        private val historyFrames = frameSamplesPerChannel * 4
        private val history = ShortArray(historyFrames * channels)
        private val historyMono = ShortArray(historyFrames)
        private val plcTemplate = ShortArray(historyFrames * channels)
        private val pullScratch = ShortArray(frameSamplesInterleaved)
        private val plcScratch = ShortArray(frameSamplesInterleaved)
        private val renderScratch = ShortArray(frameSamplesInterleaved)
        private val prevInterp = DoubleArray(channels)
        private val lastRendered = ShortArray(channels)

        private val lock = Any()
        private var initialized = false
        private var expectedSeq = 0
        private var bufferedFrames = 0
        private var lastPacketTimeMs = 0L
        private var hasLastArrival = false
        private var lastSeqSeen = 0
        private var lastSeqArrivalMs = 0L

        private var prefilling = true
        private var rebufferWaitedFrames = 0
        private var consecutiveLosses = 0
        private var fadeOutGain = 1.0f
        private var plcPeriod = 0
        private var plcPhase = 0
        private var needCrossfade = false

        private val baseTargetFrames = (targetBytes / frameBytes).coerceAtLeast(1)
        private val effectiveMinTarget = minOf(minTargetFrames, baseTargetFrames).coerceAtLeast(1)
        private val effectiveMaxTarget = maxOf(maxTargetFrames, baseTargetFrames)
        private val maxFrames = maxOf(baseTargetFrames + 2, maxBytes / frameBytes)
        private var jitterMs = 0.0
        private var targetFramesFloat = baseTargetFrames.toDouble()
        private var stablePackets = 0

        private var smoothedLevelFrames = baseTargetFrames.toDouble()
        private val levelWindowSize = (DRIFT_LEVEL_WINDOW_MS / frameDurationMs).coerceAtLeast(1)
        private val levelWindow = DoubleArray(levelWindowSize)
        private var levelWindowIndex = 0
        private var levelWindowFilled = 0
        private var underrunRaisedTarget = false
        private val underrunTargetCeilingFrames = (UNDERRUN_TARGET_CEILING_MS / frameDurationMs).coerceAtLeast(1)
        private val playbackMaxTarget = maxOf(effectiveMaxTarget, underrunTargetCeilingFrames)
        private var driftRatio = 1.0
        private var driftIntegral = 0.0
        private var resamplePhase = 0.0

        @Volatile var receivedPackets: Long = 0; private set
        @Volatile var lostPackets: Long = 0; private set
        @Volatile var outOfOrderPackets: Long = 0; private set
        @Volatile var redundancyRecovered: Long = 0; private set
        @Volatile var silenceFrames: Long = 0; private set
        @Volatile var underrunCount: Long = 0; private set
        @Volatile var catchUpCount: Long = 0; private set
        @Volatile var repeatCount: Long = 0; private set
        @Volatile var concealedFrames: Long = 0; private set
        @Volatile var currentDriftPpm: Int = 0; private set
        @Volatile private var minAvailableBytes: Int = Int.MAX_VALUE
        @Volatile private var maxAvailableBytes: Int = 0
        @Volatile private var firstPacketAtMs: Long = -1L

        fun elapsedMs(): Long {
            val first = firstPacketAtMs
            if (first < 0) return 0
            return (System.nanoTime() / 1_000_000L - first).coerceAtLeast(0)
        }

        fun minBufferMs(): Int {
            val min = minAvailableBytes
            return if (min == Int.MAX_VALUE) 0 else min * frameDurationMs / frameBytes
        }

        fun maxBufferMs(): Int = maxAvailableBytes * frameDurationMs / frameBytes
        fun targetBufferMs(): Int = synchronized(lock) { targetFramesFloat.roundToInt() * frameDurationMs }
        fun smoothedBufferMs(): Int = synchronized(lock) { (smoothedLevelFrames * frameDurationMs).roundToInt() }
        fun isPrefilling(): Boolean = synchronized(lock) { prefilling }
        fun availableFrames(): Int = synchronized(lock) { bufferedFrames }
        fun availableBytes(): Int = synchronized(lock) { (bufferedFrames * frameBytes) + (sampleAvailableFrames * channels * 2) }
        fun lostOrOutOfOrderPackets(): Long = lostPackets + outOfOrderPackets

        fun isReadyForPlayback(extraFrames: Int = 0): Boolean = synchronized(lock) {
            val needed = targetFramesFloat.roundToInt().coerceIn(effectiveMinTarget, playbackMaxTarget) + extraFrames.coerceAtLeast(0)
            bufferedFrames >= needed.coerceAtMost(slotCount - 2)
        }

        fun isStartupPhase(): Boolean {
            if (startupPhaseMs <= 0) return false
            val first = firstPacketAtMs
            if (first < 0) return true
            return System.nanoTime() / 1_000_000L - first <= startupPhaseMs
        }

        fun writePcmFrame(
            seq: Int,
            pcm: ByteArray,
            length: Int,
            arrivalTimeMs: Long = System.nanoTime() / 1_000_000L,
            isSilence: Boolean = false,
            discontinuity: Boolean = false,
            isRedundancy: Boolean = false,
        ) {
            if (!isSilence && length != frameBytes) return
            synchronized(lock) {
                if (initialized && bufferedFrames == 0 && sampleAvailableFrames == 0 &&
                    arrivalTimeMs - lastPacketTimeMs > SEQ_RESET_TIMEOUT_MS
                ) {
                    resetStreamLocked()
                }
                if (firstPacketAtMs < 0) firstPacketAtMs = arrivalTimeMs

                if (!initialized) {
                    initialized = true
                    expectedSeq = seq
                    lastSeqSeen = seq
                    lastSeqArrivalMs = arrivalTimeMs
                    hasLastArrival = true
                    lastPacketTimeMs = arrivalTimeMs
                    insertSlotLocked(seq, pcm, isSilence, discontinuity)
                    receivedPackets++
                    if (isSilence) silenceFrames++
                    updateLevelStatsLocked()
                    return
                }

                if (!isRedundancy && hasLastArrival) {
                    val seqDelta = seq - lastSeqSeen
                    if (seqDelta in 1..16) {
                        val expectedElapsedMs = seqDelta * frameDurationMs.toDouble()
                        val actualElapsedMs = (arrivalTimeMs - lastSeqArrivalMs).toDouble()
                        jitterMs += (abs(actualElapsedMs - expectedElapsedMs) - jitterMs) / 16.0
                        updateAdaptiveTargetLocked()
                        lastSeqSeen = seq
                        lastSeqArrivalMs = arrivalTimeMs
                    } else if (seqDelta > 16) {
                        lastSeqSeen = seq
                        lastSeqArrivalMs = arrivalTimeMs
                    }
                }

                val diff = seq - expectedSeq
                if (diff < 0) {
                    if (!isRedundancy) outOfOrderPackets++
                    return
                }
                if (diff >= slotCount) {
                    val missing = (diff - slotCount + 1).coerceAtLeast(1)
                    flushSlotsLocked()
                    lostPackets += missing.toLong()
                    expectedSeq = seq
                    needCrossfade = true
                }

                val idx = seq and slotMask
                if (slotOccupied[idx] && slotSeq[idx] == seq) {
                    if (!isRedundancy) outOfOrderPackets++
                    return
                }
                if (slotOccupied[idx] && slotSeq[idx] != seq) {
                    outOfOrderPackets++
                    bufferedFrames--
                }

                insertSlotLocked(seq, pcm, isSilence, discontinuity)
                lastPacketTimeMs = arrivalTimeMs
                if (isRedundancy) redundancyRecovered++
                else receivedPackets++
                if (isSilence) silenceFrames++
                updateLevelStatsLocked()
            }
        }

        fun readFrame(
            dst: ByteArray,
            lastFrame: ByteArray,
            resumeFade: Boolean = false,
        ): Boolean = synchronized(lock) {
            if (dst.size != frameBytes) return@synchronized false

            val targetNow = targetFramesFloat.roundToInt().coerceIn(effectiveMinTarget, playbackMaxTarget)
            if (prefilling) {
                if (bufferedFrames >= targetNow) {
                    prefilling = false
                    rebufferWaitedFrames = 0
                    consecutiveLosses = 0
                    fadeOutGain = 1.0f
                    plcPeriod = 0
                    plcPhase = 0
                    needCrossfade = true
                    smoothedLevelFrames = bufferedFrames.toDouble()
                    resamplePhase = 0.0
                    driftRatio = 1.0
                    currentDriftPpm = 0
                } else if (bufferedFrames > 0 && rebufferWaitedFrames >= maxRebufferWaitFrames) {
                    prefilling = false
                    rebufferWaitedFrames = 0
                    needCrossfade = true
                } else {
                    if (bufferedFrames > 0) rebufferWaitedFrames++
                    return@synchronized false
                }
            }

            if (resumeFade) needCrossfade = true
            if (bufferedFrames > maxFrames) {
                performSilentCatchUpLocked(targetNow)
            }

            val neededFrames = frameSamplesPerChannel + 6
            while (sampleAvailableFrames < neededFrames) {
                if (!pullNextFrameLocked()) break
            }

            if (sampleAvailableFrames < frameSamplesPerChannel) {
                sampleReadFrame = 0
                sampleWriteFrame = 0
                sampleAvailableFrames = 0
                prefilling = true
                rebufferWaitedFrames = 0
                underrunCount++
                // Tampon vide : on remet le PI à zéro (pas d'accélération résiduelle) et on
                // relève la cible au-dessus des pics récents pour absorber les rafales.
                driftIntegral = 0.0
                driftRatio = 1.0
                currentDriftPpm = 0
                resamplePhase = 0.0
                if (adaptiveTargetEnabled) {
                    val peakFrames = recentPeakFramesLocked()
                    val raised = minOf(
                        peakFrames + UNDERRUN_TARGET_MARGIN_MS.toDouble() / frameDurationMs,
                        underrunTargetCeilingFrames.toDouble(),
                    )
                    if (raised > targetFramesFloat) {
                        targetFramesFloat = raised
                        underrunRaisedTarget = true
                    }
                    stablePackets = 0
                }
                return@synchronized false
            }

            updateDriftControllerLocked(targetNow)

            val bitExact = driftRatio == 1.0 && resamplePhase == 0.0 && !needCrossfade
            if (bitExact) {
                popFramesExactLocked(renderScratch, frameSamplesPerChannel)
                val lastBase = (frameSamplesPerChannel - 1) * channels
                for (c in 0 until channels) {
                    prevInterp[c] = renderScratch[lastBase + c].toDouble()
                }
            } else {
                renderResampledLocked(renderScratch, frameSamplesPerChannel)
                if (needCrossfade) {
                    crossfadeFromLastFrameLocked(renderScratch, lastFrame)
                    needCrossfade = false
                }
            }

            pushHistoryLocked(renderScratch, frameSamplesPerChannel)
            val tailBase = (frameSamplesPerChannel - 1) * channels
            for (c in 0 until channels) {
                lastRendered[c] = renderScratch[tailBase + c]
            }
            for (i in 0 until frameSamplesInterleaved) {
                val s = renderScratch[i].toInt()
                dst[i * 2] = (s and 0xff).toByte()
                dst[i * 2 + 1] = ((s shr 8) and 0xff).toByte()
            }
            updateLevelStatsLocked()
            true
        }

        private fun updateAdaptiveTargetLocked() {
            if (!adaptiveTargetEnabled) return
            val desired = ceil((jitterMs * 2.5) / frameDurationMs).toInt() + 2
            val clamped = desired.coerceIn(effectiveMinTarget, effectiveMaxTarget).toDouble()
            if (clamped > targetFramesFloat) {
                targetFramesFloat = clamped
                stablePackets = 0
                underrunRaisedTarget = false
            } else {
                stablePackets++
                // §4.4 : ne redescendre la cible qu'après 30 s stables.
                val floor = maxOf(effectiveMinTarget.toDouble(), clamped)
                if (stablePackets >= stablePacketsBeforeDecay() && targetFramesFloat > floor) {
                    // Cible relevée après un underrun : redescente encore plus lente.
                    val step = if (underrunRaisedTarget) UNDERRUN_TARGET_DECAY_STEP else TARGET_DECAY_STEP
                    targetFramesFloat = maxOf(floor, targetFramesFloat - step)
                    if (targetFramesFloat <= floor) underrunRaisedTarget = false
                }
            }
        }

        private fun stablePacketsBeforeDecay(): Int = (30_000 / frameDurationMs)

        private fun recentMinFramesLocked(fallback: Double): Double {
            if (levelWindowFilled == 0) return fallback
            var minLevel = Double.MAX_VALUE
            for (i in 0 until levelWindowFilled) {
                val v = levelWindow[i]
                if (v < minLevel) minLevel = v
            }
            return minLevel
        }

        private fun recentPeakFramesLocked(): Double {
            var peak = 0.0
            for (i in 0 until levelWindowFilled) {
                val v = levelWindow[i]
                if (v > peak) peak = v
            }
            return peak
        }

        private fun updateDriftControllerLocked(targetNow: Int) {
            val totalFrames = bufferedFrames + (sampleAvailableFrames.toDouble() / frameSamplesPerChannel)
            smoothedLevelFrames = (smoothedLevelFrames * 0.96) + (totalFrames * 0.04)
            levelWindow[levelWindowIndex] = totalFrames
            levelWindowIndex = (levelWindowIndex + 1) % levelWindowSize
            if (levelWindowFilled < levelWindowSize) levelWindowFilled++

            // Mesure = minimum récent (~500 ms) : quand le tampon frôle 0 ms entre deux
            // rafales, le régulateur ne doit pas accélérer la lecture.
            val error = recentMinFramesLocked(totalFrames) - targetNow
            val deadband = DRIFT_DEADBAND_FRAMES
            if (error * driftIntegral < 0.0) driftIntegral *= 0.92

            val targetRatio: Double
            if (abs(error) <= deadband) {
                if (abs(driftIntegral) < 0.00005 && abs(driftRatio - 1.0) < 0.00005) {
                    driftRatio = 1.0
                    resamplePhase = 0.0
                    currentDriftPpm = 0
                    return
                }
                targetRatio = (1.0 + driftIntegral).coerceIn(1.0 - MAX_DRIFT_RATIO, 1.0 + MAX_DRIFT_RATIO)
            } else {
                val activeError = if (error > 0) error - deadband else error + deadband
                if (!isStartupPhase() && abs(error) < maxFrames * 0.6 && bufferedFrames > 0) {
                    driftIntegral = (driftIntegral + activeError * DRIFT_KI)
                        .coerceIn(-MAX_DRIFT_INTEGRAL, MAX_DRIFT_INTEGRAL)
                }
                targetRatio = (1.0 + activeError * DRIFT_KP + driftIntegral)
                    .coerceIn(1.0 - MAX_DRIFT_RATIO, 1.0 + MAX_DRIFT_RATIO)
            }

            val delta = (targetRatio - driftRatio).coerceIn(-DRIFT_MAX_SLEW_PER_FRAME, DRIFT_MAX_SLEW_PER_FRAME)
            driftRatio += delta
            if (abs(driftRatio - 1.0) < 0.00001 && abs(targetRatio - 1.0) < 0.00001) {
                driftRatio = 1.0
                resamplePhase = 0.0
            }
            currentDriftPpm = ((driftRatio - 1.0) * 1_000_000.0).roundToInt()
        }

        private fun performSilentCatchUpLocked(targetNow: Int) {
            val dropTarget = (bufferedFrames - targetNow).coerceAtLeast(1)
            var bestDrop = dropTarget
            var bestEnergy = Double.MAX_VALUE
            val searchStart = (dropTarget - 4).coerceAtLeast(1)
            val searchEnd = minOf(bufferedFrames - 1, dropTarget + 4)
            for (skip in searchStart..searchEnd) {
                val candidateSeq = expectedSeq + skip
                val idx = candidateSeq and slotMask
                if (slotOccupied[idx] && slotSeq[idx] == candidateSeq) {
                    val energy = if (slotSilent[idx]) 0.0 else frameEnergy(slots[idx])
                    if (energy < bestEnergy) {
                        bestEnergy = energy
                        bestDrop = skip
                    }
                }
            }

            var dropped = 0
            while (dropped < bestDrop) {
                val idx = expectedSeq and slotMask
                if (slotOccupied[idx] && slotSeq[idx] == expectedSeq) {
                    slotOccupied[idx] = false
                    bufferedFrames--
                }
                expectedSeq++
                dropped++
            }
            sampleReadFrame = 0
            sampleWriteFrame = 0
            sampleAvailableFrames = 0
            resamplePhase = 0.0
            needCrossfade = true
            catchUpCount++
            smoothedLevelFrames = bufferedFrames.toDouble()
            levelWindowIndex = 0
            levelWindowFilled = 0
            driftIntegral *= 0.25
        }

        private fun pullNextFrameLocked(): Boolean {
            if (bufferedFrames <= 0) return false
            val idx = expectedSeq and slotMask
            if (slotOccupied[idx] && slotSeq[idx] == expectedSeq) {
                val isSilent = slotSilent[idx]
                val isDisc = slotDiscontinuity[idx]
                val bytes = slots[idx]
                slotOccupied[idx] = false
                bufferedFrames--
                expectedSeq++
                if (isSilent) {
                    java.util.Arrays.fill(pullScratch, 0)
                } else {
                    for (i in 0 until frameSamplesInterleaved) {
                        pullScratch[i] = readSample(bytes, i * 2)
                    }
                }
                if (consecutiveLosses > 0 || isDisc) {
                    crossfadeInInterleaved(pullScratch, channels, lastFrameInRingOrHistoryLocked(), minOf(fadeSamples, frameSamplesPerChannel))
                    consecutiveLosses = 0
                    fadeOutGain = 1.0f
                    plcPeriod = 0
                    plcPhase = 0
                }
                pushFramesLocked(pullScratch, frameSamplesPerChannel)
                return true
            }

            lostPackets++
            concealedFrames++
            expectedSeq++
            consecutiveLosses++
            generatePlcFrameLocked(plcScratch)
            pushFramesLocked(plcScratch, frameSamplesPerChannel)
            return true
        }

        private fun generatePlcFrameLocked(dst: ShortArray) {
            val maxShortPlcFrames = maxOf(1, 20 / frameDurationMs) // 20 ms
            val fadeFramesCount = maxOf(1, 40 / frameDurationMs) // 40 ms
            val lastSample = lastFrameInRingOrHistoryLocked()
            if (consecutiveLosses <= maxShortPlcFrames) {
                if (consecutiveLosses == 1) {
                    val period = estimatePitchPeriod(historyMono, historyFrames)
                    plcPeriod = period
                    plcPhase = 0
                    if (period > 0) {
                        // Fige la période exacte dans plcTemplate avec fondu circulaire
                        // de la fin vers le pré-début (startRef - overlap .. startRef - 1)
                        // pour une boucle mathématiquement continue sans clic au rebouclage.
                        val startRef = historyFrames - period
                        System.arraycopy(history, startRef * channels, plcTemplate, 0, period * channels)
                        val overlap = minOf(24, period / 4, startRef)
                        for (j in 0 until overlap) {
                            val w = (j + 1).toFloat() / (overlap + 1)
                            val dstFrame = period - overlap + j
                            val tailFrame = historyFrames - overlap + j
                            val preHeadFrame = startRef - overlap + j
                            for (c in 0 until channels) {
                                val sTail = history[tailFrame * channels + c].toFloat()
                                val sPre = history[preHeadFrame * channels + c].toFloat()
                                plcTemplate[dstFrame * channels + c] = (sTail * (1f - w) + sPre * w)
                                    .roundToInt()
                                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                            }
                        }
                    }
                }
                val period = plcPeriod
                if (period <= 0) {
                    val step = 1f / (frameSamplesPerChannel * fadeFramesCount)
                    for (f in 0 until frameSamplesPerChannel) {
                        fadeOutGain = (fadeOutGain - step).coerceAtLeast(0f)
                        for (c in 0 until channels) {
                            dst[f * channels + c] = (lastSample[c] * fadeOutGain).roundToInt()
                                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                        }
                    }
                    return
                }
                // Curseur continu dans plcTemplate figé (style ITU G.711 Appendix I).
                val decayPerSample = 0.15f / frameSamplesPerChannel
                val isFirstLost = consecutiveLosses == 1
                for (f in 0 until frameSamplesPerChannel) {
                    val refFrame = plcPhase
                    plcPhase = (plcPhase + 1) % period
                    fadeOutGain = (fadeOutGain - decayPerSample * fadeOutGain).coerceAtLeast(0.05f)
                    for (c in 0 until channels) {
                        val sCurr = plcTemplate[refFrame * channels + c].toFloat()
                        dst[f * channels + c] = (sCurr * fadeOutGain)
                            .roundToInt()
                            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                    }
                }
                if (isFirstLost) {
                    crossfadeInInterleaved(dst, channels, lastSample, minOf(fadeSamples, frameSamplesPerChannel))
                }
            } else {
                val step = 1f / (frameSamplesPerChannel * fadeFramesCount)
                for (f in 0 until frameSamplesPerChannel) {
                    fadeOutGain = (fadeOutGain - step).coerceAtLeast(0f)
                    val g = if (consecutiveLosses == maxShortPlcFrames + 1 && f < fadeSamples) {
                        (1f - f.toFloat() / fadeSamples) * fadeOutGain
                    } else {
                        0f
                    }
                    for (c in 0 until channels) {
                        dst[f * channels + c] = (lastSample[c] * g).roundToInt()
                            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                    }
                }
            }
        }

        private val tempLast = ShortArray(channels)
        private fun lastFrameInRingOrHistoryLocked(): ShortArray {
            if (sampleAvailableFrames > 0) {
                val f = (sampleWriteFrame - 1 + sampleRingFrames) % sampleRingFrames
                for (c in 0 until channels) tempLast[c] = sampleRing[f * channels + c]
            } else {
                val f = historyFrames - 1
                for (c in 0 until channels) tempLast[c] = history[f * channels + c]
            }
            return tempLast
        }

        private fun insertSlotLocked(seq: Int, pcm: ByteArray, isSilence: Boolean, discontinuity: Boolean) {
            val idx = seq and slotMask
            if (!isSilence) {
                System.arraycopy(pcm, 0, slots[idx], 0, frameBytes)
            }
            slotSeq[idx] = seq
            slotOccupied[idx] = true
            slotSilent[idx] = isSilence
            slotDiscontinuity[idx] = discontinuity
            bufferedFrames++
        }

        private fun flushSlotsLocked() {
            for (i in 0 until slotCount) slotOccupied[i] = false
            bufferedFrames = 0
            sampleReadFrame = 0
            sampleWriteFrame = 0
            sampleAvailableFrames = 0
        }

        private fun resetStreamLocked() {
            flushSlotsLocked()
            initialized = false
            hasLastArrival = false
            prefilling = true
            rebufferWaitedFrames = 0
            consecutiveLosses = 0
            fadeOutGain = 1.0f
            plcPeriod = 0
            plcPhase = 0
            resamplePhase = 0.0
            driftRatio = 1.0
            driftIntegral = 0.0
            currentDriftPpm = 0
            levelWindowIndex = 0
            levelWindowFilled = 0
            underrunRaisedTarget = false
            needCrossfade = false
        }

        private fun pushFramesLocked(src: ShortArray, countFrames: Int) {
            for (f in 0 until countFrames) {
                if (sampleAvailableFrames >= sampleRingFrames) {
                    sampleReadFrame = (sampleReadFrame + 1) % sampleRingFrames
                    sampleAvailableFrames--
                }
                val dstBase = sampleWriteFrame * channels
                val srcBase = f * channels
                for (c in 0 until channels) sampleRing[dstBase + c] = src[srcBase + c]
                sampleWriteFrame = (sampleWriteFrame + 1) % sampleRingFrames
                sampleAvailableFrames++
            }
        }

        private fun popFramesExactLocked(dst: ShortArray, countFrames: Int) {
            for (f in 0 until countFrames) {
                val srcBase = sampleReadFrame * channels
                val dstBase = f * channels
                for (c in 0 until channels) dst[dstBase + c] = sampleRing[srcBase + c]
                sampleReadFrame = (sampleReadFrame + 1) % sampleRingFrames
                sampleAvailableFrames--
            }
        }

        private fun peekChannelLocked(frameOffset: Int, channel: Int): Double {
            val f = (sampleReadFrame + frameOffset) % sampleRingFrames
            return sampleRing[f * channels + channel].toDouble()
        }

        private fun renderResampledLocked(dst: ShortArray, countFrames: Int) {
            val step = driftRatio
            var pos = resamplePhase
            for (f in 0 until countFrames) {
                val intPos = pos.toInt()
                val frac = pos - intPos
                val dstBase = f * channels
                if (intPos + 2 >= sampleAvailableFrames) {
                    val safeFrame = minOf(intPos, (sampleAvailableFrames - 1).coerceAtLeast(0))
                    for (c in 0 until channels) {
                        dst[dstBase + c] = if (sampleAvailableFrames > 0) {
                            peekChannelLocked(safeFrame, c).roundToInt()
                                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                        } else 0
                    }
                } else {
                    for (c in 0 until channels) {
                        val ym1 = if (intPos == 0) prevInterp[c] else peekChannelLocked(intPos - 1, c)
                        val y0 = peekChannelLocked(intPos, c)
                        val y1 = peekChannelLocked(intPos + 1, c)
                        val y2 = peekChannelLocked(intPos + 2, c)
                        dst[dstBase + c] = hermite4(ym1, y0, y1, y2, frac)
                            .roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                    }
                }
                pos += step
            }

            val consume = minOf(pos.toInt(), sampleAvailableFrames)
            if (consume > 0) {
                val lastFrameIdx = (sampleReadFrame + consume - 1) % sampleRingFrames
                for (c in 0 until channels) {
                    prevInterp[c] = sampleRing[lastFrameIdx * channels + c].toDouble()
                }
                sampleReadFrame = (sampleReadFrame + consume) % sampleRingFrames
                sampleAvailableFrames -= consume
            }
            resamplePhase = (pos - consume).coerceAtLeast(0.0)
        }

        private fun crossfadeFromLastFrameLocked(dst: ShortArray, lastFrame: ByteArray) {
            val mixCount = minOf(fadeSamples, frameSamplesPerChannel)
            if (mixCount <= 0) return
            for (c in 0 until channels) {
                val previous = if (lastFrame.size >= channels * 2) {
                    readSample(lastFrame, lastFrame.size - (channels - c) * 2).toInt()
                } else lastRendered[c].toInt()
                for (f in 0 until mixCount) {
                    val idx = f * channels + c
                    val t = (f + 1).toFloat() / mixCount
                    dst[idx] = (previous * (1f - t) + dst[idx] * t)
                        .roundToInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                }
            }
        }

        private fun pushHistoryLocked(src: ShortArray, countFrames: Int) {
            val countSamples = countFrames * channels
            val totalSamples = historyFrames * channels
            if (countFrames >= historyFrames) {
                System.arraycopy(src, countSamples - totalSamples, history, 0, totalSamples)
            } else {
                val keepSamples = totalSamples - countSamples
                System.arraycopy(history, countSamples, history, 0, keepSamples)
                System.arraycopy(src, 0, history, keepSamples, countSamples)
            }
            // Mise à jour de la piste mono d'analyse pour l'autocorrélation PLC.
            val shift = countFrames.coerceAtMost(historyFrames)
            if (shift < historyFrames) {
                System.arraycopy(historyMono, shift, historyMono, 0, historyFrames - shift)
            }
            val startDst = (historyFrames - shift).coerceAtLeast(0)
            for (i in 0 until shift) {
                val srcBase = (countFrames - shift + i) * channels
                var sum = 0
                for (c in 0 until channels) sum += src[srcBase + c]
                historyMono[startDst + i] = (sum / channels).toShort()
            }
        }

        private fun updateLevelStatsLocked() {
            val totalBytes = (bufferedFrames * frameBytes) + (sampleAvailableFrames * channels * 2)
            if (totalBytes < minAvailableBytes) minAvailableBytes = totalBytes
            if (totalBytes > maxAvailableBytes) maxAvailableBytes = totalBytes
        }
    }

    companion object {
        const val DEFAULT_PORT = 45802
        const val SAMPLE_RATE_HZ = GameAudioProtocol.SAMPLE_RATE_HZ // 48 000 Hz
        const val CHANNELS = GameAudioProtocol.CHANNELS_STEREO // 2
        const val FRAME_DURATION_MS = GameAudioProtocol.FRAME_DURATION_MS // 5 ms
        const val FRAME_SAMPLES_PER_CHANNEL = GameAudioProtocol.FRAME_SAMPLES_PER_CHANNEL // 240
        const val FRAME_SAMPLES = FRAME_SAMPLES_PER_CHANNEL * CHANNELS // 480 échantillons entrelacés
        const val FRAME_BYTES = GameAudioProtocol.FRAME_PCM_BYTES // 960 octets PCM 16 bits stéréo
        const val PACKET_BYTES = GameAudioProtocol.AUDIO_PACKET_BYTES // 994 octets chiffrés v2
        const val STARTUP_PHASE_MS = 5_000L
        const val JITTER_TARGET_BYTES = FRAME_BYTES * 14 // 70 ms cible Wi-Fi par défaut
        const val JITTER_MAX_BYTES = FRAME_BYTES * 64 // 320 ms
        const val JITTER_CAPACITY_BYTES = FRAME_BYTES * 128 // 640 ms
        const val TRACK_MIN_FRAMES = 24 // 120 ms tampon AudioTrack initial (24 × 5 ms, adapté au HAL 40 ms TECNO BG6m)
        const val TRACK_MAX_FRAMES = 48 // 240 ms plafond agrandissement automatique
        const val SOCKET_RECEIVE_BUFFER_BYTES = 256 * 1024
        const val FADE_SAMPLES = SAMPLE_RATE_HZ * 5 / 2000 // 120 échantillons/canal = 2,5 ms
        const val SEQ_RESET_TIMEOUT_MS = 500L
        const val PREFILL_TIMEOUT_MS = 2_000L
        const val MAX_REBUFFER_WAIT_FRAMES = 100 // 500 ms max en re-préremplissage
        const val DIAG_INTERVAL_MS = 500L
        private const val KEEPALIVE_INTERVAL_MS = 1_500L
        private const val TRACK_GROW_COOLDOWN_MS = 1_000L

        const val MAX_DRIFT_RATIO = 0.005 // ±0,5 %
        private const val MAX_DRIFT_INTEGRAL = 0.005
        private const val DRIFT_DEADBAND_FRAMES = 1.0
        private const val DRIFT_KP = 0.0012
        private const val DRIFT_KI = 0.000006
        private const val DRIFT_MAX_SLEW_PER_FRAME = 0.00004
        private const val TARGET_DECAY_STEP = 0.01
        private const val DRIFT_LEVEL_WINDOW_MS = 500
        private const val UNDERRUN_TARGET_MARGIN_MS = 20
        private const val UNDERRUN_TARGET_CEILING_MS = 150
        private const val UNDERRUN_TARGET_DECAY_STEP = 0.002

        internal fun setUrgentAudioPriority() {
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
            } catch (_: Exception) {
            }
        }

        internal fun writeAll(
            track: AudioTrack,
            buffer: ByteArray,
            totalBytes: Int,
            runningFlag: AtomicBoolean,
        ): Boolean {
            var offset = 0
            while (offset < totalBytes && runningFlag.get()) {
                val written = track.write(buffer, offset, totalBytes - offset, AudioTrack.WRITE_BLOCKING)
                if (written <= 0) return false
                offset += written
            }
            return offset == totalBytes
        }

        internal fun readTrackUnderrunCount(track: AudioTrack): Long =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                try { track.underrunCount.toLong() } catch (_: Exception) { 0L }
            } else 0L

        internal fun queryNativeSampleRateHz(context: Context?): Int {
            val appContext = context?.applicationContext ?: return SAMPLE_RATE_HZ
            return try {
                val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return SAMPLE_RATE_HZ
                am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: SAMPLE_RATE_HZ
            } catch (_: Exception) {
                SAMPLE_RATE_HZ
            }
        }

        internal fun findUsbTetheringInterfaceName(): String? {
            return try {
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
                for (iface in interfaces) {
                    val name = iface.name.lowercase()
                    if (iface.isUp && (name.startsWith("rndis") || name.startsWith("usb") || name.startsWith("ncm"))) {
                        return iface.name
                    }
                }
                null
            } catch (_: Exception) {
                null
            }
        }

        internal fun detectOutputRoute(context: Context?): String {
            val appContext = context?.applicationContext ?: return "unknown"
            return try {
                val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return "unknown"
                val devices = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                when {
                    devices.any {
                        it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                            it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                            it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                            it.type == AudioDeviceInfo.TYPE_USB_DEVICE
                    } -> "wired"
                    devices.any {
                        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                    } -> "bt"
                    devices.any { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER } -> "speaker"
                    else -> "other"
                }
            } catch (_: Exception) {
                "unknown"
            }
        }

        internal fun hermite4(y0: Double, y1: Double, y2: Double, y3: Double, t: Double): Double {
            val c0 = y1
            val c1 = 0.5 * (y2 - y0)
            val c2 = y0 - 2.5 * y1 + 2.0 * y2 - 0.5 * y3
            val c3 = 0.5 * (y3 - y0) + 1.5 * (y1 - y2)
            return ((c3 * t + c2) * t + c1) * t + c0
        }

        internal fun estimatePitchPeriod(historyMono: ShortArray, length: Int): Int {
            val minPeriod = 48
            val maxPeriod = minOf(480, length / 2)
            val window = 160
            if (length < maxPeriod + window) return 0

            val tailStart = length - window
            var tailEnergy = 0.0
            var k = 0
            while (k < window) {
                val s = historyMono[tailStart + k].toDouble()
                tailEnergy += s * s
                k += 2
            }
            if (tailEnergy < 5e3) return 0

            var bestPeriod = 0
            var bestScore = 0.25
            for (period in minPeriod..maxPeriod) {
                val refStart = tailStart - period
                var corr = 0.0
                var refEnergy = 0.0
                var i = 0
                while (i < window) {
                    val a = historyMono[tailStart + i].toDouble()
                    val b = historyMono[refStart + i].toDouble()
                    corr += a * b
                    refEnergy += b * b
                    i += 2
                }
                val denom = sqrt(tailEnergy * refEnergy)
                if (denom > 1.0) {
                    val score = corr / denom
                    if (score > bestScore) {
                        bestScore = score
                        bestPeriod = period
                    }
                }
            }
            return bestPeriod
        }

        internal fun frameEnergy(bytes: ByteArray): Double {
            var sum = 0.0
            var i = 0
            while (i + 1 < bytes.size) {
                val s = readSample(bytes, i).toDouble()
                sum += s * s
                i += 2
            }
            return sum
        }

        internal fun crossfadeInInterleaved(
            dst: ShortArray,
            channels: Int,
            previousFrame: ShortArray,
            fadeFrames: Int,
        ) {
            val totalFrames = dst.size / channels
            val n = minOf(fadeFrames, totalFrames)
            if (n <= 0) return
            for (c in 0 until channels) {
                val prev = previousFrame[c].toFloat()
                for (f in 0 until n) {
                    val idx = f * channels + c
                    val t = (f + 1).toFloat() / n
                    dst[idx] = (prev * (1f - t) + dst[idx] * t)
                        .roundToInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                }
            }
        }

        internal fun writeFadeOutFrameStereo(
            destination: ByteArray,
            lastFrame: ByteArray,
            fadeFrames: Int = FADE_SAMPLES,
        ) {
            java.util.Arrays.fill(destination, 0)
            val totalFrames = destination.size / 4
            val n = minOf(fadeFrames, totalFrames)
            if (n <= 0 || lastFrame.size < 4) return
            val startL = readSample(lastFrame, lastFrame.size - 4).toFloat()
            val startR = readSample(lastFrame, lastFrame.size - 2).toFloat()
            for (f in 0 until n) {
                val gain = 1f - (f.toFloat() / n)
                writeShortLe(destination, f * 4, (startL * gain).roundToInt())
                writeShortLe(destination, f * 4 + 2, (startR * gain).roundToInt())
            }
        }

        internal fun readSample(buffer: ByteArray, byteIndex: Int): Short =
            ((buffer[byteIndex].toInt() and 0xff) or (buffer[byteIndex + 1].toInt() shl 8)).toShort()

        private fun writeShortLe(dst: ByteArray, byteIndex: Int, value: Int) {
            val clamped = value.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            dst[byteIndex] = (clamped and 0xff).toByte()
            dst[byteIndex + 1] = ((clamped shr 8) and 0xff).toByte()
        }

        private fun nextPowerOfTwo(value: Int): Int {
            var n = 1
            while (n < value) n = n shl 1
            return n
        }
    }
}
