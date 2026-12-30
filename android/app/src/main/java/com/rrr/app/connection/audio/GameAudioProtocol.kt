package com.rrr.app.connection.audio

import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Identifiants cryptographiques d'une session audio v2 dérivés de la session J-PAKE active.
 */
class AudioSessionCredentials(
    val sessionId: Long,
    audioKey: ByteArray,
    micKey: ByteArray = audioKey,
) : AutoCloseable {
    private val key: ByteArray = audioKey.copyOf()
    private val mic: ByteArray = micKey.copyOf()

    init {
        require(sessionId in 1..0xffff_ffffL) { "Audio session ID must be nonzero uint32" }
        require(key.size == GameAudioProtocol.KEY_BYTES) { "Audio key must be 32 bytes" }
        require(mic.size == GameAudioProtocol.KEY_BYTES) { "Mic key must be 32 bytes" }
    }

    internal fun keyBytes(): ByteArray = key

    internal fun micKeyBytes(): ByteArray = mic

    override fun close() {
        key.fill(0)
        mic.fill(0)
    }
}

/**
 * En-tête et chiffrement AES-256-GCM du protocole audio v2 (cahier §5) :
 * - 48 kHz stéréo PCM 16 bits, trames de 5 ms (240 échantillons/canal = 960 octets),
 * - En-tête de 18 octets (little-endian, utilisé comme AAD GCM),
 * - Charge utile chiffrée variable (960 octets pour Audio, 0 pour Silence, ASCII pour Control),
 * - Tag d'authentification GCM de 16 octets -> total PCM = 994 octets (< 1 400 octets MTU).
 *
 * Nonce unique de 12 octets : sessionId (uint32 LE) || sequence (uint32 LE) || direction+type+flags (uint32 LE).
 */
internal object GameAudioProtocol {
    const val SIGNATURE: Byte = 0x52 // 'R'
    const val VERSION: Byte = 0x02

    const val TYPE_AUDIO: Byte = 1
    const val TYPE_SILENCE: Byte = 2
    const val TYPE_CONTROL: Byte = 3

    const val FLAG_START: Byte = 0x01
    const val FLAG_DISCONTINUITY: Byte = 0x02
    const val FLAG_REDUNDANCY: Byte = 0x04

    const val CODEC_PCM: Int = 0
    const val CHANNELS_MONO: Int = 1
    const val CHANNELS_STEREO: Int = 2

    const val HEADER_BYTES = 18
    const val TAG_BYTES = 16
    const val KEY_BYTES = 32
    const val NONCE_BYTES = 12
    const val MAX_PACKET_BYTES = 1_400

    const val SAMPLE_RATE_HZ = 48_000
    const val FRAME_DURATION_MS = 5
    const val FRAME_SAMPLES_PER_CHANNEL = SAMPLE_RATE_HZ * FRAME_DURATION_MS / 1000 // 240
    const val FRAME_PCM_BYTES = FRAME_SAMPLES_PER_CHANNEL * CHANNELS_STEREO * 2 // 960
    const val AUDIO_PACKET_BYTES = HEADER_BYTES + FRAME_PCM_BYTES + TAG_BYTES // 994
    const val SILENCE_PACKET_BYTES = HEADER_BYTES + TAG_BYTES // 34

    private const val DIRECTION_PHONE_TO_PC: Int = 0x8000_0000.toInt()
    private const val DIRECTION_PC_TO_PHONE: Int = 0

    data class DecodedHeader(
        val type: Byte,
        val flags: Byte,
        val sessionId: Long,
        val sequence: Int,
        val timestampSamples: Int,
        val codec: Int,
        val channels: Int,
    )

    fun codecChannelsByte(codec: Int, channels: Int): Byte =
        (((codec and 0x07) shl 2) or (channels and 0x03)).toByte()

    fun isV2Signature(data: ByteArray, length: Int): Boolean =
        length >= 2 && data[0] == SIGNATURE && data[1] == VERSION

    fun hasKnownMagicButWrongVersion(data: ByteArray, length: Int): Boolean =
        length >= 2 && data[0] == SIGNATURE && data[1] != VERSION

    fun writeHeader(
        dst: ByteArray,
        type: Byte,
        flags: Byte,
        sessionId: Long,
        sequence: Int,
        timestampSamples: Int,
        codec: Int = CODEC_PCM,
        channels: Int = CHANNELS_STEREO,
    ) {
        dst[0] = SIGNATURE
        dst[1] = VERSION
        dst[2] = type
        dst[3] = flags
        writeUInt32Le(dst, 4, sessionId.toInt())
        writeUInt32Le(dst, 8, sequence)
        writeUInt32Le(dst, 12, timestampSamples)
        dst[16] = codecChannelsByte(codec, channels)
        dst[17] = 0
    }

    fun readHeader(src: ByteArray, length: Int): DecodedHeader? {
        if (length < HEADER_BYTES + TAG_BYTES) return null
        if (src[0] != SIGNATURE || src[1] != VERSION) return null
        val type = src[2]
        val flags = src[3]
        val sessionId = readUInt32Le(src, 4).toLong() and 0xffff_ffffL
        val sequence = readUInt32Le(src, 8)
        val timestamp = readUInt32Le(src, 12)
        val cc = src[16].toInt() and 0xff
        val channels = cc and 0x03
        val codec = (cc shr 2) and 0x07
        return DecodedHeader(type, flags, sessionId, sequence, timestamp, codec, channels)
    }

    fun buildNonce(
        dst: ByteArray,
        sessionId: Long,
        sequence: Int,
        type: Byte,
        flags: Byte,
        fromPhone: Boolean,
    ) {
        writeUInt32Le(dst, 0, sessionId.toInt())
        writeUInt32Le(dst, 4, sequence)
        val dir = if (fromPhone) DIRECTION_PHONE_TO_PC else DIRECTION_PC_TO_PHONE
        val tag = dir or ((flags.toInt() and 0xff) shl 8) or (type.toInt() and 0xff)
        writeUInt32Le(dst, 8, tag)
    }

    fun sealPacket(
        key: ByteArray,
        sessionId: Long,
        type: Byte,
        flags: Byte,
        sequence: Int,
        timestampSamples: Int,
        plaintext: ByteArray,
        plaintextLength: Int = plaintext.size,
        fromPhone: Boolean = true,
        codec: Int = CODEC_PCM,
        channels: Int = CHANNELS_STEREO,
        output: ByteArray = ByteArray(HEADER_BYTES + plaintextLength + TAG_BYTES),
        nonceScratch: ByteArray = ByteArray(NONCE_BYTES),
        keySpec: SecretKeySpec? = null,
    ): Int {
        require(HEADER_BYTES + plaintextLength + TAG_BYTES <= MAX_PACKET_BYTES) {
            "Audio packet exceeds MTU cap ($MAX_PACKET_BYTES bytes)"
        }
        writeHeader(output, type, flags, sessionId, sequence, timestampSamples, codec, channels)
        buildNonce(nonceScratch, sessionId, sequence, type, flags, fromPhone)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            keySpec ?: SecretKeySpec(key, "AES"),
            GCMParameterSpec(TAG_BYTES * 8, nonceScratch),
        )
        cipher.updateAAD(output, 0, HEADER_BYTES)
        val written = cipher.doFinal(plaintext, 0, plaintextLength, output, HEADER_BYTES)
        return HEADER_BYTES + written
    }

    fun openPacket(
        key: ByteArray,
        expectedSessionId: Long,
        packet: ByteArray,
        packetLength: Int,
        fromPhone: Boolean = false,
        plaintextOut: ByteArray = ByteArray((packetLength - HEADER_BYTES - TAG_BYTES).coerceAtLeast(0)),
        nonceScratch: ByteArray = ByteArray(NONCE_BYTES),
        cipherReuse: Cipher? = null,
        keySpec: SecretKeySpec? = null,
    ): Pair<DecodedHeader, Int>? {
        val header = readHeader(packet, packetLength) ?: return null
        if (header.sessionId != expectedSessionId) return null
        val cipherLen = packetLength - HEADER_BYTES
        if (cipherLen < TAG_BYTES) return null

        buildNonce(nonceScratch, header.sessionId, header.sequence, header.type, header.flags, fromPhone)
        return try {
            val cipher = cipherReuse ?: Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                keySpec ?: SecretKeySpec(key, "AES"),
                GCMParameterSpec(TAG_BYTES * 8, nonceScratch),
            )
            cipher.updateAAD(packet, 0, HEADER_BYTES)
            val plainLen = cipher.doFinal(packet, HEADER_BYTES, cipherLen, plaintextOut, 0)
            header to plainLen
        } catch (_: Exception) {
            null
        }
    }

    internal fun writeUInt32Le(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xff).toByte()
        dst[offset + 1] = ((value shr 8) and 0xff).toByte()
        dst[offset + 2] = ((value shr 16) and 0xff).toByte()
        dst[offset + 3] = ((value shr 24) and 0xff).toByte()
    }

    internal fun readUInt32Le(src: ByteArray, offset: Int): Int =
        (src[offset].toInt() and 0xff) or
            ((src[offset + 1].toInt() and 0xff) shl 8) or
            ((src[offset + 2].toInt() and 0xff) shl 16) or
            ((src[offset + 3].toInt() and 0xff) shl 24)
}
