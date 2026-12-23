package com.rrr.app.connection.protocol

import com.rrr.app.connection.ConnectionState
import com.rrr.app.connection.Device
import com.rrr.app.connection.KeyboardState
import com.rrr.app.connection.Target
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

class RrrSessionTransportTest {
    @Test
    fun retriesIdenticalOpenAndSurvivesDroppedStateDatagram() = runBlocking {
        val loopback = InetAddress.getByName("127.0.0.1")
        val prk = ByteArray(32) { it.toByte() }
        val sessionId = 0x11223344L
        val stateDelivered = kotlinx.coroutines.CompletableDeferred<Unit>()

        DatagramSocket(0, loopback).use { server ->
            server.soTimeout = 2000
            val serverJob = async(Dispatchers.IO) {
                val firstOpen = receivePacket(server)
                val retryOpen = receivePacket(server)
                assertEquals(firstOpen.data.toList(), retryOpen.data.toList())

                val pcCipher = RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PC)
                pcCipher.use {
                    val openFrame = RrrFrameCodec.decodeUdp(retryOpen.data)
                    assertEquals(
                        listOf(0x01.toByte()),
                        it.open(openFrame).toList(),
                    )

                    val ready = it.seal(RrrMessageType.READY, byteArrayOf())
                    sendPacket(server, retryOpen, RrrFrameCodec.encodeUdp(ready))
                    sendPacket(server, retryOpen, RrrFrameCodec.encodeUdp(ready))

                    var droppedFirstState = false
                    var pressedStateDelivered = false
                    var releaseStateDelivered = false
                    while (true) {
                        val packet = receivePacket(server)
                        val frame = RrrFrameCodec.decodeUdp(packet.data)
                        when (frame.type) {
                            RrrMessageType.STATE -> {
                                if (!droppedFirstState) {
                                    droppedFirstState = true
                                    continue
                                }
                                val plaintext = it.openIfFresh(frame) ?: continue
                                val state = RrrStateCodec.decode(
                                    Device.KEYBOARD,
                                    plaintext,
                                ) as KeyboardState
                                if (state.usages.contains(0x04)) {
                                    pressedStateDelivered = true
                                    stateDelivered.complete(Unit)
                                }
                                if (pressedStateDelivered && state.usages.isEmpty()) {
                                    releaseStateDelivered = true
                                }
                            }
                            RrrMessageType.PING -> {
                                val token = it.openIfFresh(frame) ?: continue
                                val pong = it.seal(RrrMessageType.PONG, token)
                                sendPacket(server, packet, RrrFrameCodec.encodeUdp(pong))
                            }
                            RrrMessageType.CLOSE -> {
                                assertEquals(listOf(0.toByte()), it.open(frame).toList())
                                assertTrue(droppedFirstState)
                                assertTrue(pressedStateDelivered)
                                assertTrue(releaseStateDelivered)
                                break
                            }
                            else -> throw AssertionError("Unexpected client message ${frame.type}")
                        }
                    }
                }
            }

            val transport = RrrSessionTransport(
                device = Device.KEYBOARD,
                sessionFactory = SecureRrrSessionFactory { target ->
                    val channel = UdpDatagramChannel(receiveTimeoutMillis = 2000)
                    channel.connect(target, server.localPort)
                    EstablishedRrrSession(
                        channel,
                        RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PHONE),
                    )
                },
                policy = RrrSessionPolicy(
                    openRetryDelaysMillis = listOf(30),
                    openFinalTimeoutMillis = 100,
                    stateIntervalMillis = 10,
                    pingIntervalMillis = 30,
                    peerTimeoutMillis = 300,
                    reconnectDelaysMillis = listOf(20),
                    releaseTimeoutMillis = 100,
                ),
            )
            try {
                transport.connect(Target("loopback", "127.0.0.1"))
                transport.send(KeyboardState(0, listOf(0x04)))
                withTimeout(1500) { stateDelivered.await() }
                transport.disconnect()
                serverJob.await()
                assertEquals(ConnectionState.Disconnected, transport.state.value)
            } finally {
                transport.close()
            }
        }
    }

    @Test
    fun reconnectsWithFreshSessionAfterPeerHeartbeatTimeout() = runBlocking {
        val loopback = InetAddress.getByName("127.0.0.1")
        val sessionReady = kotlinx.coroutines.CompletableDeferred<Int>()
        var establishmentCount = 0

        DatagramSocket(0, loopback).use { server ->
            server.soTimeout = 2000
            val serverJob = async(Dispatchers.IO) {
                val sessionIds = mutableSetOf<Long>()
                repeat(2) { index ->
                    val openPacket = receivePacket(server)
                    val open = RrrFrameCodec.decodeUdp(openPacket.data)
                    val sessionId = open.sessionId
                    assertTrue(sessionIds.add(sessionId))
                    val prk = ByteArray(32) { (index + 1).toByte() }
                    val pcCipher = RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PC)
                    pcCipher.use {
                        assertEquals(listOf(0x01.toByte()), it.open(open).toList())
                        sendPacket(
                            server,
                            openPacket,
                            RrrFrameCodec.encodeUdp(it.seal(RrrMessageType.READY, byteArrayOf())),
                        )
                        sessionReady.complete(index + 1)

                        var sessionClosed = false
                        while (!sessionClosed) {
                            val packet = receivePacket(server)
                            val frame = RrrFrameCodec.decodeUdp(packet.data)
                            val plaintext = it.openIfFresh(frame) ?: continue
                            when (frame.type) {
                                RrrMessageType.PING -> {
                                    if (index == 1) {
                                        val pong = it.seal(RrrMessageType.PONG, plaintext)
                                        sendPacket(server, packet, RrrFrameCodec.encodeUdp(pong))
                                    }
                                }
                                RrrMessageType.CLOSE -> {
                                    val expectedReason = if (index == 0) 3.toByte() else 0.toByte()
                                    assertEquals(listOf(expectedReason), plaintext.toList())
                                    sessionClosed = true
                                }
                                else -> Unit
                            }
                        }
                    }
                }
            }

            val transport = RrrSessionTransport(
                device = Device.KEYBOARD,
                sessionFactory = SecureRrrSessionFactory { target ->
                    establishmentCount++
                    val prk = ByteArray(32) { establishmentCount.toByte() }
                    val sessionId = 0x100L + establishmentCount
                    val channel = UdpDatagramChannel(receiveTimeoutMillis = 2000)
                    channel.connect(target, server.localPort)
                    EstablishedRrrSession(
                        channel,
                        RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PHONE),
                    )
                },
                policy = RrrSessionPolicy(
                    openRetryDelaysMillis = listOf(30),
                    openFinalTimeoutMillis = 100,
                    stateIntervalMillis = 10,
                    pingIntervalMillis = 30,
                    peerTimeoutMillis = 180,
                    reconnectDelaysMillis = listOf(20),
                    releaseTimeoutMillis = 100,
                ),
            )
            try {
                transport.connect(Target("loopback", "127.0.0.1"))
                assertEquals(1, withTimeout(1000) { sessionReady.await() })
                withTimeout(2000) {
                    while (transport.state.value != ConnectionState.Connected ||
                        establishmentCount < 2
                    ) {
                        kotlinx.coroutines.delay(10)
                    }
                }
                assertEquals(2, establishmentCount)
                transport.disconnect()
                serverJob.await()
            } finally {
                transport.close()
            }
        }
    }

    private fun receivePacket(socket: DatagramSocket): DatagramPacket {
        val data = ByteArray(RrrFrameCodec.MAX_MESSAGE_SIZE + 1)
        val packet = DatagramPacket(data, data.size)
        try {
            socket.receive(packet)
        } catch (exception: SocketTimeoutException) {
            throw AssertionError("Timed out waiting for an RRR datagram", exception)
        }
        return DatagramPacket(
            packet.data.copyOf(packet.length),
            packet.length,
            packet.address,
            packet.port,
        )
    }

    private fun sendPacket(
        socket: DatagramSocket,
        destination: DatagramPacket,
        data: ByteArray,
    ) {
        socket.send(
            DatagramPacket(data, data.size, destination.address, destination.port),
        )
    }
}
