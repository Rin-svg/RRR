package com.rrr.app.connection.protocol

import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

enum class SessionRole {
    PHONE,
    PC,
}

class RrrSessionCipher private constructor(
    val sessionId: Long,
    val role: SessionRole,
    private var phoneToPcKey: ByteArray,
    private var pcToPhoneKey: ByteArray,
    private var audioKey: ByteArray,
    private var micKey: ByteArray,
) : AutoCloseable {
    private var nextOutboundSequence = 0uL
    private var outboundExhausted = false
    private var lastInboundSequence: ULong? = null
    private var closed = false

    @Synchronized
    fun seal(type: RrrMessageType, plaintext: ByteArray): RrrFrame {
        checkOpen()
        require(type in outboundTypes()) {
            "Message type is not allowed in this direction"
        }
        check(!outboundExhausted) { "Session sequence number is exhausted" }

        val sequence = nextOutboundSequence
        val header = RrrFrameCodec.encodeUdp(
            RrrFrame(type, sessionId, sequence, byteArrayOf()),
        )
        val ciphertext = encrypt(outboundKey(), nonce(sequence), header, plaintext)
        val protectedFrame = RrrFrame(type, sessionId, sequence, ciphertext)
        RrrFrameCodec.encodeUdp(protectedFrame)

        if (sequence == ULong.MAX_VALUE) {
            outboundExhausted = true
        } else {
            nextOutboundSequence = sequence + 1u
        }
        return protectedFrame
    }

    @Synchronized
    fun open(frame: RrrFrame): ByteArray {
        return openIfFresh(frame)
            ?: throw SecurityException("RRR frame is a duplicate or older than the last accepted frame")
    }

    @Synchronized
    fun openIfFresh(frame: RrrFrame): ByteArray? {
        checkOpen()
        require(frame.type in inboundTypes()) {
            "Message type is not allowed in this direction"
        }
        if (frame.sessionId != sessionId) {
            throw SecurityException("RRR frame belongs to another session")
        }
        if (frame.payload.size < GCM_TAG_SIZE) {
            throw SecurityException("RRR protected payload is shorter than its GCM tag")
        }
        val lastAccepted = lastInboundSequence
        if (lastAccepted != null && frame.sequence <= lastAccepted) {
            return null
        }

        val header = RrrFrameCodec.encodeUdp(
            RrrFrame(frame.type, frame.sessionId, frame.sequence, byteArrayOf()),
        )
        val plaintext = decrypt(inboundKey(), nonce(frame.sequence), header, frame.payload)
        lastInboundSequence = frame.sequence
        return plaintext
    }

    @Synchronized
    fun copyAudioKey(): ByteArray {
        checkOpen()
        return audioKey.copyOf()
    }

    @Synchronized
    fun copyMicKey(): ByteArray {
        checkOpen()
        return micKey.copyOf()
    }

    @Synchronized
    override fun close() {
        if (!closed) {
            phoneToPcKey.fill(0)
            pcToPhoneKey.fill(0)
            audioKey.fill(0)
            micKey.fill(0)
            closed = true
        }
    }

    private fun outboundKey() = when (role) {
        SessionRole.PHONE -> phoneToPcKey
        SessionRole.PC -> pcToPhoneKey
    }

    private fun inboundKey() = when (role) {
        SessionRole.PHONE -> pcToPhoneKey
        SessionRole.PC -> phoneToPcKey
    }

    private fun outboundTypes() = when (role) {
        SessionRole.PHONE -> PHONE_TO_PC_TYPES + BIDIRECTIONAL_TYPES
        SessionRole.PC -> PC_TO_PHONE_TYPES + BIDIRECTIONAL_TYPES
    }

    private fun inboundTypes() = when (role) {
        SessionRole.PHONE -> PC_TO_PHONE_TYPES + BIDIRECTIONAL_TYPES
        SessionRole.PC -> PHONE_TO_PC_TYPES + BIDIRECTIONAL_TYPES
    }

    private fun nonce(sequence: ULong): ByteArray =
        ByteBuffer.allocate(NONCE_SIZE)
            .order(ByteOrder.BIG_ENDIAN)
            .putInt(sessionId.toInt())
            .putLong(sequence.toLong())
            .array()

    private fun checkOpen() {
        check(!closed) { "RRR session cipher is closed" }
    }

    companion object {
        private const val GCM_TAG_SIZE = 16
        private const val NONCE_SIZE = 12
        private const val KEY_SIZE = 32

        private val PHONE_TO_PC_TYPES = setOf(
            RrrMessageType.OPEN,
            RrrMessageType.STATE,
            RrrMessageType.PING,
        )
        private val PC_TO_PHONE_TYPES = setOf(
            RrrMessageType.READY,
            RrrMessageType.PONG,
            RrrMessageType.ERROR,
        )
        private val BIDIRECTIONAL_TYPES = setOf(
            RrrMessageType.CLOSE,
        )

        fun fromPrk(
            prk: ByteArray,
            sessionId: Long,
            role: SessionRole,
        ): RrrSessionCipher {
            require(prk.size == KEY_SIZE) { "HKDF PRK must be 32 bytes" }
            require(sessionId in 1..0xffff_ffffL) {
                "Encrypted sessions require a nonzero unsigned 32-bit session ID"
            }

            return RrrSessionCipher(
                sessionId = sessionId,
                role = role,
                phoneToPcKey = hkdfExpand(prk, PHONE_TO_PC_INFO),
                pcToPhoneKey = hkdfExpand(prk, PC_TO_PHONE_INFO),
                audioKey = hkdfExpand(prk, GAME_AUDIO_V2_INFO),
                micKey = hkdfExpand(prk, MIC_AUDIO_V2_INFO),
            )
        }

        private fun hkdfExpand(prk: ByteArray, info: ByteArray): ByteArray {
            val generator = HKDFBytesGenerator(SHA256Digest())
            generator.init(HKDFParameters.skipExtractParameters(prk, info))
            return ByteArray(KEY_SIZE).also { generator.generateBytes(it, 0, it.size) }
        }

        private fun encrypt(
            key: ByteArray,
            nonce: ByteArray,
            aad: ByteArray,
            plaintext: ByteArray,
        ): ByteArray = crypt(Cipher.ENCRYPT_MODE, key, nonce, aad, plaintext)

        private fun decrypt(
            key: ByteArray,
            nonce: ByteArray,
            aad: ByteArray,
            ciphertext: ByteArray,
        ): ByteArray = try {
            crypt(Cipher.DECRYPT_MODE, key, nonce, aad, ciphertext)
        } catch (exception: AEADBadTagException) {
            throw SecurityException("RRR GCM authentication failed", exception)
        }

        private fun crypt(
            mode: Int,
            key: ByteArray,
            nonce: ByteArray,
            aad: ByteArray,
            input: ByteArray,
        ): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                mode,
                SecretKeySpec(key, "AES"),
                GCMParameterSpec(GCM_TAG_SIZE * Byte.SIZE_BITS, nonce),
            )
            cipher.updateAAD(aad)
            return cipher.doFinal(input)
        }

        private val PHONE_TO_PC_INFO = "RRR/v1/aes-256-gcm/phone-to-pc".toByteArray(Charsets.UTF_8)
        private val PC_TO_PHONE_INFO = "RRR/v1/aes-256-gcm/pc-to-phone".toByteArray(Charsets.UTF_8)
        private val GAME_AUDIO_V2_INFO = "RRR/v2/aes-256-gcm/game-audio".toByteArray(Charsets.UTF_8)
        private val MIC_AUDIO_V2_INFO = "RRR/v2/aes-256-gcm/mic-audio".toByteArray(Charsets.UTF_8)
    }
}
