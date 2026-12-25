package com.rrr.app.connection.protocol

import com.rrr.app.connection.RrrError
import com.rrr.app.connection.RrrErrorCode
import java.nio.ByteBuffer
import java.nio.ByteOrder

enum class RrrMessageType(val wireValue: Int) {
    HELLO(0x01),
    PAIR(0x02),
    OPEN(0x03),
    READY(0x04),
    HELLO_ACK(0x05),
    DISCOVER(0x06),
    DISCOVER_ACK(0x07),
    STATE(0x10),
    PING(0x20),
    PONG(0x21),
    CLOSE(0x30),
    ERROR(0x3f),
}

data class RrrFrame(
    val type: RrrMessageType,
    val sessionId: Long,
    val sequence: ULong,
    val payload: ByteArray,
) {
    override fun equals(other: Any?): Boolean =
        other is RrrFrame &&
            type == other.type &&
            sessionId == other.sessionId &&
            sequence == other.sequence &&
            payload.contentEquals(other.payload)

    override fun hashCode(): Int {
        var result = type.hashCode()
        result = 31 * result + sessionId.hashCode()
        result = 31 * result + sequence.hashCode()
        result = 31 * result + payload.contentHashCode()
        return result
    }
}

class RrrProtocolException(
    message: String,
    val error: RrrError = RrrError(RrrErrorCode.MALFORMED_MESSAGE, retryable = false),
) : IllegalArgumentException(message)

object RrrFrameCodec {
    const val HEADER_SIZE = 17
    const val MAX_MESSAGE_SIZE = 1200
    private const val VERSION = 1
    private val MAGIC = byteArrayOf('R'.code.toByte(), 'R'.code.toByte(), 'R'.code.toByte())

    fun encodeUdp(frame: RrrFrame): ByteArray {
        validateSessionId(frame.sessionId)
        val messageSize = HEADER_SIZE + frame.payload.size
        if (messageSize > MAX_MESSAGE_SIZE) {
            throw RrrProtocolException("RRR message exceeds $MAX_MESSAGE_SIZE bytes")
        }

        return ByteBuffer.allocate(messageSize)
            .order(ByteOrder.BIG_ENDIAN)
            .put(MAGIC)
            .put(VERSION.toByte())
            .put(frame.type.wireValue.toByte())
            .putInt(frame.sessionId.toInt())
            .putLong(frame.sequence.toLong())
            .put(frame.payload)
            .array()
    }

    fun encodeRfcomm(frame: RrrFrame): ByteArray {
        val message = encodeUdp(frame)
        return ByteBuffer.allocate(Short.SIZE_BYTES + message.size)
            .order(ByteOrder.BIG_ENDIAN)
            .putShort(message.size.toShort())
            .put(message)
            .array()
    }

    fun decodeRfcomm(frame: ByteArray): RrrFrame {
        if (frame.size < Short.SIZE_BYTES) {
            throw RrrProtocolException("Truncated RFCOMM length prefix")
        }
        val buffer = ByteBuffer.wrap(frame).order(ByteOrder.BIG_ENDIAN)
        val messageSize = buffer.short.toInt() and 0xffff
        if (messageSize !in HEADER_SIZE..MAX_MESSAGE_SIZE || buffer.remaining() != messageSize) {
            throw RrrProtocolException("Invalid RFCOMM frame length")
        }
        val message = ByteArray(messageSize)
        buffer.get(message)
        return decodeUdp(message)
    }

    fun decodeUdp(datagram: ByteArray): RrrFrame {
        if (datagram.size < HEADER_SIZE || datagram.size > MAX_MESSAGE_SIZE) {
            throw RrrProtocolException("Invalid RRR datagram size")
        }

        val buffer = ByteBuffer.wrap(datagram).order(ByteOrder.BIG_ENDIAN)
        if (buffer.get() != MAGIC[0] || buffer.get() != MAGIC[1] || buffer.get() != MAGIC[2]) {
            throw RrrProtocolException("Invalid RRR magic")
        }
        val version = buffer.get().toInt() and 0xff
        if (version != VERSION) {
            throw RrrProtocolException("Unsupported RRR protocol version")
        }
        val typeValue = buffer.get().toInt() and 0xff
        val type = RrrMessageType.entries.firstOrNull { it.wireValue == typeValue }
            ?: throw RrrProtocolException("Unknown RRR message type")
        val sessionId = buffer.int.toLong() and 0xffff_ffffL
        val sequence = buffer.long.toULong()
        val payload = ByteArray(buffer.remaining())
        buffer.get(payload)
        return RrrFrame(type, sessionId, sequence, payload)
    }

    private fun validateSessionId(sessionId: Long) {
        if (sessionId !in 0..0xffff_ffffL) {
            throw RrrProtocolException("Session ID is outside the unsigned 32-bit range")
        }
    }
}
