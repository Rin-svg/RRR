package com.rrr.app.connection.protocol

import com.rrr.app.connection.Target
import com.rrr.app.connection.security.PairingSecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import java.net.SocketTimeoutException
import java.security.SecureRandom

class BcSecureRrrSessionFactory(
    private val channelProvider: suspend (Target) -> RrrFrameChannel,
    private val pairingSecretStore: PairingSecretStore,
    private val secureRandom: SecureRandom = SecureRandom(),
    /**
     * Délai d'attente des réponses finales HELLO/PAIR : 2 s en Wi-Fi/USB, 8 s en Bluetooth
     * ([com.rrr.app.connection.bluetooth.BLUETOOTH_SESSION_TIMEOUT_MILLIS]) car VIIPER met
     * 300 à 600 ms (parfois plus au premier montage HID) avant de répondre.
     */
    private val finalReplyTimeoutMillis: Int = FINAL_REPLY_TIMEOUT_MILLIS,
) : SecureRrrSessionFactory {
    init {
        require(finalReplyTimeoutMillis > 0) { "Final reply timeout must be positive" }
    }

    override suspend fun establish(
        target: Target,
        requestPairingCode: suspend () -> CharArray,
    ): EstablishedRrrSession {
        val (storedPairingId, storedSecret) = withContext(Dispatchers.IO) {
            val pairingId = pairingSecretStore.pairingIdFor(target)
            pairingId to pairingId?.let(pairingSecretStore::load)
        }
        if (storedPairingId != null && storedSecret == null) {
            throw SecurityException("Stored pairing ID has no matching secret")
        }
        if (storedSecret != null && storedSecret.size != PAIRING_SECRET_SIZE) {
            storedSecret.fill(0)
            throw SecurityException("Stored pairing secret has an invalid size")
        }

        val pairingId = storedPairingId ?: ByteArray(PAIRING_ID_SIZE).also(secureRandom::nextBytes)
        var channel: RrrFrameChannel? = null
        var participant: RrrJpakeParticipant? = null
        var cipher: RrrSessionCipher? = null
        var password: CharArray? = null
        var established = false
        try {
            channel = channelProvider(target)
            val helloAck = RrrHelloClient(
                channel,
                secureRandom,
                finalReplyTimeoutMillis,
            ).begin(pairingId)
            if (helloAck.pairingKnown != (storedSecret != null)) {
                throw SecurityException("Phone and PC disagree about the pairing state")
            }

            password = storedSecret?.toHexChars() ?: requestPairingCode()
            if (storedSecret == null && !password.isPairingCode()) {
                throw IllegalArgumentException("Pairing code must contain exactly six digits")
            }
            val transcriptFrames = helloAck.transcriptFrames()
            participant = RrrJpakeParticipant(
                role = JpakeRole.PHONE,
                sessionId = helloAck.sessionId,
                helloFrame = transcriptFrames[0],
                helloAckFrame = transcriptFrames[1],
                password = password,
                scalarSource = SecureJpakeScalarSource(secureRandom),
            )
            password.fill('\u0000')
            password = null

            val stage01 = participant.createStage01()
            println("RRR PAIR stage 01 created")
            val stage02 = exchange(
                channel = channel,
                outboundBytes = stage01,
                sessionId = helloAck.sessionId,
                expectedSequence = 0uL,
                expectedStage = STAGE_02,
                ignoredFrames = listOf(transcriptFrames[1]),
            )
            val stage03 = participant.processStage02(stage02)
            val stage04 = participant.createStage04()
            println("RRR PAIR stage 03 processed; stage 04 created")
            val stage05 = exchange(
                channel = channel,
                outboundBytes = stage04,
                sessionId = helloAck.sessionId,
                expectedSequence = 1uL,
                expectedStage = STAGE_05,
                duplicateResponses = listOf(stage02 to stage03),
                ignoredFrames = listOf(transcriptFrames[1]),
                retryPrelude = listOf(stage03),
            )
            println("RRR PAIR stage 05 received")
            val keys = participant.verifyStage05(stage05)
            println("RRR PAIR mutual confirmation complete")

            if (storedSecret == null) {
                withContext(Dispatchers.IO) {
                    pairingSecretStore.saveForTarget(target, pairingId, keys.pairingMaster)
                }
            }
            cipher = RrrSessionCipher.fromPrk(
                prk = keys.prk,
                sessionId = helloAck.sessionId,
                role = SessionRole.PHONE,
            )
            val result = EstablishedRrrSession(
                channel,
                cipher,
                ignoredHandshakeFrames = listOf(transcriptFrames[1], stage02, stage05),
            )
            established = true
            channel = null
            cipher = null
            return result
        } finally {
            password?.fill('\u0000')
            storedSecret?.fill(0)
            pairingId.fill(0)
            participant?.close()
            if (!established) {
                cipher?.close()
                channel?.close()
            }
        }
    }

    private suspend fun exchange(
        channel: RrrFrameChannel,
        outboundBytes: ByteArray,
        sessionId: Long,
        expectedSequence: ULong,
        expectedStage: Byte,
        duplicateResponses: List<Pair<ByteArray, ByteArray>> = emptyList(),
        ignoredFrames: List<ByteArray> = emptyList(),
        retryPrelude: List<ByteArray> = emptyList(),
    ): ByteArray {
        val outbound = RrrFrameCodec.decodeUdp(outboundBytes)
        retryPrelude.forEach { channel.send(RrrFrameCodec.decodeUdp(it)) }
        channel.send(outbound)
        if (!channel.supportsDatagramRetransmission) {
            return exchangeWithStreamRetries(
                channel = channel,
                sessionId = sessionId,
                expectedSequence = expectedSequence,
                expectedStage = expectedStage,
                duplicateResponses = duplicateResponses,
                ignoredFrames = ignoredFrames,
                retryPrelude = retryPrelude,
                outbound = outbound,
            )
        }
        if (outbound.payload.firstOrNull() == 0x04.toByte()) {
            println("RRR PAIR stage 04 write completed")
        }
        for (retryDelay in RETRY_DELAYS_MILLIS) {
            val response = receiveExpected(
                channel,
                retryDelay,
                sessionId,
                expectedSequence,
                expectedStage,
                duplicateResponses,
                ignoredFrames,
            )
            if (response != null) return response
            retryPrelude.forEach { channel.send(RrrFrameCodec.decodeUdp(it)) }
            channel.send(outbound)
        }
        return receiveExpected(
            channel,
            finalReplyTimeoutMillis,
            sessionId,
            expectedSequence,
            expectedStage,
            duplicateResponses,
            ignoredFrames,
        ) ?: throw SocketTimeoutException("RRR companion did not answer PAIR stage")
    }

    private suspend fun exchangeWithStreamRetries(
        channel: RrrFrameChannel,
        sessionId: Long,
        expectedSequence: ULong,
        expectedStage: Byte,
        duplicateResponses: List<Pair<ByteArray, ByteArray>>,
        ignoredFrames: List<ByteArray>,
        retryPrelude: List<ByteArray>,
        outbound: RrrFrame,
    ): ByteArray = coroutineScope {
        val response = async {
            receiveExpected(
                channel,
                finalReplyTimeoutMillis,
                sessionId,
                expectedSequence,
                expectedStage,
                duplicateResponses,
                ignoredFrames,
            )
        }
        for (retryDelay in STREAM_RETRY_DELAYS_MILLIS) {
            val received = withTimeoutOrNull(retryDelay.toLong()) { response.await() }
            if (received != null) return@coroutineScope received
            retryPrelude.forEach { channel.send(RrrFrameCodec.decodeUdp(it)) }
            channel.send(outbound)
        }
        response.await() ?: throw SocketTimeoutException("RRR companion did not answer PAIR stage")
    }

    private suspend fun receiveExpected(
        channel: RrrFrameChannel,
        timeoutMillis: Int,
        sessionId: Long,
        expectedSequence: ULong,
        expectedStage: Byte,
        duplicateResponses: List<Pair<ByteArray, ByteArray>>,
        ignoredFrames: List<ByteArray>,
    ): ByteArray? {
        if (!channel.supportsDatagramRetransmission) {
            while (true) {
                val frame = channel.receive()
                val encoded = RrrFrameCodec.encodeUdp(frame)
                if (ignoredFrames.any { it.contentEquals(encoded) }) {
                    continue
                }
                val recovery = duplicateResponses.firstOrNull { (duplicate, _) ->
                    duplicate.contentEquals(encoded)
                }
                if (recovery != null) {
                    channel.send(RrrFrameCodec.decodeUdp(recovery.second))
                    continue
                }
                return validateExpected(frame, sessionId, expectedSequence, expectedStage)
            }
        }

        val deadline = System.nanoTime() + timeoutMillis * NANOS_PER_MILLI
        while (true) {
            val remainingMillis = ((deadline - System.nanoTime() + NANOS_PER_MILLI - 1) /
                NANOS_PER_MILLI).toInt()
            if (remainingMillis <= 0) return null
            val frame = try {
                withTimeoutOrNull(remainingMillis.toLong()) {
                    channel.receive(remainingMillis)
                }
            } catch (_: SocketTimeoutException) {
                null
            } ?: return null

            val encoded = RrrFrameCodec.encodeUdp(frame)
            if (ignoredFrames.any { it.contentEquals(encoded) }) {
                continue
            }
            val recovery = duplicateResponses.firstOrNull { (duplicate, _) ->
                duplicate.contentEquals(encoded)
            }
            if (recovery != null) {
                channel.send(RrrFrameCodec.decodeUdp(recovery.second))
                continue
            }
            return validateExpected(frame, sessionId, expectedSequence, expectedStage)
        }
    }

    private fun validateExpected(
        frame: RrrFrame,
        sessionId: Long,
        expectedSequence: ULong,
        expectedStage: Byte,
    ): ByteArray {
        if (
            frame.type != RrrMessageType.PAIR ||
            frame.sessionId != sessionId ||
            frame.sequence != expectedSequence ||
            frame.payload.firstOrNull() != expectedStage
        ) {
            throw RrrProtocolException("Unexpected PAIR response")
        }
        return RrrFrameCodec.encodeUdp(frame)
    }

    private fun CharArray.isPairingCode(): Boolean =
        size == PAIRING_CODE_SIZE && all { it in '0'..'9' }

    private fun ByteArray.toHexChars(): CharArray =
        CharArray(size * 2) { index ->
            val value = this[index / 2].toInt() and 0xff
            HEX_DIGITS[if (index % 2 == 0) value ushr 4 else value and 0x0f]
        }

    companion object {
        private const val PAIRING_ID_SIZE = 16
        private const val PAIRING_SECRET_SIZE = 32
        private const val PAIRING_CODE_SIZE = 6
        private const val FINAL_REPLY_TIMEOUT_MILLIS = 2000
        private const val NANOS_PER_MILLI = 1_000_000L
        private const val STAGE_02: Byte = 0x02
        private const val STAGE_05: Byte = 0x05
        private val RETRY_DELAYS_MILLIS = listOf(500, 1000, 2000)
        private val STREAM_RETRY_DELAYS_MILLIS = listOf(500, 1000, 2000)
        private const val HEX_DIGITS = "0123456789abcdef"
    }
}
