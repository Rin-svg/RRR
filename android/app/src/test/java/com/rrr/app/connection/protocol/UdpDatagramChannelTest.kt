package com.rrr.app.connection.protocol

import com.rrr.app.connection.Target
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

class UdpDatagramChannelTest {
    @Test
    fun sendsAndReceivesRrrDatagrams() = runBlocking {
        val loopback = InetAddress.getByName("127.0.0.1")
        DatagramSocket(0, loopback).use { server ->
            UdpDatagramChannel(receiveTimeoutMillis = 2000).use { channel ->
                channel.connect(
                    Target("loopback", "127.0.0.1"),
                    server.localPort,
                )

                val sent = RrrFrame(
                    type = RrrMessageType.HELLO,
                    sessionId = 0,
                    sequence = 0u,
                    payload = byteArrayOf(1, 1),
                )
                channel.send(sent)

                val receiveBuffer = ByteArray(RrrFrameCodec.MAX_MESSAGE_SIZE)
                val request = DatagramPacket(receiveBuffer, receiveBuffer.size)
                server.soTimeout = 2000
                server.receive(request)
                assertEquals(
                    sent,
                    RrrFrameCodec.decodeUdp(request.data.copyOf(request.length)),
                )

                val response = RrrFrame(
                    type = RrrMessageType.HELLO_ACK,
                    sessionId = 7,
                    sequence = 0u,
                    payload = byteArrayOf(1, 0),
                )
                val responseBytes = RrrFrameCodec.encodeUdp(response)
                server.send(
                    DatagramPacket(
                        responseBytes,
                        responseBytes.size,
                        request.address,
                        request.port,
                    ),
                )
                assertEquals(response, channel.receive())
            }
        }
    }
}
