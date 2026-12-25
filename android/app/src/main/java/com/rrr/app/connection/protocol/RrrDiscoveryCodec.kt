package com.rrr.app.connection.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder

data class DiscoveredCompanion(
    val companionId: String,
    val name: String,
    val bluetoothAddress: String?,
)

object RrrDiscoveryCodec {
    private const val SCHEMA_VERSION = 1
    private const val COMPANION_ID_SIZE = 16
    private const val MAX_NAME_BYTES = 64

    fun request(): ByteArray =
        RrrFrameCodec.encodeUdp(
            RrrFrame(
                type = RrrMessageType.DISCOVER,
                sessionId = 0,
                sequence = 0u,
                payload = byteArrayOf(SCHEMA_VERSION.toByte()),
            ),
        )

    fun response(
        frame: RrrFrame,
        companionId: ByteArray,
        name: String,
        bluetoothAddress: String?,
    ): DiscoveredCompanion? {
        if (frame.type != RrrMessageType.DISCOVER_ACK) return null
        if (frame.sessionId != 0L || frame.sequence != 0uL) {
            throw RrrProtocolException("Invalid RRR discovery header")
        }
        require(companionId.size == COMPANION_ID_SIZE) {
            "Companion ID must be $COMPANION_ID_SIZE bytes"
        }

        val nameBytes = name.toByteArray(Charsets.UTF_8)
        require(nameBytes.isNotEmpty() && nameBytes.size <= MAX_NAME_BYTES) {
            "Companion name must contain 1 to $MAX_NAME_BYTES UTF-8 bytes"
        }
        val macBytes = bluetoothAddress?.let(::parseBluetoothAddress)
        val payload = ByteBuffer.allocate(
            1 + COMPANION_ID_SIZE + 1 + nameBytes.size + 1 + (macBytes?.size ?: 0),
        )
            .order(ByteOrder.BIG_ENDIAN)
            .put(SCHEMA_VERSION.toByte())
            .put(companionId)
            .put(nameBytes.size.toByte())
            .put(nameBytes)
            .put(if (macBytes == null) 0 else macBytes.size.toByte())
            .apply { if (macBytes != null) put(macBytes) }
            .array()

        return decodeResponse(
            RrrFrame(
                RrrMessageType.DISCOVER_ACK,
                0,
                0u,
                payload,
            ),
        )
    }

    fun decodeResponse(frame: RrrFrame): DiscoveredCompanion? {
        if (frame.type != RrrMessageType.DISCOVER_ACK) return null
        if (frame.sessionId != 0L || frame.sequence != 0uL) {
            throw RrrProtocolException("Invalid RRR discovery header")
        }
        if (frame.payload.size < 1 + COMPANION_ID_SIZE + 1 + 1) {
            throw RrrProtocolException("Truncated RRR discovery response")
        }

        val buffer = ByteBuffer.wrap(frame.payload).order(ByteOrder.BIG_ENDIAN)
        if ((buffer.get().toInt() and 0xff) != SCHEMA_VERSION) {
            throw RrrProtocolException("Unsupported RRR discovery schema")
        }
        val companionId = ByteArray(COMPANION_ID_SIZE)
        buffer.get(companionId)
        val nameSize = buffer.get().toInt() and 0xff
        if (nameSize !in 1..MAX_NAME_BYTES || buffer.remaining() < nameSize + 1) {
            throw RrrProtocolException("Invalid RRR discovery name length")
        }
        val nameBytes = ByteArray(nameSize)
        buffer.get(nameBytes)
        val name = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(nameBytes)).toString()
        } catch (exception: java.nio.charset.CharacterCodingException) {
            throw RrrProtocolException("Invalid UTF-8 in RRR discovery name")
        }
        if (name.isBlank()) throw RrrProtocolException("Empty RRR discovery name")

        val bluetoothAddressSize = buffer.get().toInt() and 0xff
        val bluetoothAddress = when (bluetoothAddressSize) {
            0 -> null
            6 -> {
                if (buffer.remaining() != bluetoothAddressSize) {
                    throw RrrProtocolException("Invalid Bluetooth address length")
                }
                val address = ByteArray(bluetoothAddressSize)
                buffer.get(address)
                address.joinToString(":") { "%02X".format(it.toInt() and 0xff) }
            }
            else -> throw RrrProtocolException("Invalid Bluetooth address length")
        }
        if (buffer.hasRemaining()) throw RrrProtocolException("Trailing RRR discovery data")

        return DiscoveredCompanion(
            companionId = companionId.joinToString("") { "%02x".format(it.toInt() and 0xff) },
            name = name,
            bluetoothAddress = bluetoothAddress,
        )
    }

    private fun parseBluetoothAddress(address: String): ByteArray {
        val octets = address.split(':')
        require(octets.size == 6 && octets.all { it.length == 2 && it.toIntOrNull(16) != null }) {
            "Bluetooth address must be six hexadecimal octets"
        }
        return ByteArray(6) { octets[it].toInt(16).toByte() }
    }
}
