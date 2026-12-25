package com.rrr.app.connection.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class RrrDiscoveryCodecTest {
    @Test
    fun encodesAndDecodesDiscoveryRequestAndResponse() {
        val request = RrrFrameCodec.decodeUdp(RrrDiscoveryCodec.request())
        assertEquals(RrrMessageType.DISCOVER, request.type)
        assertEquals(0, request.sessionId)
        assertEquals(listOf(1.toByte()), request.payload.toList())

        val companion = RrrDiscoveryCodec.response(
            RrrFrame(
                RrrMessageType.DISCOVER_ACK,
                0,
                0u,
                byteArrayOf(),
            ),
            ByteArray(16) { it.toByte() },
            "Windows PC",
            "00:1A:7D:DA:71:13",
        )

        assertEquals("000102030405060708090a0b0c0d0e0f", companion?.companionId)
        assertEquals("Windows PC", companion?.name)
        assertEquals("00:1A:7D:DA:71:13", companion?.bluetoothAddress)
    }

    @Test
    fun decodesResponseWithoutBluetoothAddress() {
        val frame = RrrFrame(
            RrrMessageType.DISCOVER_ACK,
            0,
            0u,
            byteArrayOf(
                1,
                *ByteArray(16) { 0x7f },
                2,
                'P'.code.toByte(),
                'C'.code.toByte(),
                0,
            ),
        )

        val companion = RrrDiscoveryCodec.decodeResponse(frame)

        assertEquals("7f".repeat(16), companion?.companionId)
        assertEquals("PC", companion?.name)
        assertNull(companion?.bluetoothAddress)
    }

    @Test
    fun rejectsMalformedDiscoveryResponse() {
        val malformed = RrrFrame(
            RrrMessageType.DISCOVER_ACK,
            0,
            0u,
            byteArrayOf(1),
        )

        assertThrows(RrrProtocolException::class.java) {
            RrrDiscoveryCodec.decodeResponse(malformed)
        }
    }
}
