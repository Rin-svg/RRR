package com.rrr.app.connection.audio

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Diffuse le microphone du téléphone vers le compagnon Windows en PCM 16 bits mono
 * (16 kHz, trames de 20 ms = 640 octets) sur UDP 45801.
 *
 * Aucun accès au microphone ni à la permission RECORD_AUDIO n'a lieu tant que [start]
 * n'est pas appelé explicitement par l'utilisateur via le bouton micro.
 */
class MicAudioStreamer(
    private val targetAddress: String,
    private val port: Int = DEFAULT_PORT,
    private val onError: ((String) -> Unit)? = null,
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

        val bufferSize = maxOf(minBuf, FRAME_BYTES * 2)
        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize,
            )
        } catch (exception: SecurityException) {
            running.set(false)
            onError?.invoke("Permission microphone refusée.")
            return false
        } catch (exception: IllegalArgumentException) {
            running.set(false)
            onError?.invoke("Impossible d'initialiser le microphone.")
            return false
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            running.set(false)
            onError?.invoke("Microphone indisponible.")
            return false
        }

        val socket = try {
            DatagramSocket()
        } catch (exception: Exception) {
            recorder.release()
            running.set(false)
            onError?.invoke("Impossible d'ouvrir le flux audio UDP.")
            return false
        }

        activeRecorder = recorder
        activeSocket = socket

        val thread = Thread({
            val pcmBuffer = ByteArray(FRAME_BYTES)
            try {
                val destination = InetAddress.getByName(normalizedAddress)
                val packet = DatagramPacket(pcmBuffer, pcmBuffer.size, destination, port)
                recorder.startRecording()
                while (running.get()) {
                    val read = recorder.read(pcmBuffer, 0, pcmBuffer.size)
                    if (read > 0 && (read and 1) == 0) {
                        packet.length = read
                        socket.send(packet)
                    } else if (read < 0) {
                        break
                    }
                }
            } catch (exception: Exception) {
                if (running.get()) {
                    onError?.invoke("Flux audio micro interrompu.")
                }
            } finally {
                running.set(false)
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

    companion object {
        const val DEFAULT_PORT = 45801
        const val SAMPLE_RATE_HZ = 16_000
        const val FRAME_SAMPLES = 320 // 20 ms à 16 kHz
        const val FRAME_BYTES = FRAME_SAMPLES * 2 // PCM 16 bits mono = 640 octets

        internal fun normalizeTargetAddress(address: String): String =
            address.trim()
                .substringBefore('%')
                .removePrefix("::ffff:")
                .removePrefix("::FFFF:")
    }
}
