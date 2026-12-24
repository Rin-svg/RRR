package com.rrr.app.connection.protocol

import com.rrr.app.connection.Target
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.security.SecureRandom

class RrrHelloClientTest {
    @Test
    fun sendsSharedHelloAndParsesSharedHelloAck() = runBlocking {
        val pairingId = "00112233445566778899aabbccddeeff".decodeHex()
        val clientNonce = "ffeeddccbbaa99887766554433221100".decodeHex()
        val hello = vector("hello-new-pairing-udp").getString("messageHex").decodeHex()
        val helloAck = vector("hello-ack-known-pairing").getString("messageHex").decodeHex()

        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { server ->
            UdpDatagramChannel(receiveTimeoutMillis = 2000).use { channel ->
                val serverJob = async(Dispatchers.IO) {
                    val buffer = ByteArray(RrrFrameCodec.MAX_MESSAGE_SIZE)
                    val request = DatagramPacket(buffer, buffer.size)
                    server.soTimeout = 4000
                    server.receive(request)
                    assertEquals(hello.toList(), request.data.copyOf(request.length).toList())
                    val retryBuffer = ByteArray(RrrFrameCodec.MAX_MESSAGE_SIZE)
                    val retry = DatagramPacket(retryBuffer, retryBuffer.size)
                    server.receive(retry)
                    assertEquals(hello.toList(), retry.data.copyOf(retry.length).toList())
                    server.send(
                        DatagramPacket(
                            helloAck,
                            helloAck.size,
                            retry.address,
                            retry.port,
                        ),
                    )
                }
                val response = RrrHelloClient(channel, FixedSecureRandom(clientNonce))
                    .begin(
                        Target("loopback", "127.0.0.1"),
                        pairingId,
                        port = server.localPort,
                    )
                serverJob.await()

                assertEquals(0x11223344L, response.sessionId)
                assertEquals(1, response.version)
                assertTrue(response.pairingKnown)
                assertEquals(
                    "0123456789abcdeffedcba9876543210".decodeHex().toList(),
                    response.serverNonce.toList(),
                )
                val transcriptFrames = response.transcriptFrames()
                assertEquals(hello.toList(), transcriptFrames[0].toList())
                assertEquals(helloAck.toList(), transcriptFrames[1].toList())
            }
        }
    }

    @Test
    fun sendsHelloOverPreconnectedRfcommWithoutDatagramRetransmission() = runBlocking {
        val pairingId = "00112233445566778899aabbccddeeff".decodeHex()
        val clientNonce = "ffeeddccbbaa99887766554433221100".decodeHex()
        val hello = vector("hello-new-pairing-udp").getString("messageHex").decodeHex()
        val helloAck = vector("hello-ack-known-pairing").getString("messageHex").decodeHex()
        val clientToServerInput = PipedInputStream(4096)
        val clientToServerOutput = PipedOutputStream(clientToServerInput)
        val serverToClientInput = PipedInputStream(4096)
        val serverToClientOutput = PipedOutputStream(serverToClientInput)
        val client = RfcommStreamChannel(serverToClientInput, clientToServerOutput)
        val server = RfcommStreamChannel(clientToServerInput, serverToClientOutput)
        val serverJob = async(Dispatchers.IO) {
            val request = server.receive()
            assertEquals(hello.toList(), RrrFrameCodec.encodeUdp(request).toList())
            server.send(RrrFrameCodec.decodeUdp(helloAck))
        }

        try {
            val response = RrrHelloClient(client, FixedSecureRandom(clientNonce))
                .begin(pairingId)
            serverJob.await()

            assertEquals(0x11223344L, response.sessionId)
            val transcriptFrames = response.transcriptFrames()
            assertEquals(hello.toList(), transcriptFrames[0].toList())
            assertEquals(helloAck.toList(), transcriptFrames[1].toList())
        } finally {
            client.close()
            server.close()
        }
    }

    @Test
    fun rejectsMalformedHelloAck() = runBlocking {
        val pairingId = ByteArray(16) { 1 }
        DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { server ->
            UdpDatagramChannel(receiveTimeoutMillis = 2000).use { channel ->
                val client = RrrHelloClient(channel, FixedSecureRandom(ByteArray(16)))
                val requestJob = async(Dispatchers.IO) {
                    val buffer = ByteArray(RrrFrameCodec.MAX_MESSAGE_SIZE)
                    val request = DatagramPacket(buffer, buffer.size)
                    server.soTimeout = 2000
                    server.receive(request)
                    val malformed = RrrFrame(
                        RrrMessageType.HELLO_ACK,
                        sessionId = 0,
                        sequence = 0u,
                        payload = ByteArray(18),
                    )
                    val data = RrrFrameCodec.encodeUdp(malformed)
                    server.send(DatagramPacket(data, data.size, request.address, request.port))
                }

                var rejected = false
                try {
                    client.begin(
                        Target("loopback", "127.0.0.1"),
                        pairingId,
                        port = server.localPort,
                    )
                } catch (exception: RrrProtocolException) {
                    rejected = true
                }
                requestJob.await()
                assertTrue(rejected)
            }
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

    private class FixedSecureRandom(private val nextValue: ByteArray) : SecureRandom() {
        override fun nextBytes(bytes: ByteArray) {
            require(bytes.size == nextValue.size)
            nextValue.copyInto(bytes)
        }
    }
}
