package com.rrr.app.connection.protocol

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RrrFrameCodecTest {
    @Test
    fun roundTripsSharedHelloAndHelloAckFrames() {
        listOf("hello-new-pairing-udp", "hello-ack-known-pairing").forEach { name ->
            val expected = vector(name).getString("messageHex").decodeHex()
            val frame = RrrFrameCodec.decodeUdp(expected)

            assertEquals(expected.toList(), RrrFrameCodec.encodeUdp(frame).toList())
        }
    }

    @Test
    fun roundTripsSharedRfcommLengthPrefixVector() {
        val expected = vector("hello-new-pairing-rfcomm").getString("frameHex").decodeHex()
        val frame = RrrFrameCodec.decodeRfcomm(expected)

        assertEquals(expected.toList(), RrrFrameCodec.encodeRfcomm(frame).toList())
    }

    @Test
    fun rejectsMalformedHeadersAndDatagrams() {
        assertThrows(IllegalArgumentException::class.java) {
            RrrFrameCodec.decodeUdp(ByteArray(RrrFrameCodec.HEADER_SIZE - 1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            RrrFrameCodec.decodeUdp(ByteArray(RrrFrameCodec.MAX_MESSAGE_SIZE + 1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            RrrFrameCodec.decodeUdp(ByteArray(RrrFrameCodec.HEADER_SIZE))
        }
    }

    @Test
    fun rejectsOversizedMessagesAndInvalidSessionIds() {
        assertThrows(IllegalArgumentException::class.java) {
            RrrFrameCodec.encodeUdp(
                RrrFrame(
                    type = RrrMessageType.STATE,
                    sessionId = 0,
                    sequence = 0u,
                    payload = ByteArray(RrrFrameCodec.MAX_MESSAGE_SIZE),
                ),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            RrrFrameCodec.encodeUdp(
                RrrFrame(RrrMessageType.HELLO, sessionId = -1, sequence = 0u, payload = byteArrayOf()),
            )
        }
    }

    private fun vector(name: String): JSONObject {
        val input = requireNotNull(javaClass.classLoader?.getResourceAsStream("protocol-v1.json"))
        val vectors = JSONObject(input.bufferedReader().use { it.readText() }).getJSONArray("vectors")
        return (0 until vectors.length())
            .map { vectors.getJSONObject(it) }
            .first { it.getString("name") == name }
    }

    private fun String.decodeHex(): ByteArray {
        require(length % 2 == 0)
        return chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}
