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
 * - pré-remplissage de la marge du tampon de gigue (80 ms) EN PLUS de ce que le tampon
 *   AudioTrack absorbe au démarrage, pour que le tampon de gigue reste dans sa bande cible,
 * - régulation douce de la cadence de lecture en PCM (0,99 / 1,0 / 1,01 par interpolation
 *   linéaire logicielle) selon le remplissage du tampon de gigue : plus lent sous 40 ms,
 *   nominal entre 40 et 80 ms, plus rapide au-dessus de 80 ms. Aucun time-stretch
 *   (PlaybackParams / Sonic) : la hauteur reste stable et aucun effet de radio n'apparaît,
 * - trame perdue isolée comblée par un fondu sortant de 2,5 ms,
 * - rattrapage par fondu enchaîné court de 2,5 ms en dernier recours au-delà de 160 ms,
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
                // Pré-remplissage : la marge du tampon de gigue en plus de ce que AudioTrack
                // absorbe au démarrage. Sans cette marge, le tampon de gigue resterait sous son
                // seuil bas et la lecture régulerait en permanence.
                val trackCapacityBytes = if (track.bufferSizeInFrames > 0) {
                    maxOf(trackBufferBytes, track.bufferSizeInFrames * 2)
                } else {
                    trackBufferBytes
                }
                val prefillBytes = trackCapacityBytes + PREFILL_MARGIN_BYTES
                while (running.get() && jitterBuffer.availableBytes() < prefillBytes) {
                    Thread.sleep(2)
                }
                if (!running.get()) return@Thread

                track.play()
                while (running.get()) {
                    val level = jitterBuffer.availableBytes()
                    val produced = jitterBuffer.readFrame(
                        dst = outBuf,
                        lastFrame = lastOut,
                        speed = speedForBufferLevel(level),
                        crossfadeIn = inUnderrun,
                    )
                    if (produced >= FRAME_BYTES) {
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
                " over=${buffer.catchUpCount}"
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
        // Position fractionnaire (en échantillons) du prochain échantillon de sortie dans le
        // tampon circulaire, relative à readPos : permet la régulation de cadence par
        // interpolation linéaire, sans time-stretch.
        private var resampleCursor = 0.0
        private var inputScratch = ShortArray(FRAME_SAMPLES + 16)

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
                        if (missing <= MAX_GAP_FILL_FRAMES) {
                            repeat(missing) { appendFadeOutLocked() }
                        }
                    }
                }

                hasLastSeq = true
                lastSeq = seq
                lastPacketTimeMs = nowMs
                receivedPackets++
                appendLocked(src, PACKET_HEADER_BYTES, payloadLength)
            }
        }

        /**
         * Lit une trame de [dst].size octets. Retourne [dst].size si une trame complète a été
         * produite, 0 si le tampon ne contient pas encore assez d'échantillons.
         *
         * [speed] règle la cadence de lecture (0,985 à 1,015) par interpolation linéaire des
         * échantillons PCM : la vitesse s'ajuste sans time-stretch ni changement de hauteur
         * audible. Si le tampon dépasse [maxBytes], saute des trames anciennes puis effectue
         * un fondu enchaîné court depuis [lastFrame]. Si [crossfadeIn] est vrai, la trame
         * reprend en fondu depuis [lastFrame] (reprise après un underrun).
         */
        fun readFrame(
            dst: ByteArray,
            lastFrame: ByteArray,
            speed: Float = SPEED_NOMINAL,
            crossfadeIn: Boolean = false,
        ): Int = synchronized(lock) {
            var crossfade = crossfadeIn
            if (available > maxBytes) {
                val drop = ((available - targetBytes) and 1.inv()).coerceAtLeast(0)
                if (drop > 0) {
                    val actualDrop = minOf(drop, available)
                    readPos = (readPos + actualDrop) % capacityBytes
                    available -= actualDrop
                    resampleCursor = 0.0
                    catchUpCount++
                    crossfade = true
                }
            }

            val outSamples = dst.size / 2
            if (outSamples <= 0) return 0
            val ratio = speed.coerceIn(SPEED_MIN, SPEED_MAX).toDouble()
            val lastPosition = resampleCursor + (outSamples - 1) * ratio
            val lastIndex = kotlin.math.floor(lastPosition).toInt()
            val lastFraction = lastPosition - lastIndex
            val neededInput = if (lastFraction > 1e-9) lastIndex + 2 else lastIndex + 1
            if (available < neededInput * 2) {
                return 0
            }

            if (inputScratch.size < neededInput) {
                inputScratch = ShortArray(neededInput + 32)
            }
            for (i in 0 until neededInput) {
                inputScratch[i] = readSample(data, (readPos + i * 2) % capacityBytes)
            }

            var cursor = resampleCursor
            for (i in 0 until outSamples) {
                val index = cursor.toInt()
                val frac = cursor - index
                val s0 = inputScratch[index].toFloat()
                val s1 = inputScratch[index + 1].toFloat()
                val value = (s0 + (s1 - s0) * frac)
                    .roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                dst[i * 2] = (value and 0xff).toByte()
                dst[i * 2 + 1] = ((value shr 8) and 0xff).toByte()
                cursor += ratio
            }

            val consumedSamples = cursor.toInt()
            val consumedBytes = consumedSamples * 2
            resampleCursor = cursor - consumedSamples
            readPos = (readPos + consumedBytes) % capacityBytes
            available -= consumedBytes

            if (crossfade) {
                crossfadeIn(dst, lastFrame)
            }
            dst.size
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
        const val PREFILL_MARGIN_BYTES = FRAME_BYTES * 8 // 80 ms de marge, en plus du tampon AudioTrack
        const val JITTER_TARGET_BYTES = FRAME_BYTES * 6 // 60 ms : cible confortable
        const val JITTER_MAX_BYTES = FRAME_BYTES * 16 // 160 ms : au-delà, rattrapage doux en dernier recours
        const val JITTER_CAPACITY_BYTES = FRAME_BYTES * 64 // 640 ms
        const val LOW_SPEED_THRESHOLD_BYTES = SAMPLE_RATE_HZ * 40 / 1000 * 2 // 40 ms = 3840 octets
        const val HIGH_SPEED_THRESHOLD_BYTES = SAMPLE_RATE_HZ * 80 / 1000 * 2 // 80 ms = 7680 octets
        const val SPEED_SLOW = 0.99f
        const val SPEED_NOMINAL = 1.0f
        const val SPEED_FAST = 1.01f
        const val SPEED_MIN = 0.985f
        const val SPEED_MAX = 1.015f
        const val TRACK_MIN_FRAMES = 4 // tampon AudioTrack >= 4 trames de 10 ms
        const val SOCKET_RECEIVE_BUFFER_BYTES = 256 * 1024
        const val FADE_SAMPLES = SAMPLE_RATE_HZ * 5 / 2000 // 120 échantillons = 2,5 ms
        const val MAX_GAP_FILL_FRAMES = 2
        const val SEQ_RESET_TIMEOUT_MS = 500L
        const val DIAG_INTERVAL_MS = 500L
        private const val KEEPALIVE_INTERVAL_MS = 1_500L

        internal val SUBSCRIBE_BYTES = "RRR_AUD1".toByteArray(Charsets.US_ASCII)
        internal val UNSUBSCRIBE_BYTES = "RRR_AUD0".toByteArray(Charsets.US_ASCII)

        /**
         * Cadence de lecture selon le remplissage du tampon de gigue :
         * 0,99 sous 40 ms, 1,0 entre 40 et 80 ms, 1,01 au-dessus de 80 ms.
         * Toujours bornée dans [SPEED_MIN, SPEED_MAX] ; appliquée par interpolation PCM.
         */
        internal fun speedForBufferLevel(availableBytes: Int): Float = when {
            availableBytes < LOW_SPEED_THRESHOLD_BYTES -> SPEED_SLOW
            availableBytes > HIGH_SPEED_THRESHOLD_BYTES -> SPEED_FAST
            else -> SPEED_NOMINAL
        }.coerceIn(SPEED_MIN, SPEED_MAX)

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
