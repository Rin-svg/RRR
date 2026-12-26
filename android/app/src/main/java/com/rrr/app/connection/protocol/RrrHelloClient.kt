package com.rrr.app.connection.protocol

import com.rrr.app.connection.Target
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom

data class RrrHelloAck(
    val sessionId: Long,
    val version: Int,
    val pairingKnown: Boolean,
    val serverNonce: ByteArray,
    private val encodedHelloFrame: ByteArray,
    private val encodedHelloAckFrame: ByteArray,
) {
    fun transcriptFrames(): List<ByteArray> =
        listOf(encodedHelloFrame.copyOf(), encodedHelloAckFrame.copyOf())
}

class RrrHelloClient(
    private val channel: RrrFrameChannel,
    private val secureRandom: SecureRandom = SecureRandom(),
    /**
     * Délai d'attente de la réponse HELLO_ACK : reste de 2 s en Wi-Fi/USB, porté à 8 s en
     * mode Bluetooth, le temps que VIIPER expose la manette sur le PC (voir
     * [com.rrr.app.connection.bluetooth.BLUETOOTH_SESSION_TIMEOUT_MILLIS]).
     */
    private val finalReplyTimeoutMillis: Int = FINAL_REPLY_TIMEOUT_MILLIS,
) {
    init {
        require(finalReplyTimeoutMillis > 0) { "HELLO reply timeout must be positive" }
    }

    suspend fun begin(
        target: Target,
        pairingId: ByteArray,
        port: Int = UdpDatagramChannel.DEFAULT_PORT,
    ): RrrHelloAck {
        val udpChannel = channel as? UdpDatagramChannel
            ?: throw IllegalStateException("Target-based HELLO is available only for UDP channels")
        udpChannel.connect(target, port)
        return begin(pairingId)
    }

    suspend fun begin(pairingId: ByteArray): RrrHelloAck {
        require(pairingId.size == PAIRING_ID_SIZE) { "Pairing ID must be 16 bytes" }

        val clientNonce = ByteArray(NONCE_SIZE).also(secureRandom::nextBytes)
        val hello = RrrFrame(
            type = RrrMessageType.HELLO,
            sessionId = 0,
            sequence = 0u,
            payload = ByteBuffer.allocate(2 + PAIRING_ID_SIZE + NONCE_SIZE)
                .order(ByteOrder.BIG_ENDIAN)
                .put(VERSION.toByte())
                .put(VERSION.toByte())
                .put(pairingId)
                .put(clientNonce)
                .array(),
        )
        val encodedHello = RrrFrameCodec.encodeUdp(hello)
        println("RRR UDP HELLO send ${encodedHello.size} bytes")
        channel.send(hello)

        val retryDelays = if (channel.supportsDatagramRetransmission) {
            RETRY_DELAYS_MILLIS
        } else {
            emptyList()
        }
        retryDelays.forEach { timeoutMillis ->
            val reply = tryReceive(timeoutMillis)
            if (reply != null) {
                return parseReply(reply, encodedHello)
            }
            channel.send(hello)
        }

        val finalReply = tryReceive(finalReplyTimeoutMillis)
            ?: throw SocketTimeoutException("RRR companion did not answer HELLO")
        return parseReply(finalReply, encodedHello)
    }

    fun newPairingId(): ByteArray = ByteArray(PAIRING_ID_SIZE).also(secureRandom::nextBytes)

    private suspend fun tryReceive(timeoutMillis: Int): RrrFrame? = try {
        channel.receive(timeoutMillis)
    } catch (exception: SocketTimeoutException) {
        null
    } catch (exception: TimeoutCancellationException) {
        throw exception
    }

    private fun parseReply(frame: RrrFrame, encodedHello: ByteArray): RrrHelloAck {
        if (frame.type != RrrMessageType.HELLO_ACK) {
            throw RrrProtocolException("Expected HELLO_ACK from RRR companion")
        }
        println("RRR HELLO_ACK received")
        if (frame.sessionId == 0L || frame.sequence != 0uL || frame.payload.size != HELLO_ACK_SIZE) {
            throw RrrProtocolException("Malformed HELLO_ACK")
        }

        val payload = ByteBuffer.wrap(frame.payload).order(ByteOrder.BIG_ENDIAN)
        val version = payload.get().toInt() and 0xff
        val pairingState = payload.get().toInt() and 0xff
        if (version != VERSION || pairingState !in 0..1) {
            throw RrrProtocolException("Unsupported HELLO_ACK parameters")
        }
        val serverNonce = ByteArray(NONCE_SIZE)
        payload.get(serverNonce)
        return RrrHelloAck(
            sessionId = frame.sessionId,
            version = version,
            pairingKnown = pairingState == PAIRING_KNOWN,
            serverNonce = serverNonce,
            encodedHelloFrame = encodedHello.copyOf(),
            encodedHelloAckFrame = RrrFrameCodec.encodeUdp(frame),
        )
    }

    companion object {
        private const val VERSION = 1
        private const val PAIRING_KNOWN = 1
        private const val PAIRING_ID_SIZE = 16
        private const val NONCE_SIZE = 16
        private const val HELLO_ACK_SIZE = 2 + NONCE_SIZE
        private const val FINAL_REPLY_TIMEOUT_MILLIS = 2000
        private val RETRY_DELAYS_MILLIS = listOf(500, 1000, 2000)
    }
}
