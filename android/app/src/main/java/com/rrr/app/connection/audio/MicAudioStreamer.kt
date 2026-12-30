package com.rrr.app.connection.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.tanh

/**
 * Diffuse le microphone du téléphone vers le compagnon Windows en PCM 16 bits mono
 * (48 kHz, trames de 10 ms = 480 échantillons = 960 octets) sur UDP 45801.
 *
 * Chaque datagramme (v2) = 4 octets d'identifiant de session (uint32 little-endian) + 4 octets de
 * numéro de séquence (uint32 little-endian) + 960 octets PCM + 16 octets HMAC-SHA256 tronqué
 * (984 octets). La clé HMAC est dérivée de la session chiffrée active (clé micro dédiée).
 * AudioSource.UNPROCESSED est utilisé en priorité s'il est pris en charge par
 * l'appareil, sinon AudioSource.MIC : les traitements VoIP matériels (VOICE_COMMUNICATION)
 * sont évités pour garder un timbre naturel. AutomaticGainControl, NoiseSuppressor et
 * AcousticEchoCanceler sont désactivés s'ils sont attachés à la session AudioRecord.
 *
 * Un filtre passe-haut doux du 1er ordre à 80 Hz et un limiteur doux (au-delà de 0,85)
 * sont appliqués en Float sans allocation par trame. Tampon AudioRecord ≥ 2 × getMinBufferSize,
 * priorité audio urgente et tableaux réutilisés.
 *
 * Aucun accès au microphone ni à la permission RECORD_AUDIO n'a lieu tant que [start]
 * n'est pas appelé explicitement par l'utilisateur via le bouton micro.
 */
class MicAudioStreamer(
    private val targetAddress: String,
    private val port: Int = DEFAULT_PORT,
    private val onError: ((String) -> Unit)? = null,
    private val context: Context? = null,
    private val credentialsProvider: (() -> AudioSessionCredentials?)? = null,
) : Closeable {
    private val running = AtomicBoolean(false)
    @Volatile
    private var workerThread: Thread? = null
    @Volatile
    private var activeRecorder: AudioRecord? = null
    @Volatile
    private var activeSocket: DatagramSocket? = null

    val isRunning: Boolean
        get() = running.get()

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        if (!running.compareAndSet(false, true)) {
            return true
        }

        val normalizedAddress = normalizeTargetAddress(targetAddress)
        if (normalizedAddress.isEmpty()) {
            running.set(false)
            return false
        }

        // Le micro n'est accepté par le compagnon que pour une session chiffrée active.
        val credentials = credentialsProvider?.invoke()
        if (credentials == null) {
            running.set(false)
            onError?.invoke("Micro indisponible : session chiffrée non active.")
            return false
        }
        val sessionId = credentials.sessionId
        val micKey = credentials.micKeyBytes().copyOf()
        credentials.close()

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) {
            running.set(false)
            onError?.invoke("Format audio non pris en charge par cet appareil.")
            return false
        }

        val bufferSize = maxOf(minBuf * 2, FRAME_BYTES * 4)
        val recorder = createRecorder(bufferSize) ?: run {
            running.set(false)
            return false
        }

        val socket = try {
            DatagramSocket()
        } catch (exception: Exception) {
            micKey.fill(0)
            recorder.release()
            running.set(false)
            onError?.invoke("Impossible d'ouvrir le flux audio UDP.")
            return false
        }

        activeRecorder = recorder
        activeSocket = socket

        val thread = Thread({
            GameAudioReceiver.setUrgentAudioPriority()
            // Tableaux uniques réutilisés pour chaque lecture, filtrage et envoi (zéro allocation).
            val sendBuffer = ByteArray(PACKET_BYTES)
            val samples = FloatArray(FRAME_SAMPLES)
            val filter = MicSignalFilter()
            try {
                val destination = InetAddress.getByName(normalizedAddress)
                val packet = DatagramPacket(sendBuffer, sendBuffer.size, destination, port)
                recorder.startRecording()
                var sequence = 0
                while (running.get()) {
                    var filled = 0
                    var failed = false
                    while (filled < FRAME_BYTES && running.get()) {
                        val read = recorder.read(sendBuffer, HEADER_BYTES + filled, FRAME_BYTES - filled)
                        if (read < 0) {
                            failed = true
                            break
                        }
                        if (read == 0) continue
                        filled += read
                    }
                    if (failed) break
                    if (filled != FRAME_BYTES) continue
                    processFrame(sendBuffer, samples, filter)
                    writeHeader(sendBuffer, sessionId, sequence++)
                    writeTag(sendBuffer, micKey)
                    packet.length = PACKET_BYTES
                    socket.send(packet)
                }
            } catch (exception: Exception) {
                if (running.get()) {
                    onError?.invoke("Flux audio micro interrompu.")
                }
            } finally {
                running.set(false)
                micKey.fill(0)
                releaseResources(recorder, socket)
                if (activeRecorder === recorder) activeRecorder = null
                if (activeSocket === socket) activeSocket = null
            }
        }, "rrr-mic-udp")
        thread.isDaemon = true
        thread.priority = Thread.MAX_PRIORITY - 1
        workerThread = thread
        thread.start()
        return true
    }

    @SuppressLint("MissingPermission")
    private fun createRecorder(bufferSize: Int): AudioRecord? {
        val supportsUnprocessed = isUnprocessedSupported()
        val sources = if (supportsUnprocessed) {
            intArrayOf(
                MediaRecorder.AudioSource.UNPROCESSED,
                MediaRecorder.AudioSource.MIC,
            )
        } else {
            intArrayOf(MediaRecorder.AudioSource.MIC)
        }
        var lastErrorReported = false
        for (source in sources) {
            var candidate: AudioRecord? = null
            try {
                candidate = AudioRecord(
                    source,
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize,
                )
                if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                    disableBuiltInEffects(candidate)
                    return candidate
                }
                candidate.release()
            } catch (exception: SecurityException) {
                candidate?.release()
                onError?.invoke("Permission microphone refusée.")
                return null
            } catch (exception: Exception) {
                candidate?.release()
                if (exception is IllegalArgumentException && !lastErrorReported) {
                    lastErrorReported = true
                }
            }
        }

        onError?.invoke("Impossible d'initialiser le microphone.")
        return null
    }

    private fun isUnprocessedSupported(): Boolean {
        val appContext = context?.applicationContext ?: return false
        return try {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            audioManager?.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Désactive explicitement les effets matériels attachés à la session AudioRecord
     * pour conserver un timbre naturel (pas de pompage ni d'effet métallique).
     */
    private fun disableBuiltInEffects(recorder: AudioRecord) {
        val sessionId = recorder.audioSessionId
        if (sessionId == 0) return
        try {
            AutomaticGainControl.create(sessionId)?.let { effect ->
                try {
                    effect.enabled = false
                } finally {
                    effect.release()
                }
            }
        } catch (_: Exception) {
        }
        try {
            NoiseSuppressor.create(sessionId)?.let { effect ->
                try {
                    effect.enabled = false
                } finally {
                    effect.release()
                }
            }
        } catch (_: Exception) {
        }
        try {
            AcousticEchoCanceler.create(sessionId)?.let { effect ->
                try {
                    effect.enabled = false
                } finally {
                    effect.release()
                }
            }
        } catch (_: Exception) {
        }
    }

    fun stop() {
        val wasRunning = running.getAndSet(false)
        val recorder = activeRecorder
        val socket = activeSocket
        val thread = workerThread
        workerThread = null
        if (wasRunning || recorder != null || socket != null) {
            try {
                recorder?.stop()
            } catch (_: Exception) {
            }
            socket?.close()
            try {
                thread?.join(250)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            if (recorder != null && socket != null) {
                releaseResources(recorder, socket)
            }
            activeRecorder = null
            activeSocket = null
        }
    }

    override fun close() {
        stop()
    }

    private fun releaseResources(recorder: AudioRecord, socket: DatagramSocket) {
        try {
            if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                recorder.stop()
            }
        } catch (_: Exception) {
        }
        try {
            recorder.release()
        } catch (_: Exception) {
        }
        try {
            socket.close()
        } catch (_: Exception) {
        }
    }

    /**
     * Passe-haut doux du 1er ordre (80 Hz) + limiteur doux, en Float, sans allocation.
     */
    internal class MicSignalFilter {
        private var previousInput = 0f
        private var previousOutput = 0f

        fun process(samples: FloatArray, count: Int) {
            for (i in 0 until count) {
                val x = samples[i]
                var y = HIGH_PASS_ALPHA * (previousOutput + x - previousInput)
                previousInput = x
                // Évite les valeurs dénormalisées qui ralentissent le calcul.
                if (abs(y) < 1e-6f) y = 0f
                previousOutput = y
                samples[i] = softClip(y)
            }
        }
    }

    companion object {
        const val DEFAULT_PORT = 45801
        const val SAMPLE_RATE_HZ = 48_000
        const val FRAME_SAMPLES = 480 // 10 ms à 48 kHz
        const val FRAME_BYTES = FRAME_SAMPLES * 2 // PCM 16 bits mono = 960 octets
        const val SESSION_ID_BYTES = 4 // identifiant de session uint32 little-endian
        const val SEQUENCE_BYTES = 4 // numéro de séquence uint32 little-endian
        const val HEADER_BYTES = SESSION_ID_BYTES + SEQUENCE_BYTES // 8 octets
        const val TAG_BYTES = 16 // HMAC-SHA256 tronqué
        const val PACKET_BYTES = HEADER_BYTES + FRAME_BYTES + TAG_BYTES // 984 octets
        const val HIGH_PASS_CUTOFF_HZ = 80.0
        const val SOFT_CLIP_KNEE = 0.85f
        private val HIGH_PASS_ALPHA: Float =
            (1.0 / (1.0 + 2.0 * Math.PI * HIGH_PASS_CUTOFF_HZ / SAMPLE_RATE_HZ)).toFloat()

        /** Limiteur doux : linéaire jusqu'à 0,85 puis compression progressive vers ±1. */
        internal fun softClip(value: Float): Float {
            if (!value.isFinite()) return 0f
            val magnitude = abs(value)
            if (magnitude <= SOFT_CLIP_KNEE) return value
            val room = 1f - SOFT_CLIP_KNEE
            val limited = SOFT_CLIP_KNEE + room * tanh((magnitude - SOFT_CLIP_KNEE) / room)
            return if (value < 0f) -limited else limited
        }

        /**
         * Convertit la trame PCM 16 bits lue dans [sendBuffer] (à partir de [HEADER_BYTES])
         * en Float, applique le filtre passe-haut puis le limiteur, et réécrit le PCM 16 bits.
         */
        internal fun processFrame(
            sendBuffer: ByteArray,
            samples: FloatArray,
            filter: MicSignalFilter,
        ) {
            for (i in 0 until FRAME_SAMPLES) {
                val offset = HEADER_BYTES + i * 2
                val pcm = (sendBuffer[offset].toInt() and 0xff) or
                    (sendBuffer[offset + 1].toInt() shl 8)
                samples[i] = pcm.toShort() / 32768f
            }
            filter.process(samples, FRAME_SAMPLES)
            for (i in 0 until FRAME_SAMPLES) {
                val value = (samples[i].coerceIn(-1f, 1f) * 32767f).roundToInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                val offset = HEADER_BYTES + i * 2
                sendBuffer[offset] = (value and 0xff).toByte()
                sendBuffer[offset + 1] = ((value shr 8) and 0xff).toByte()
            }
        }

        internal fun writeHeader(destination: ByteArray, sessionId: Long, sequence: Int) {
            destination[0] = (sessionId.toInt() and 0xff).toByte()
            destination[1] = ((sessionId.toInt() shr 8) and 0xff).toByte()
            destination[2] = ((sessionId.toInt() shr 16) and 0xff).toByte()
            destination[3] = ((sessionId.toInt() shr 24) and 0xff).toByte()
            destination[4] = (sequence and 0xff).toByte()
            destination[5] = ((sequence shr 8) and 0xff).toByte()
            destination[6] = ((sequence shr 16) and 0xff).toByte()
            destination[7] = ((sequence shr 24) and 0xff).toByte()
        }

        /** HMAC-SHA256 tronqué à 16 octets sur l'en-tête et le PCM (tout sauf le tag). */
        internal fun computeTag(key: ByteArray, packet: ByteArray): ByteArray {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key, "HmacSHA256"))
            mac.update(packet, 0, PACKET_BYTES - TAG_BYTES)
            return mac.doFinal().copyOf(TAG_BYTES)
        }

        internal fun writeTag(packet: ByteArray, key: ByteArray) {
            val tag = computeTag(key, packet)
            tag.copyInto(packet, PACKET_BYTES - TAG_BYTES)
        }

        internal fun normalizeTargetAddress(address: String): String =
            address.trim()
                .substringBefore('%')
                .removePrefix("::ffff:")
                .removePrefix("::FFFF:")
    }
}
