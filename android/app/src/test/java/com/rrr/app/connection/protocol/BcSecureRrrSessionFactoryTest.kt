package com.rrr.app.connection.protocol

import com.rrr.app.connection.Target
import com.rrr.app.connection.security.PairingSecretStore
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

class BcSecureRrrSessionFactoryTest {
    @Test
    fun datagramRetryResendsTheIdenticalPairFrame() = runBlocking {
        val target = Target("PC", "192.0.2.9")
        val store = FakePairingSecretStore()
        val channel = MemoryChannel(supportsDatagramRetransmission = true, dropFirstStage01 = true)
        val peer = async { runPeer(channel, pairingKnown = false, pairingCode = "731904") }
        val factory = BcSecureRrrSessionFactory(
            channelProvider = { channel },
            pairingSecretStore = store,
        )

        val session = factory.establish(target) { "731904".toCharArray() }
        try {
            val peerResult = peer.await()
            assertEquals(2, channel.sentStage01Frames.size)
            assertArrayEquals(channel.sentStage01Frames[0], channel.sentStage01Frames[1])
            peerResult.cipher.close()
        } finally {
            session.cipher.close()
            session.channel.close()
        }
    }

    @Test
    fun streamRetryResendsStage04AfterNoResponse() = runBlocking {
        val target = Target("PC", "00:11:22:33:44:55")
        val store = FakePairingSecretStore()
        val channel = MemoryChannel(dropFirstStage04 = true)
        val peer = async { runPeer(channel, pairingKnown = false, pairingCode = "731904") }
        val factory = BcSecureRrrSessionFactory(
            channelProvider = { channel },
            pairingSecretStore = store,
        )

        val session = factory.establish(target) { "731904".toCharArray() }
        try {
            val peerResult = peer.await()
            assertEquals(2, channel.sentStage04Frames.size)
            assertArrayEquals(channel.sentStage04Frames[0], channel.sentStage04Frames[1])
            peerResult.cipher.close()
        } finally {
            session.cipher.close()
            session.channel.close()
        }
    }

    @Test
    fun newPairingIsStoredOnlyAfterMutualConfirmation() = runBlocking {
        val target = Target("PC", "192.0.2.10")
        val store = FakePairingSecretStore()
        val channel = MemoryChannel()
        val peer = async { runPeer(channel, pairingKnown = false, pairingCode = "731904") }
        val factory = BcSecureRrrSessionFactory(
            channelProvider = { channel },
            pairingSecretStore = store,
        )

        val session = factory.establish(target) { "731904".toCharArray() }
        try {
            val peerResult = peer.await()
            val savedPairingId = requireNotNull(store.savedPairingId)
            assertArrayEquals(peerResult.pairingId, savedPairingId)
            assertArrayEquals(peerResult.pairingMaster, store.savedSecret)
            assertEquals(1, store.saveForTargetCount)

            val phoneMessage = session.cipher.seal(RrrMessageType.OPEN, byteArrayOf(0x01))
            assertArrayEquals(
                byteArrayOf(0x01),
                peerResult.cipher.open(phoneMessage),
            )
            peerResult.cipher.close()
        } finally {
            session.cipher.close()
            session.channel.close()
        }
    }

    @Test
    fun knownPairingUsesStoredSecretWithoutRequestingCode() = runBlocking {
        val target = Target("PC", "192.0.2.11")
        val pairingId = ByteArray(16) { (it + 1).toByte() }
        val pairingSecret = ByteArray(32) { (it * 3).toByte() }
        val store = FakePairingSecretStore(pairingId, pairingSecret)
        val channel = MemoryChannel()
        val peer = async {
            runPeer(
                channel,
                pairingKnown = true,
                pairingCode = pairingSecret.toHexChars().concatToString(),
            )
        }
        val factory = BcSecureRrrSessionFactory(
            channelProvider = { channel },
            pairingSecretStore = store,
        )

        val session = factory.establish(target) {
            throw AssertionError("Known pairings must not request the six-digit code")
        }
        try {
            val peerResult = peer.await()
            assertEquals(0, store.saveForTargetCount)
            val phoneMessage = session.cipher.seal(RrrMessageType.OPEN, byteArrayOf(0x02))
            assertArrayEquals(byteArrayOf(0x02), peerResult.cipher.open(phoneMessage))
            peerResult.cipher.close()
        } finally {
            session.cipher.close()
            session.channel.close()
        }
    }

    @Test
    fun invalidPeerConfirmationDoesNotPersistPairing() = runBlocking {
        val target = Target("PC", "192.0.2.12")
        val store = FakePairingSecretStore()
        val channel = MemoryChannel()
        val peer = async {
            runPeer(channel, pairingKnown = false, pairingCode = "731904", corruptConfirmation = true)
        }
        val factory = BcSecureRrrSessionFactory(
            channelProvider = { channel },
            pairingSecretStore = store,
        )

        var failure: Exception? = null
        try {
            factory.establish(target) { "731904".toCharArray() }
        } catch (exception: Exception) {
            failure = exception
        }
        val peerResult = peer.await()
        peerResult.cipher.close()
        assertTrue(failure is SecurityException)
        assertEquals(0, store.saveForTargetCount)
        assertTrue(channel.closed)
        assertNull(store.savedSecret)
    }

    private suspend fun runPeer(
        channel: MemoryChannel,
        pairingKnown: Boolean,
        pairingCode: String,
        corruptConfirmation: Boolean = false,
    ): PeerResult {
        val hello = channel.outbound.receive()
        assertEquals(RrrMessageType.HELLO, hello.type)
        val sessionId = 0x1234L
        val helloAck = RrrFrame(
            type = RrrMessageType.HELLO_ACK,
            sessionId = sessionId,
            sequence = 0uL,
            payload = byteArrayOf(1, if (pairingKnown) 1 else 0) + ByteArray(16) { it.toByte() },
        )
        channel.inbound.send(helloAck)
        channel.inbound.send(helloAck)
        val helloBytes = RrrFrameCodec.encodeUdp(hello)
        val helloAckBytes = RrrFrameCodec.encodeUdp(helloAck)
        val pairingId = hello.payload.copyOfRange(2, 18)
        val password = pairingCode.toCharArray()
        val participant = RrrJpakeParticipant(
            role = JpakeRole.PC,
            sessionId = sessionId,
            helloFrame = helloBytes,
            helloAckFrame = helloAckBytes,
            password = password,
            scalarSource = FixedScalarSource(),
        )
        password.fill('\u0000')
        try {
            var stage01: RrrFrame? = null
            while (stage01 == null) {
                val frame = channel.outbound.receive()
                if (frame.type == RrrMessageType.HELLO) {
                    assertArrayEquals(helloBytes, RrrFrameCodec.encodeUdp(frame))
                    channel.inbound.send(helloAck)
                } else {
                    stage01 = frame
                }
            }
            val encodedStage01 = RrrFrameCodec.encodeUdp(stage01)
            val stage02 = participant.processStage01AndCreateStage02(
                encodedStage01,
            )
            val stage02Frame = RrrFrameCodec.decodeUdp(stage02)
            channel.inbound.send(stage02Frame)

            var encodedStage03: ByteArray? = null
            var stage04: RrrFrame? = null
            while (stage04 == null) {
                val frame = channel.outbound.receive()
                when (frame.payload.firstOrNull()) {
                    0x01.toByte() -> {
                        assertArrayEquals(encodedStage01, RrrFrameCodec.encodeUdp(frame))
                        channel.inbound.send(stage02Frame)
                    }
                    0x03.toByte() -> {
                        val encoded = RrrFrameCodec.encodeUdp(frame)
                        if (encodedStage03 == null) {
                            participant.processStage03(encoded)
                            encodedStage03 = encoded
                        } else {
                            assertArrayEquals(encodedStage03, encoded)
                        }
                    }
                    0x04.toByte() -> {
                        checkNotNull(encodedStage03) { "PAIR stage 0x03 must arrive before 0x04" }
                        stage04 = frame
                    }
                    else -> throw AssertionError("Unexpected PAIR stage from phone")
                }
            }
            val receivedStage04 = checkNotNull(stage04)
            val stage05 = participant.verifyStage04AndCreateStage05(
                RrrFrameCodec.encodeUdp(receivedStage04),
            )
            val response = RrrFrameCodec.decodeUdp(stage05)
            if (corruptConfirmation) {
                response.payload[response.payload.lastIndex] =
                    (response.payload.last().toInt() xor 1).toByte()
            }
            channel.inbound.send(response)
            if (corruptConfirmation) return PeerResult(pairingId, ByteArray(0), RrrSessionCipher.fromPrk(
                participant.confirmedSessionKeys().prk,
                sessionId,
                SessionRole.PC,
            ))

            val keys = participant.confirmedSessionKeys()
            return PeerResult(
                pairingId = pairingId,
                pairingMaster = keys.pairingMaster.copyOf(),
                cipher = RrrSessionCipher.fromPrk(keys.prk, sessionId, SessionRole.PC),
            )
        } finally {
            participant.close()
        }
    }

    private class FakePairingSecretStore(
        private val pairingId: ByteArray? = null,
        private val pairingSecret: ByteArray? = null,
    ) : PairingSecretStore {
        var savedPairingId: ByteArray? = null
            private set
        var savedSecret: ByteArray? = null
            private set
        var saveForTargetCount = 0
            private set

        override fun pairingIdFor(target: Target): ByteArray? = pairingId?.copyOf()

        override fun load(pairingId: ByteArray): ByteArray? =
            if (this.pairingId?.contentEquals(pairingId) == true) pairingSecret?.copyOf() else null

        override fun save(pairingId: ByteArray, secret: ByteArray) {
            savedPairingId = pairingId.copyOf()
            savedSecret = secret.copyOf()
        }

        override fun saveForTarget(target: Target, pairingId: ByteArray, secret: ByteArray) {
            saveForTargetCount++
            save(pairingId, secret)
        }

        override fun remove(pairingId: ByteArray) = Unit
    }

    private class MemoryChannel(
        override val supportsDatagramRetransmission: Boolean = false,
        private val dropFirstStage01: Boolean = false,
        private val dropFirstStage04: Boolean = false,
    ) : RrrFrameChannel {
        val outbound = Channel<RrrFrame>(Channel.UNLIMITED)
        val inbound = Channel<RrrFrame>(Channel.UNLIMITED)
        val sentStage01Frames = mutableListOf<ByteArray>()
        val sentStage04Frames = mutableListOf<ByteArray>()
        var closed = false
            private set

        override suspend fun send(frame: RrrFrame) {
            if (frame.type == RrrMessageType.PAIR && frame.payload.firstOrNull() == 0x01.toByte()) {
                sentStage01Frames += RrrFrameCodec.encodeUdp(frame)
                if (dropFirstStage01 && sentStage01Frames.size == 1) return
            }
            if (frame.type == RrrMessageType.PAIR && frame.payload.firstOrNull() == 0x04.toByte()) {
                sentStage04Frames += RrrFrameCodec.encodeUdp(frame)
                if (dropFirstStage04 && sentStage04Frames.size == 1) return
            }
            outbound.send(frame)
        }

        override suspend fun receive(timeoutMillis: Int?): RrrFrame =
            if (timeoutMillis == null) inbound.receive()
            else withTimeoutOrNull(timeoutMillis.toLong()) { inbound.receive() }
                ?: throw java.net.SocketTimeoutException("Memory channel timed out")

        override fun close() {
            closed = true
            inbound.close()
            outbound.close()
        }
    }

    private class FixedScalarSource : JpakeScalarSource {
        private var value = BigInteger.valueOf(17)

        override fun nextScalar(): BigInteger = value.also {
            value = value.add(BigInteger.ONE)
        }
    }

    private data class PeerResult(
        val pairingId: ByteArray,
        val pairingMaster: ByteArray,
        val cipher: RrrSessionCipher,
    )

    private fun ByteArray.toHexChars(): CharArray =
        joinToString("") { "%02x".format(it.toInt() and 0xff) }.toCharArray()
}
