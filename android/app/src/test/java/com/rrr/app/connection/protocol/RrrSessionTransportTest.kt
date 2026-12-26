package com.rrr.app.connection.protocol

import com.rrr.app.connection.ConnectionState
import com.rrr.app.connection.Device
import com.rrr.app.connection.GamepadState
import com.rrr.app.connection.InputState
import com.rrr.app.connection.KeyboardState
import com.rrr.app.connection.MouseState
import com.rrr.app.connection.RrrErrorCode
import com.rrr.app.connection.Target
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger

class RrrSessionTransportTest {
    @Test
    fun ignoresExactDuplicatePairConfirmationBeforeAndDuringSession() = runBlocking {
        val sessionId = 0x110L
        val prk = ByteArray(32) { (it + 3).toByte() }
        val duplicateConfirmation = RrrFrame(
            RrrMessageType.PAIR,
            sessionId,
            1uL,
            byteArrayOf(0x05) + ByteArray(32) { it.toByte() },
        )
        val replayBytes = RrrFrameCodec.encodeUdp(duplicateConfirmation)
        val channel = PairReplayChannel(
            RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PC),
            duplicateConfirmation,
        )
        val transport = RrrSessionTransport(
            device = Device.KEYBOARD,
            sessionFactory = SecureRrrSessionFactory { _, _ ->
                EstablishedRrrSession(
                    channel,
                    RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PHONE),
                    ignoredHandshakeFrames = listOf(replayBytes),
                )
            },
            policy = RrrSessionPolicy(
                openRetryDelaysMillis = emptyList(),
                openFinalTimeoutMillis = 100,
                stateIntervalMillis = 10,
                pingIntervalMillis = 1000,
                peerTimeoutMillis = 3500,
                reconnectDelaysMillis = listOf(20),
                releaseTimeoutMillis = 100,
            ),
        )

        try {
            transport.connect(Target("loopback", "127.0.0.1"))
            assertEquals(ConnectionState.Connected, transport.state.value)
            channel.replayConfirmation()
            // Sur RFCOMM l'état périodique ne tourne plus au repos : une entrée réelle prouve
            // que la session rejoue bien des trames STATE après la répétition de confirmation.
            transport.send(KeyboardState(0, listOf(0x04)))
            channel.awaitStateAfterReplay()
            assertEquals(ConnectionState.Connected, transport.state.value)
            transport.disconnect()
        } finally {
            transport.close()
        }
    }

    @Test
    fun requestsAndAcceptsOnlySixDigitPairingCodes() = runBlocking {
        val prk = ByteArray(32) { (it + 1).toByte() }
        val sessionId = 0x111L
        val channel = PairingPromptChannel(
            RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PC),
        )
        val submittedCode = CompletableDeferred<String>()
        val transport = RrrSessionTransport(
            device = Device.KEYBOARD,
            sessionFactory = SecureRrrSessionFactory { _, requestPairingCode ->
                val code = requestPairingCode()
                try {
                    submittedCode.complete(code.concatToString())
                } finally {
                    code.fill('\u0000')
                }
                EstablishedRrrSession(
                    channel,
                    RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PHONE),
                )
            },
            policy = RrrSessionPolicy(
                openRetryDelaysMillis = emptyList(),
                openFinalTimeoutMillis = 100,
                stateIntervalMillis = 1000,
                pingIntervalMillis = 1000,
                peerTimeoutMillis = 3500,
                reconnectDelaysMillis = listOf(20),
                releaseTimeoutMillis = 100,
            ),
        )
        val connection = async {
            transport.connect(Target("loopback", "127.0.0.1"))
        }

        try {
            withTimeout(1000) {
                transport.state.first { it == ConnectionState.Pairing }
            }
            assertFalse(transport.submitPairingCode("12345"))
            assertFalse(transport.submitPairingCode("12a456"))
            assertTrue(transport.submitPairingCode("123456"))
            connection.await()

            assertEquals("123456", submittedCode.await())
            assertEquals(ConnectionState.Connected, transport.state.value)
            transport.disconnect()
        } finally {
            transport.close()
            connection.cancelAndJoin()
        }
    }

    @Test
    fun doesNotQueueRepeatedIdenticalInputStates() = runBlocking {
        val prk = ByteArray(32) { (it + 5).toByte() }
        val sessionId = 0x112L
        val channel = PairingPromptChannel(
            RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PC),
        )
        val transport = RrrSessionTransport(
            device = Device.KEYBOARD,
            sessionFactory = SecureRrrSessionFactory { _, _ ->
                EstablishedRrrSession(
                    channel,
                    RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PHONE),
                )
            },
            policy = RrrSessionPolicy(
                openRetryDelaysMillis = emptyList(),
                openFinalTimeoutMillis = 100,
                stateIntervalMillis = 1000,
                pingIntervalMillis = 2000,
                peerTimeoutMillis = 5000,
                reconnectDelaysMillis = listOf(20),
                releaseTimeoutMillis = 100,
            ),
        )

        try {
            transport.connect(Target("loopback", "127.0.0.1"))
            val input = KeyboardState(0, listOf(0x04))
            transport.send(input)
            transport.send(input)
            withTimeout(500) { channel.firstState.await() }
            delay(100)
            assertEquals(1, channel.stateFrameCount.get())
        } finally {
            transport.disconnect()
            transport.close()
        }
    }

    @Test
    fun lateAuthenticatedPongStillRefreshesPeerLiveness() = runBlocking {
        val prk = ByteArray(32) { (it + 9).toByte() }
        val sessionId = 0x113L
        val channel = StalePongChannel(
            cipher = RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PC),
            lateResponseDelayMillis = 110,
        )
        val transport = RrrSessionTransport(
            device = Device.KEYBOARD,
            sessionFactory = SecureRrrSessionFactory { _, _ ->
                EstablishedRrrSession(
                    channel,
                    RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PHONE),
                )
            },
            policy = RrrSessionPolicy(
                openRetryDelaysMillis = emptyList(),
                openFinalTimeoutMillis = 100,
                stateIntervalMillis = 50,
                pingIntervalMillis = 100,
                peerTimeoutMillis = 300,
                reconnectDelaysMillis = listOf(1000),
                releaseTimeoutMillis = 50,
                // Au repos sur RFCOMM, le PING de keepalive part après cette durée sans trame :
                // le test doit en voir bien avant le timeout de 300 ms.
                rfcommIdleKeepaliveMillis = 50,
            ),
        )

        try {
            transport.connect(Target("loopback", "127.0.0.1"))
            withTimeout(1000) { channel.latePongSent.await() }
            delay(150)
            assertEquals(ConnectionState.Connected, transport.state.value)
        } finally {
            transport.disconnect()
            transport.close()
        }
    }

    @Test
    fun retriesIdenticalOpenAndSurvivesDroppedStateDatagram() = runBlocking {
        val loopback = InetAddress.getByName("127.0.0.1")
        val prk = ByteArray(32) { it.toByte() }
        val sessionId = 0x11223344L
        val stateDelivered = CompletableDeferred<Unit>()

        DatagramSocket(0, loopback).use { server ->
            server.soTimeout = 2000
            val serverJob = async(Dispatchers.IO) {
                val firstOpen = receivePacket(server)
                val retryOpen = receivePacket(server)
                assertEquals(firstOpen.data.toList(), retryOpen.data.toList())

                val pcCipher = RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PC)
                pcCipher.use { cipher ->
                    val openFrame = RrrFrameCodec.decodeUdp(retryOpen.data)
                    assertEquals(listOf(0x01.toByte()), cipher.open(openFrame).toList())

                    val ready = RrrFrameCodec.encodeUdp(
                        cipher.seal(RrrMessageType.READY, byteArrayOf()),
                    )
                    sendPacket(server, retryOpen, ready)
                    sendPacket(server, retryOpen, ready)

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
                                val plaintext = cipher.openIfFresh(frame) ?: continue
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
                                val token = cipher.openIfFresh(frame) ?: continue
                                val pong = RrrFrameCodec.encodeUdp(
                                    cipher.seal(RrrMessageType.PONG, token),
                                )
                                sendPacket(server, packet, pong)
                                sendPacket(server, packet, pong)
                            }
                            RrrMessageType.CLOSE -> {
                                assertEquals(listOf(0.toByte()), cipher.open(frame).toList())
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
                sessionFactory = SecureRrrSessionFactory { target, _ ->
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
    fun sendsShortPressAndReleaseAsSeparateStates() = runBlocking {
        val loopback = InetAddress.getByName("127.0.0.1")
        val prk = ByteArray(32) { (it + 7).toByte() }
        val sessionId = 0x11223345L
        val pressed = CompletableDeferred<Unit>()
        val released = CompletableDeferred<Unit>()

        DatagramSocket(0, loopback).use { server ->
            server.soTimeout = 2000
            val serverJob = async(Dispatchers.IO) {
                val openPacket = receivePacket(server)
                val open = RrrFrameCodec.decodeUdp(openPacket.data)
                val cipher = RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PC)
                cipher.use {
                    assertEquals(listOf(0x01.toByte()), it.open(open).toList())
                    sendPacket(
                        server,
                        openPacket,
                        RrrFrameCodec.encodeUdp(it.seal(RrrMessageType.READY, byteArrayOf())),
                    )

                    var sawPress = false
                    while (true) {
                        val packet = receivePacket(server)
                        val frame = RrrFrameCodec.decodeUdp(packet.data)
                        val plaintext = it.openIfFresh(frame) ?: continue
                        when (frame.type) {
                            RrrMessageType.STATE -> {
                                val state = RrrStateCodec.decode(Device.KEYBOARD, plaintext) as KeyboardState
                                if (state.usages.contains(0x04)) {
                                    sawPress = true
                                    pressed.complete(Unit)
                                } else if (sawPress && state.usages.isEmpty()) {
                                    released.complete(Unit)
                                }
                            }
                            RrrMessageType.PING -> sendPacket(
                                server,
                                packet,
                                RrrFrameCodec.encodeUdp(it.seal(RrrMessageType.PONG, plaintext)),
                            )
                            RrrMessageType.CLOSE -> {
                                assertTrue(sawPress)
                                assertTrue(released.isCompleted)
                                break
                            }
                            else -> throw AssertionError("Unexpected client message ${frame.type}")
                        }
                    }
                }
            }

            val transport = RrrSessionTransport(
                device = Device.KEYBOARD,
                sessionFactory = SecureRrrSessionFactory { target, _ ->
                    val channel = UdpDatagramChannel(receiveTimeoutMillis = 2000)
                    channel.connect(target, server.localPort)
                    EstablishedRrrSession(
                        channel,
                        RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PHONE),
                    )
                },
                policy = RrrSessionPolicy(
                    openRetryDelaysMillis = emptyList(),
                    openFinalTimeoutMillis = 100,
                    stateIntervalMillis = 1000,
                    pingIntervalMillis = 2000,
                    peerTimeoutMillis = 5000,
                    reconnectDelaysMillis = listOf(20),
                    releaseTimeoutMillis = 100,
                ),
            )
            try {
                transport.connect(Target("loopback", "127.0.0.1"))
                transport.send(KeyboardState(0, listOf(0x04)))
                transport.send(KeyboardState(0, emptyList()))
                withTimeout(1000) {
                    pressed.await()
                    released.await()
                }
                transport.disconnect()
                serverJob.await()
            } finally {
                transport.close()
            }
        }
    }

    @Test
    fun reconnectsWithFreshSessionAfterWrongPongAndHeartbeatTimeout() = runBlocking {
        val loopback = InetAddress.getByName("127.0.0.1")
        val firstSessionReady = CompletableDeferred<Unit>()
        val establishmentCount = AtomicInteger()

        DatagramSocket(0, loopback).use { server ->
            server.soTimeout = 2000
            val serverJob = async(Dispatchers.IO) {
                val sessionIds = mutableSetOf<Long>()
                repeat(2) { index ->
                    val openPacket = receivePacket(server)
                    val open = RrrFrameCodec.decodeUdp(openPacket.data)
                    assertTrue(sessionIds.add(open.sessionId))
                    val prk = ByteArray(32) { (index + 1).toByte() }
                    val pcCipher = RrrSessionCipher.fromPrk(prk, open.sessionId, SessionRole.PC)
                    pcCipher.use { cipher ->
                        assertEquals(listOf(0x01.toByte()), cipher.open(open).toList())
                        sendPacket(
                            server,
                            openPacket,
                            RrrFrameCodec.encodeUdp(
                                cipher.seal(RrrMessageType.READY, byteArrayOf()),
                            ),
                        )
                        if (index == 0) firstSessionReady.complete(Unit)

                        var sessionClosed = false
                        while (!sessionClosed) {
                            val packet = receivePacket(server)
                            val frame = RrrFrameCodec.decodeUdp(packet.data)
                            val plaintext = cipher.openIfFresh(frame) ?: continue
                            when (frame.type) {
                                RrrMessageType.PING -> {
                                    val token = if (index == 0) {
                                        plaintext.copyOf().apply {
                                            this[0] = (this[0].toInt() xor 1).toByte()
                                        }
                                    } else {
                                        plaintext
                                    }
                                    sendPacket(
                                        server,
                                        packet,
                                        RrrFrameCodec.encodeUdp(
                                            cipher.seal(RrrMessageType.PONG, token),
                                        ),
                                    )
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
                sessionFactory = SecureRrrSessionFactory { target, _ ->
                    val attempt = establishmentCount.incrementAndGet()
                    val prk = ByteArray(32) { attempt.toByte() }
                    val sessionId = 0x100L + attempt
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
                withTimeout(1000) { firstSessionReady.await() }
                withTimeout(2000) {
                    transport.state.first {
                        it == ConnectionState.Connected && establishmentCount.get() == 2
                    }
                }
                assertEquals(2, establishmentCount.get())
                transport.disconnect()
                serverJob.await()
            } finally {
                transport.close()
            }
        }
    }

    @Test
    fun reportsErrorAfterReconnectAttemptsAreExhausted() = runBlocking {
        val loopback = InetAddress.getByName("127.0.0.1")
        val establishmentCount = AtomicInteger()

        DatagramSocket(0, loopback).use { server ->
            server.soTimeout = 2000
            val serverJob = async(Dispatchers.IO) {
                val openPacket = receivePacket(server)
                val open = RrrFrameCodec.decodeUdp(openPacket.data)
                val cipher = RrrSessionCipher.fromPrk(
                    ByteArray(32) { 1 },
                    open.sessionId,
                    SessionRole.PC,
                )
                cipher.use {
                    it.open(open)
                    sendPacket(
                        server,
                        openPacket,
                        RrrFrameCodec.encodeUdp(it.seal(RrrMessageType.READY, byteArrayOf())),
                    )
                    while (true) {
                        val packet = receivePacket(server)
                        val frame = RrrFrameCodec.decodeUdp(packet.data)
                        val plaintext = it.openIfFresh(frame) ?: continue
                        if (frame.type == RrrMessageType.CLOSE) {
                            assertEquals(listOf(3.toByte()), plaintext.toList())
                            return@async
                        }
                    }
                }
            }

            val transport = RrrSessionTransport(
                device = Device.KEYBOARD,
                sessionFactory = SecureRrrSessionFactory { target, _ ->
                    if (establishmentCount.incrementAndGet() > 1) {
                        throw IOException("Test companion is unavailable")
                    }
                    val channel = UdpDatagramChannel(receiveTimeoutMillis = 2000)
                    channel.connect(target, server.localPort)
                    EstablishedRrrSession(
                        channel,
                        RrrSessionCipher.fromPrk(
                            ByteArray(32) { 1 },
                            0x303L,
                            SessionRole.PHONE,
                        ),
                    )
                },
                policy = RrrSessionPolicy(
                    openRetryDelaysMillis = emptyList(),
                    openFinalTimeoutMillis = 100,
                    stateIntervalMillis = 10,
                    pingIntervalMillis = 20,
                    peerTimeoutMillis = 100,
                    reconnectDelaysMillis = listOf(10, 10),
                    releaseTimeoutMillis = 100,
                ),
            )
            try {
                transport.connect(Target("loopback", "127.0.0.1"))
                val failed = withTimeout(1500) {
                    transport.state.first { it is ConnectionState.Error }
                } as ConnectionState.Error
                assertEquals(RrrErrorCode.COMPANION_UNREACHABLE, failed.error.code)
                assertTrue(failed.error.retryable)
                assertEquals(3, establishmentCount.get())
                serverJob.await()
            } finally {
                transport.disconnect()
                transport.close()
            }
        }
    }

    @Test
    fun disconnectCancelsAnInProgressReconnectBackoff() = runBlocking {
        val loopback = InetAddress.getByName("127.0.0.1")
        val establishmentCount = AtomicInteger()

        DatagramSocket(0, loopback).use { server ->
            server.soTimeout = 2000
            val serverJob = async(Dispatchers.IO) {
                val openPacket = receivePacket(server)
                val open = RrrFrameCodec.decodeUdp(openPacket.data)
                val cipher = RrrSessionCipher.fromPrk(
                    ByteArray(32) { 1 },
                    open.sessionId,
                    SessionRole.PC,
                )
                cipher.use {
                    it.open(open)
                    sendPacket(
                        server,
                        openPacket,
                        RrrFrameCodec.encodeUdp(it.seal(RrrMessageType.READY, byteArrayOf())),
                    )
                    while (true) {
                        val packet = receivePacket(server)
                        val frame = RrrFrameCodec.decodeUdp(packet.data)
                        val plaintext = it.openIfFresh(frame) ?: continue
                        if (frame.type == RrrMessageType.CLOSE) {
                            assertEquals(listOf(3.toByte()), plaintext.toList())
                            return@async
                        }
                    }
                }
            }

            val transport = RrrSessionTransport(
                device = Device.KEYBOARD,
                sessionFactory = SecureRrrSessionFactory { target, _ ->
                    check(establishmentCount.incrementAndGet() == 1) {
                        "Manual disconnect must cancel the retry"
                    }
                    val channel = UdpDatagramChannel(receiveTimeoutMillis = 2000)
                    channel.connect(target, server.localPort)
                    EstablishedRrrSession(
                        channel,
                        RrrSessionCipher.fromPrk(
                            ByteArray(32) { 1 },
                            0x404L,
                            SessionRole.PHONE,
                        ),
                    )
                },
                policy = RrrSessionPolicy(
                    openRetryDelaysMillis = emptyList(),
                    openFinalTimeoutMillis = 100,
                    stateIntervalMillis = 10,
                    pingIntervalMillis = 20,
                    peerTimeoutMillis = 100,
                    reconnectDelaysMillis = listOf(1000),
                    releaseTimeoutMillis = 100,
                ),
            )
            try {
                transport.connect(Target("loopback", "127.0.0.1"))
                withTimeout(1000) {
                    transport.state.first { it == ConnectionState.Reconnecting }
                }
                transport.disconnect()
                assertEquals(ConnectionState.Disconnected, transport.state.value)
                assertEquals(1, establishmentCount.get())
                serverJob.await()
            } finally {
                transport.close()
            }
        }
    }

    @Test
    fun runsAndReleasesKeyboardMouseAndGamepadOverRfcommLoopback() = runBlocking {
        val cases = listOf(
            InputCase(
                Device.KEYBOARD,
                KeyboardState(2, listOf(0x04, 0x05)),
                KeyboardState(0, emptyList()),
            ),
            InputCase(
                Device.MOUSE,
                MouseState(1, 120, -90, 2, -3),
                MouseState(0, 120, -90, 2, -3),
            ),
            InputCase(
                Device.XBOX,
                GamepadState(1, 0, 100, -200, 300, -400, 50, 60),
                GamepadState(0, 0, 0, 0, 0, 0, 0, 0),
            ),
        )

        cases.forEachIndexed { index, inputCase ->
            runRfcommSession(inputCase, 0x500L + index)
        }
    }

    private suspend fun runRfcommSession(
        inputCase: InputCase,
        sessionId: Long,
    ) = kotlinx.coroutines.coroutineScope {
        val phoneToPcInput = PipedInputStream(4096)
        val phoneToPcOutput = PipedOutputStream(phoneToPcInput)
        val pcToPhoneInput = PipedInputStream(4096)
        val pcToPhoneOutput = PipedOutputStream(pcToPhoneInput)
        val phoneChannel = RfcommStreamChannel(pcToPhoneInput, phoneToPcOutput)
        val pcChannel = RfcommStreamChannel(phoneToPcInput, pcToPhoneOutput)
        val prk = ByteArray(32) { (sessionId + it).toByte() }
        val phoneCipher = RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PHONE)
        val pcCipher = RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PC)
        val pressedStateSeen = CompletableDeferred<Unit>()
        val serverJob = async(Dispatchers.IO) {
            pcCipher.use { cipher ->
                val open = pcChannel.receive()
                assertEquals(RrrMessageType.OPEN, open.type)
                assertEquals(
                    listOf(deviceWireValue(inputCase.device).toByte()),
                    cipher.open(open).toList(),
                )
                pcChannel.send(cipher.seal(RrrMessageType.READY, byteArrayOf()))

                var pressedSeen = false
                var releasedSeen = false
                while (true) {
                    val frame = pcChannel.receive()
                    val plaintext = cipher.openIfFresh(frame) ?: continue
                    when (frame.type) {
                        RrrMessageType.STATE -> {
                            val state = RrrStateCodec.decode(inputCase.device, plaintext)
                            if (state == inputCase.pressed) {
                                pressedSeen = true
                                pressedStateSeen.complete(Unit)
                            }
                            if (pressedSeen && state == inputCase.released) {
                                releasedSeen = true
                            }
                        }
                        RrrMessageType.PING -> {
                            pcChannel.send(cipher.seal(RrrMessageType.PONG, plaintext))
                        }
                        RrrMessageType.CLOSE -> {
                            assertEquals(listOf(0.toByte()), plaintext.toList())
                            assertTrue(pressedSeen)
                            assertTrue(releasedSeen)
                            break
                        }
                        else -> throw AssertionError("Unexpected RFCOMM message ${frame.type}")
                    }
                }
            }
        }
        val transport = RrrSessionTransport(
            device = inputCase.device,
            sessionFactory = SecureRrrSessionFactory { _, _ ->
                assertFalse(phoneChannel.supportsDatagramRetransmission)
                EstablishedRrrSession(phoneChannel, phoneCipher)
            },
            policy = RrrSessionPolicy(
                openRetryDelaysMillis = listOf(10),
                openFinalTimeoutMillis = 100,
                stateIntervalMillis = 10,
                pingIntervalMillis = 30,
                peerTimeoutMillis = 300,
                reconnectDelaysMillis = listOf(20),
                releaseTimeoutMillis = 100,
            ),
        )

        try {
            withTimeout(1000) {
                transport.connect(Target("loopback RFCOMM", ""))
            }
            transport.send(inputCase.pressed)
            withTimeout(1000) { pressedStateSeen.await() }
            withTimeout(1000) { transport.disconnect() }
            withTimeout(1000) { serverJob.await() }
        } finally {
            transport.close()
            pcChannel.close()
            serverJob.cancelAndJoin()
        }
    }

    private class PairingPromptChannel(
        private val cipher: RrrSessionCipher,
    ) : RrrFrameChannel {
        private val incoming = Channel<RrrFrame>(Channel.UNLIMITED)
        val firstState = CompletableDeferred<Unit>()
        val stateFrameCount = AtomicInteger()

        override val supportsDatagramRetransmission: Boolean = false

        override suspend fun send(frame: RrrFrame) {
            when (frame.type) {
                RrrMessageType.OPEN -> {
                    cipher.open(frame)
                    incoming.send(cipher.seal(RrrMessageType.READY, byteArrayOf()))
                }
                else -> {
                    cipher.openIfFresh(frame)
                    if (frame.type == RrrMessageType.STATE) {
                        stateFrameCount.incrementAndGet()
                        firstState.complete(Unit)
                    }
                }
            }
        }

        override suspend fun receive(timeoutMillis: Int?): RrrFrame =
            if (timeoutMillis == null) {
                incoming.receive()
            } else {
                withTimeout(timeoutMillis.toLong()) { incoming.receive() }
            }

        override fun close() {
            incoming.close()
            cipher.close()
        }
    }

    private class StalePongChannel(
        private val cipher: RrrSessionCipher,
        private val lateResponseDelayMillis: Long,
    ) : RrrFrameChannel {
        private val incoming = Channel<RrrFrame>(Channel.UNLIMITED)
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val latePongSent = CompletableDeferred<Unit>()
        private var firstPingToken: ByteArray? = null
        private var pingCount = 0

        override val supportsDatagramRetransmission: Boolean = false

        override suspend fun send(frame: RrrFrame) {
            when (frame.type) {
                RrrMessageType.OPEN -> {
                    cipher.open(frame)
                    incoming.send(cipher.seal(RrrMessageType.READY, byteArrayOf()))
                }
                RrrMessageType.PING -> {
                    val token = cipher.openIfFresh(frame) ?: return
                    when (++pingCount) {
                        1 -> firstPingToken = token
                        2 -> incoming.send(cipher.seal(RrrMessageType.PONG, token))
                        3 -> scope.launch {
                            delay(lateResponseDelayMillis)
                            incoming.send(
                                cipher.seal(
                                    RrrMessageType.PONG,
                                    checkNotNull(firstPingToken),
                                ),
                            )
                            latePongSent.complete(Unit)
                        }
                    }
                }
                else -> cipher.openIfFresh(frame)
            }
        }

        override suspend fun receive(timeoutMillis: Int?): RrrFrame =
            if (timeoutMillis == null) {
                incoming.receive()
            } else {
                withTimeout(timeoutMillis.toLong()) { incoming.receive() }
            }

        override fun close() {
            incoming.close()
            scope.cancel()
            cipher.close()
        }
    }

    private class PairReplayChannel(
        private val cipher: RrrSessionCipher,
        private val confirmation: RrrFrame,
    ) : RrrFrameChannel {
        private val incoming = Channel<RrrFrame>(Channel.UNLIMITED)
        private val stateAfterReplay = CompletableDeferred<Unit>()
        @Volatile
        private var replayRequested = false

        override val supportsDatagramRetransmission: Boolean = false

        override suspend fun send(frame: RrrFrame) {
            if (frame.type == RrrMessageType.OPEN) {
                cipher.open(frame)
                incoming.send(confirmation)
                incoming.send(cipher.seal(RrrMessageType.READY, byteArrayOf()))
            } else {
                cipher.openIfFresh(frame)
                if (frame.type == RrrMessageType.STATE && replayRequested) {
                    stateAfterReplay.complete(Unit)
                }
            }
        }

        override suspend fun receive(timeoutMillis: Int?): RrrFrame =
            if (timeoutMillis == null) {
                incoming.receive()
            } else {
                withTimeout(timeoutMillis.toLong()) { incoming.receive() }
            }

        suspend fun replayConfirmation() {
            replayRequested = true
            incoming.send(confirmation)
        }

        suspend fun awaitStateAfterReplay() {
            withTimeout(500) { stateAfterReplay.await() }
        }

        override fun close() {
            incoming.close()
            cipher.close()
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

    private fun deviceWireValue(device: Device): Int = when (device) {
        Device.KEYBOARD -> 0x01
        Device.MOUSE -> 0x02
        Device.DESKTOP -> 0x03
        Device.XBOX -> 0x10
        Device.PS4 -> 0x11
        Device.PS5 -> 0x12
        Device.PS3 -> throw IllegalArgumentException("PS3 is unsupported")
    }

    private data class InputCase(
        val device: Device,
        val pressed: InputState,
        val released: InputState,
    )
}
