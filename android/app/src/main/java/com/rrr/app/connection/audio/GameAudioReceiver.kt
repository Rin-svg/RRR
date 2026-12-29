package com.rrr.app.connection.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.wifi.WifiManager
import android.os.Build
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Reçoit le flux audio du jeu PC (loopback WASAPI) depuis le compagnon Windows
 * sur UDP 45802 en PCM 16 bits mono 48 kHz (trames de 10 ms = 480 échantillons = 960 octets,
 * précédées d'un en-tête de 4 octets : numéro de séquence uint32 little-endian).
 *
 * Tampon de gigue circulaire pré-alloué :
 * - pré-remplissage de la marge du tampon de gigue (60 ms) EN PLUS de ce que le tampon
 *   AudioTrack absorbe au démarrage, pour que le tampon de gigue reste dans sa bande cible,
 * - lecture à vitesse fixe 1,0 : aucun rééchantillonnage, la hauteur du son ne change
 *   jamais (pas de PlaybackParams / Sonic, pas d'interpolation),
 * - dérive d'horloge corrigée par trame entière avec fondu enchaîné de 2,5 ms :
 *   au-dessus de 80 ms, saute une trame (10 ms) ; sous 40 ms, répète la trame lue
 *   (10 ms). Une seule correction par 250 ms au plus (cooldown de 25 trames),
 * - trame perdue isolée comblée par un fondu sortant de 2,5 ms,
 * - gros rattrapage au-delà de 160 ms : saute des trames jusqu'à la cible de 60 ms,
 * - tampon vide : fondu sortant doux au lieu de zéros secs, reprise en fondu court.
 *
 * Tant que la réception est active, un WifiLock faible latence est détenu et le socket UDP
 * utilise un tampon de réception de 256 Ko.
 *
 * Un rapport léger « RRR_DIAG rx=… lost=… under=… over=… » est renvoyé au PC toutes les 500 ms
 * pour l'affichage dans « Détails techniques ».
 */
class GameAudioReceiver(
    private val targetAddress: String,
    private val port: Int = DEFAULT_PORT,
    private val onError: ((String) -> Unit)? = null,
    private val context: Context? = null,
) : Closeable {
    private val running = AtomicBoolean(false)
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

    val isRunning: Boolean
        get() = running.get()

    fun start(): Boolean {
        if (!running.compareAndSet(false, true)) return true
        val normalized = MicAudioStreamer.normalizeTargetAddress(targetAddress)
        if (normalized.isEmpty()) {
            running.set(false)
            return false
        }

        val socket = try {
            DatagramSocket().apply {
                soTimeout = 500
                try {
                    receiveBufferSize = SOCKET_RECEIVE_BUFFER_BYTES
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
            running.set(false)
            onError?.invoke("Impossible d'ouvrir la réception audio UDP.")
            return false
        }

        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) {
            socket.close()
            running.set(false)
            onError?.invoke("Sortie audio faible latence indisponible.")
            return false
        }

        // Au moins 4 trames de 10 ms pour éviter les micro-coupures du mixeur Android Go.
        val trackBufferBytes = maxOf(minBuf, FRAME_BYTES * TRACK_MIN_FRAMES)
        val track = try {
            val builder = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(SAMPLE_RATE_HZ)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setBufferSizeInBytes(trackBufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            }
            builder.build()
        } catch (_: Exception) {
            socket.close()
            running.set(false)
            onError?.invoke("Impossible d'initialiser AudioTrack.")
            return false
        }

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            socket.close()
            running.set(false)
            onError?.invoke("AudioTrack non initialisé.")
            return false
        }

        val jitterBuffer = AdaptiveJitterBuffer(
            capacityBytes = JITTER_CAPACITY_BYTES,
            targetBytes = JITTER_TARGET_BYTES,
            maxBytes = JITTER_MAX_BYTES,
        )
        activeSocket = socket
        activeTrack = track
        acquireWifiLock()

        val rx = Thread({
            setUrgentAudioPriority()
            val recvBuf = ByteArray(PACKET_BYTES)
            try {
                val destination = InetAddress.getByName(normalized)
                val subPacket = DatagramPacket(SUBSCRIBE_BYTES, SUBSCRIBE_BYTES.size, destination, port)
                socket.send(subPacket)
                var lastKeepAliveMs = System.nanoTime() / 1_000_000L
                var lastDiagMs = lastKeepAliveMs
                val packet = DatagramPacket(recvBuf, recvBuf.size)
                while (running.get()) {
                    val nowMs = System.nanoTime() / 1_000_000L
                    if (nowMs - lastKeepAliveMs >= KEEPALIVE_INTERVAL_MS) {
                        socket.send(subPacket)
                        lastKeepAliveMs = nowMs
                    }
                    if (nowMs - lastDiagMs >= DIAG_INTERVAL_MS) {
                        lastDiagMs = nowMs
                        sendDiagnostics(socket, destination, jitterBuffer)
                    }
                    try {
                        packet.setLength(recvBuf.size)
                        socket.receive(packet)
                        val len = packet.length
                        if (len == PACKET_BYTES) {
                            jitterBuffer.writePacket(recvBuf, len)
                        } else if (len == FRAME_BYTES) {
                            // Compatibilité avec un compagnon plus ancien (PCM brut sans en-tête).
                            jitterBuffer.write(recvBuf, len)
                        }
                    } catch (_: SocketTimeoutException) {
                        // Permet l'envoi régulier du keepalive, des diagnostics et un arrêt réactif.
                    }
                }
                try {
                    socket.send(DatagramPacket(UNSUBSCRIBE_BYTES, UNSUBSCRIBE_BYTES.size, destination, port))
                } catch (_: Exception) {
                }
            } catch (_: Exception) {
                if (running.get()) {
                    onError?.invoke("Flux audio jeu interrompu.")
                }
            } finally {
                running.set(false)
            }
        }, "rrr-game-audio-rx").apply {
            isDaemon = true
        }

        val play = Thread({
            setUrgentAudioPriority()
            val outBuf = ByteArray(FRAME_BYTES)
            val lastOut = ByteArray(FRAME_BYTES)
            var inUnderrun = false
            try {
                // Pré-remplissage : la cible du tampon de gigue (60 ms) EN PLUS de ce que
                // AudioTrack absorbe au démarrage, pour rester au-dessus du seuil bas.
                val trackCapacityBytes = maxOf(trackBufferBytes, track.bufferSizeInFrames.coerceAtLeast(0) * 2)
                val prefillBytes = trackCapacityBytes + JITTER_TARGET_BYTES
                while (running.get() && jitterBuffer.availableBytes() < prefillBytes) {
                    Thread.sleep(2)
                }
                if (!running.get()) return@Thread

                track.play()
                while (running.get()) {
                    if (jitterBuffer.readFrame(outBuf, lastOut, resumeFade = inUnderrun)) {
                        inUnderrun = false
                    } else {
                        // Tampon vide : fondu sortant doux depuis le dernier échantillon joué.
                        if (!inUnderrun) {
                            jitterBuffer.recordUnderrun()
                            inUnderrun = true
                        }
                        writeFadeOutFrame(outBuf, lastSampleOf(lastOut), FADE_SAMPLES)
                    }

                    val written = track.write(outBuf, 0, FRAME_BYTES, AudioTrack.WRITE_BLOCKING)
                    if (written < 0) break
                    System.arraycopy(outBuf, 0, lastOut, 0, FRAME_BYTES)
                }
            } catch (_: Exception) {
                if (running.get()) {
                    onError?.invoke("Lecture audio jeu interrompue.")
                }
            } finally {
                releaseResources(track, socket)
                if (activeTrack === track) activeTrack = null
                if (activeSocket === socket) activeSocket = null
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

    private fun sendDiagnostics(socket: DatagramSocket, destination: InetAddress, buffer: AdaptiveJitterBuffer) {
        try {
            val text = "RRR_DIAG rx=${buffer.receivedPackets}" +
                " lost=${buffer.lostOrOutOfOrderPackets()}" +
                " under=${buffer.underrunCount}" +
                " over=${buffer.catchUpCount}" +
                " ms=${buffer.elapsedMs()}" +
                " min=${buffer.minBufferMs()}" +
                " max=${buffer.maxBufferMs()}" +
                " start=${if (buffer.isStartupPhase()) 1 else 0}"
            val bytes = text.toByteArray(Charsets.US_ASCII)
            socket.send(DatagramPacket(bytes, bytes.size, destination, port))
        } catch (_: Exception) {
        }
    }

    private fun acquireWifiLock() {
        if (wifiLock != null) return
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
        val wasRunning = running.getAndSet(false)
        val socket = activeSocket
        val track = activeTrack
        val rx = rxThread
        val play = playThread
        rxThread = null
        playThread = null
        if (wasRunning || socket != null || track != null) {
            socket?.close()
            try {
                rx?.join(250)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            try {
                play?.join(250)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            if (track != null && socket != null) {
                releaseResources(track, socket)
            }
            releaseWifiLock()
            activeSocket = null
            activeTrack = null
        }
    }

    override fun close() {
        stop()
    }

    private fun releaseResources(track: AudioTrack, socket: DatagramSocket) {
        releaseWifiLock()
        try {
            track.stop()
        } catch (_: Exception) {
        }
        try {
            track.release()
        } catch (_: Exception) {
        }
        try {
            socket.close()
        } catch (_: Exception) {
        }
    }

    /**
     * Tampon circulaire PCM pré-alloué avec numéros de séquence.
     * Toutes les opérations réutilisent les tableaux existants (zéro allocation par trame).
     */
    internal class AdaptiveJitterBuffer(
        private val capacityBytes: Int,
        private val targetBytes: Int,
        private val maxBytes: Int,
        private val frameBytes: Int = FRAME_BYTES,
        private val fadeSamples: Int = FADE_SAMPLES,
        private val highWaterBytes: Int = JITTER_HIGH_WATER_BYTES,
        private val lowWaterBytes: Int = JITTER_LOW_WATER_BYTES,
        private val correctionIntervalFrames: Int = MIN_CORRECTION_INTERVAL_FRAMES,
        private val startupPhaseMs: Long = STARTUP_PHASE_MS,
    ) {
        private val data = ByteArray(capacityBytes)
        private val fadeScratch = ByteArray(frameBytes)
        private val lock = Any()
        private var readPos = 0
        private var writePos = 0
        private var available = 0
        private var hasLastSeq = false
        private var lastSeq = 0
        private var lastPacketTimeMs = 0L
        // Délai minimal entre deux corrections de dérive (saut ou répétition de trame).
        private var correctionCooldownFrames = 0
        // Vrai quand la trame qui vient d'être lue a été remise en tête pour être répétée :
        // la lecture suivante démarre alors en fondu depuis la fin de cette trame.
        private var rewindCrossfade = false
        // Vrai après un paquet perdu ou un trou : la première trame réelle lue après le trou
        // (donc après les éventuelles trames de fondu sortant) reprend en fondu court.
        private var gapResumeFade = false
        // Nombre de trames déjà dans le tampon avant le trou (ou avant les trames de fondu).
        private var gapFramesBeforeFade = 0
        // Nombre de trames de fondu sortant à lire avant la reprise en fondu.
        private var gapFadeFramesToSkip = 0

        @Volatile
        var receivedPackets: Long = 0
            private set

        @Volatile
        var lostPackets: Long = 0
            private set

        @Volatile
        var outOfOrderPackets: Long = 0
            private set

        @Volatile
        var underrunCount: Long = 0
            private set

        @Volatile
        var catchUpCount: Long = 0
            private set

        @Volatile
        var repeatCount: Long = 0
            private set

        // Niveau du tampon (min/max depuis le début du flux) et heure du premier paquet.
        @Volatile
        private var minAvailableBytes: Int = Int.MAX_VALUE

        @Volatile
        private var maxAvailableBytes: Int = 0

        @Volatile
        private var firstPacketAtMs: Long = -1L

        fun elapsedMs(): Long {
            val first = firstPacketAtMs
            if (first < 0) return 0
            return (System.nanoTime() / 1_000_000L - first).coerceAtLeast(0)
        }

        fun minBufferMs(): Int {
            val min = minAvailableBytes
            return if (min == Int.MAX_VALUE) 0 else min * FRAME_DURATION_MS / FRAME_BYTES
        }

        fun maxBufferMs(): Int = maxAvailableBytes * FRAME_DURATION_MS / FRAME_BYTES

        /** Vrai pendant les premières secondes du flux : la rafale de démarrage s'y produit. */
        fun isStartupPhase(): Boolean {
            if (startupPhaseMs <= 0) return false
            val first = firstPacketAtMs
            if (first < 0) return true
            return System.nanoTime() / 1_000_000L - first <= startupPhaseMs
        }

        private fun updateLevelStatsLocked() {
            if (available < minAvailableBytes) minAvailableBytes = available
            if (available > maxAvailableBytes) maxAvailableBytes = available
        }

        fun availableBytes(): Int = synchronized(lock) { available }

        fun lostOrOutOfOrderPackets(): Long = lostPackets + outOfOrderPackets

        fun recordUnderrun() {
            underrunCount++
        }

        /** Ajoute des octets PCM bruts (sans en-tête de séquence). */
        fun write(src: ByteArray, length: Int) {
            synchronized(lock) {
                appendLocked(src, 0, length)
            }
        }

        /**
         * Trame complète : 4 octets de séquence (uint32 LE) + PCM 16 bits mono.
         * Ignore les paquets en retard ou désordonnés, compte les pertes et comble
         * une trame manquante isolée par un fondu sortant court.
         */
        fun writePacket(src: ByteArray, length: Int) {
            if (length <= PACKET_HEADER_BYTES) return
            val payloadLength = length - PACKET_HEADER_BYTES
            if ((payloadLength and 1) != 0) return

            val seq = (src[0].toInt() and 0xff) or
                ((src[1].toInt() and 0xff) shl 8) or
                ((src[2].toInt() and 0xff) shl 16) or
                ((src[3].toInt() and 0xff) shl 24)

            synchronized(lock) {
                val nowMs = System.nanoTime() / 1_000_000L
                if (hasLastSeq && nowMs - lastPacketTimeMs > SEQ_RESET_TIMEOUT_MS) {
                    hasLastSeq = false
                }
                if (firstPacketAtMs < 0) firstPacketAtMs = nowMs

                if (hasLastSeq) {
                    val diff = seq - lastSeq
                    if (diff <= 0) {
                        // Paquet retardé, dupliqué ou arrivé dans le désordre : ignoré.
                        outOfOrderPackets++
                        return
                    }
                    if (diff > 1) {
                        val missing = diff - 1
                        lostPackets += missing
                        gapResumeFade = true
                        gapFramesBeforeFade = if (frameBytes > 0) available / frameBytes else 0
                        if (missing <= MAX_GAP_FILL_FRAMES) {
                            repeat(missing) { appendFadeOutLocked() }
                            gapFadeFramesToSkip = missing
                        } else {
                            gapFadeFramesToSkip = 0
                        }
                    }
                }

                hasLastSeq = true
                lastSeq = seq
                lastPacketTimeMs = nowMs
                receivedPackets++
                appendLocked(src, PACKET_HEADER_BYTES, payloadLength)
                updateLevelStatsLocked()
            }
        }

        /**
         * Lit une trame entière de [dst].size octets, à vitesse fixe 1,0 (aucun
         * rééchantillonnage : la hauteur du son ne change jamais). Retourne vrai si une trame
         * complète a été produite, faux sinon (rien n'est consommé dans ce cas).
         *
         * Dérive d'horloge : au-dessus de [highWaterBytes], saute une trame entière (10 ms) ;
         * sous [lowWaterBytes], remet la trame lue en tête pour la répéter une fois. Chaque
         * correction s'accompagne d'un fondu enchaîné court depuis [lastFrame], et deux
         * corrections sont séparées par au moins [correctionIntervalFrames] trames lues.
         * Si le tampon dépasse [maxBytes], saute des trames jusqu'à [targetBytes]. Si
         * [resumeFade] est vrai, la trame reprend en fondu depuis [lastFrame].
         */
        fun readFrame(
            dst: ByteArray,
            lastFrame: ByteArray,
            resumeFade: Boolean = false,
        ): Boolean = synchronized(lock) {
            val gapFadeNow = gapResumeFade && gapFramesBeforeFade <= 0 && gapFadeFramesToSkip <= 0
            var crossfade = resumeFade || rewindCrossfade || gapFadeNow
            val canCorrect = correctionCooldownFrames <= 0
            if (correctionCooldownFrames > 0) {
                correctionCooldownFrames--
            }

            // Saut de trames : gros rattrapage jusqu'à la cible, sinon une trame au-dessus
            // du seuil haut (une seule correction par [correctionIntervalFrames] trames).
            val burstDrop = available > maxBytes
            // Pendant le démarrage (5 s), on évite les rattrapages par trame : le tampon
            // se stabilise naturellement, ce qui évite la rafale de corrections initiale.
            val startup = isStartupPhase()
            val dropBytes = when {
                burstDrop -> ((available - targetBytes) and 1.inv()).coerceAtLeast(0)
                available > highWaterBytes && canCorrect && !startup -> frameBytes
                else -> 0
            }
            if (dropBytes in 1..available) {
                readPos = (readPos + dropBytes) % capacityBytes
                available -= dropBytes
                catchUpCount++
                if (!burstDrop) correctionCooldownFrames = correctionIntervalFrames
                crossfade = true
            }

            if (available < dst.size) return@synchronized false
            rewindCrossfade = false
            if (gapResumeFade) {
                val skippedFrames = if (frameBytes > 0) dropBytes / frameBytes else 0
                if (gapFramesBeforeFade > 0) {
                    gapFramesBeforeFade = (gapFramesBeforeFade - 1 - skippedFrames).coerceAtLeast(0)
                } else if (gapFadeFramesToSkip > 0) {
                    gapFadeFramesToSkip = (gapFadeFramesToSkip - 1 - skippedFrames).coerceAtLeast(0)
                } else {
                    gapResumeFade = false
                }
            }

            val first = minOf(dst.size, capacityBytes - readPos)
            System.arraycopy(data, readPos, dst, 0, first)
            val rest = dst.size - first
            if (rest > 0) {
                System.arraycopy(data, 0, dst, first, rest)
            }
            readPos = (readPos + dst.size) % capacityBytes
            available -= dst.size
            updateLevelStatsLocked()

            if (crossfade) {
                crossfadeIn(dst, lastFrame)
            }

            // Dérive vers le bas : répète la trame qui vient d'être lue (fondu à la reprise).
            if (!crossfade && dst.size == frameBytes && canCorrect && available < lowWaterBytes) {
                readPos = ((readPos - frameBytes) % capacityBytes + capacityBytes) % capacityBytes
                available += frameBytes
                repeatCount++
                correctionCooldownFrames = correctionIntervalFrames
                rewindCrossfade = true
            }
            true
        }

        private fun appendFadeOutLocked() {
            val startSample: Short = if (available >= 2) {
                val index = (writePos - 2 + capacityBytes) % capacityBytes
                readSample(data, index)
            } else {
                0
            }
            writeFadeOutFrame(fadeScratch, startSample, fadeSamples)
            appendLocked(fadeScratch, 0, frameBytes)
        }

        private fun appendLocked(src: ByteArray, offset: Int, length: Int) {
            val n = length.coerceAtMost(capacityBytes)
            if (n <= 0) return

            if (available + n > capacityBytes) {
                val drop = ((available + n - capacityBytes + 1) and 1.inv()).coerceAtLeast(0)
                readPos = (readPos + minOf(drop, available)) % capacityBytes
                available -= minOf(drop, available)
            }

            val first = minOf(n, capacityBytes - writePos)
            System.arraycopy(src, offset, data, writePos, first)
            val rest = n - first
            if (rest > 0) {
                System.arraycopy(src, offset + first, data, 0, rest)
            }
            writePos = (writePos + n) % capacityBytes
            available += n
        }

        private fun crossfadeIn(dst: ByteArray, lastFrame: ByteArray) {
            if (lastFrame.size < 2) return
            val previous = readSample(lastFrame, lastFrame.size - 2).toInt()
            val mixCount = minOf(fadeSamples, dst.size / 2)
            for (i in 0 until mixCount) {
                val index = i * 2
                val current = readSample(dst, index).toInt()
                val t = (i + 1).toFloat() / mixCount
                val mixed = (previous * (1f - t) + current * t)
                    .roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                dst[index] = (mixed and 0xff).toByte()
                dst[index + 1] = ((mixed shr 8) and 0xff).toByte()
            }
        }
    }

    companion object {
        const val DEFAULT_PORT = 45802
        const val SAMPLE_RATE_HZ = 48_000
        const val FRAME_DURATION_MS = 10
        const val FRAME_SAMPLES = SAMPLE_RATE_HZ * FRAME_DURATION_MS / 1000 // 480
        const val FRAME_BYTES = FRAME_SAMPLES * 2 // 960 octets PCM 16 bits mono
        const val PACKET_HEADER_BYTES = 4
        const val PACKET_BYTES = PACKET_HEADER_BYTES + FRAME_BYTES // 964 octets
        const val STARTUP_PHASE_MS = 5_000L // premières secondes : rafale de démarrage
        const val JITTER_TARGET_BYTES = FRAME_BYTES * 6 // 60 ms : cible et pré-remplissage
        const val JITTER_MAX_BYTES = FRAME_BYTES * 16 // 160 ms : au-delà, rattrapage doux en dernier recours
        const val JITTER_CAPACITY_BYTES = FRAME_BYTES * 64 // 640 ms
        const val JITTER_LOW_WATER_BYTES = FRAME_BYTES * 4 // 40 ms : sous ce niveau, répète une trame
        const val JITTER_HIGH_WATER_BYTES = FRAME_BYTES * 8 // 80 ms : au-dessus, saute une trame
        const val MIN_CORRECTION_INTERVAL_FRAMES = 25 // au plus une correction par 250 ms
        const val TRACK_MIN_FRAMES = 8 // tampon AudioTrack >= 8 trames de 10 ms (absorbe les pics de gigue)
        const val SOCKET_RECEIVE_BUFFER_BYTES = 256 * 1024
        const val FADE_SAMPLES = SAMPLE_RATE_HZ * 5 / 2000 // 120 échantillons = 2,5 ms
        const val MAX_GAP_FILL_FRAMES = 2
        const val SEQ_RESET_TIMEOUT_MS = 500L
        const val DIAG_INTERVAL_MS = 500L
        private const val KEEPALIVE_INTERVAL_MS = 1_500L

        internal val SUBSCRIBE_BYTES = "RRR_AUD1".toByteArray(Charsets.US_ASCII)
        internal val UNSUBSCRIBE_BYTES = "RRR_AUD0".toByteArray(Charsets.US_ASCII)

        internal fun setUrgentAudioPriority() {
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
            } catch (_: Exception) {
            }
        }

        internal fun writeFadeOutFrame(
            destination: ByteArray,
            startSample: Short,
            fadeSamples: Int = FADE_SAMPLES,
        ) {
            java.util.Arrays.fill(destination, 0)
            val totalSamples = destination.size / 2
            val n = minOf(fadeSamples, totalSamples)
            if (n <= 0) return
            for (i in 0 until n) {
                val gain = 1f - (i.toFloat() / n)
                val value = (startSample * gain)
                    .roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                destination[i * 2] = (value and 0xff).toByte()
                destination[i * 2 + 1] = ((value shr 8) and 0xff).toByte()
            }
        }

        internal fun lastSampleOf(frame: ByteArray): Short {
            if (frame.size < 2) return 0
            return readSample(frame, frame.size - 2)
        }

        internal fun readSample(buffer: ByteArray, byteIndex: Int): Short =
            ((buffer[byteIndex].toInt() and 0xff) or (buffer[byteIndex + 1].toInt() shl 8)).toShort()
    }
}
