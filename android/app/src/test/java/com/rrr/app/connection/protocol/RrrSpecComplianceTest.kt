package com.rrr.app.connection.protocol

import com.rrr.app.compatibility.Mode
import com.rrr.app.connection.ConnectionState
import com.rrr.app.connection.Device
import com.rrr.app.connection.GamepadState
import com.rrr.app.connection.KeyboardState
import com.rrr.app.connection.MouseState
import com.rrr.app.connection.RrrErrorCode
import com.rrr.app.connection.Target
import com.rrr.app.connection.UnicodeTextState
import com.rrr.app.ui.screens.rrrErrorMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class RrrSpecComplianceTest {
    @Test
    fun hasNewPress_detectsDiscretePressesOnly() {
        val neutralPad = GamepadState(0, 0, 0, 0, 0, 0, 0, 0)
        val pressedPad = neutralPad.copy(buttons = 1)
        val movedPad = pressedPad.copy(leftX = 1000)
        val dpadPad = neutralPad.copy(dpad = 1)
        val releasedPad = neutralPad

        assertTrue(hasNewPress(neutralPad, pressedPad))
        assertFalse(hasNewPress(pressedPad, movedPad))
        assertFalse(hasNewPress(pressedPad, releasedPad))
        assertTrue(hasNewPress(neutralPad, dpadPad))

        val neutralMouse = MouseState(0, 0, 0, 0, 0)
        val clickMouse = MouseState(1, 0, 0, 0, 0)
        assertTrue(hasNewPress(neutralMouse, clickMouse))
        assertFalse(hasNewPress(clickMouse, neutralMouse))

        val neutralKb = KeyboardState(0, emptyList())
        val keyKb = KeyboardState(0, listOf(0x04))
        assertTrue(hasNewPress(neutralKb, keyKb))
        assertFalse(hasNewPress(keyKb, neutralKb))
    }

    @Test
    fun udpUnicode_isSealedOnceAndSentThreeIdenticalTimes() = runBlocking {
        val prk = ByteArray(32) { (it + 3).toByte() }
        val sessionId = 42L
        val phoneCipher = RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PHONE)
        val pcCipher = RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PC)
        val channel = RecordingChannel(supportsDatagramRetransmission = true)
        val transport = RrrSessionTransport(
            device = Device.DESKTOP,
            sessionFactory = { _, _ -> EstablishedRrrSession(channel, phoneCipher) },
            policy = RrrSessionPolicy(
                openRetryDelaysMillis = emptyList(),
                unicodeResendDelaysMillis = listOf(0L, 5L, 15L),
            ),
        )
        try {
            channel.queueReady(pcCipher)
            transport.connect(Target("PC", "127.0.0.1"))
            channel.sent.clear()

            transport.send(UnicodeTextState("é"))
            awaitCondition { channel.sent.count { it.type == RrrMessageType.STATE } >= 3 }

            val stateFrames = channel.sent.filter { it.type == RrrMessageType.STATE }
            assertEquals(3, stateFrames.size)
            val wire0 = RrrFrameCodec.encodeUdp(stateFrames[0])
            val wire1 = RrrFrameCodec.encodeUdp(stateFrames[1])
            val wire2 = RrrFrameCodec.encodeUdp(stateFrames[2])
            assertTrue(wire0.contentEquals(wire1))
            assertTrue(wire1.contentEquals(wire2))
        } finally {
            pcCipher.close()
            transport.close()
        }
    }

    @Test
    fun udpPress_triggersExtraResends_andUiFreezeSendsNeutral() = runBlocking {
        val clock = AtomicLong(1_000L)
        val prk = ByteArray(32) { (it + 7).toByte() }
        val sessionId = 7L
        val phoneCipher = RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PHONE)
        val pcCipher = RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PC)
        val channel = RecordingChannel(supportsDatagramRetransmission = true)
        val transport = RrrSessionTransport(
            device = Device.XBOX,
            sessionFactory = { _, _ -> EstablishedRrrSession(channel, phoneCipher) },
            policy = RrrSessionPolicy(
                openRetryDelaysMillis = emptyList(),
                stateIntervalMillis = 50L,
                udpPressResendDelaysMillis = listOf(10L, 20L),
                uiHeartbeatTimeoutMillis = 120L,
            ),
            clockMillis = { clock.get() },
        )
        try {
            channel.queueReady(pcCipher)
            transport.connect(Target("PC", "127.0.0.1"))
            channel.sent.clear()

            transport.reportUiHeartbeat()
            transport.send(GamepadState(1, 0, 0, 0, 0, 0, 0, 0))
            delay(20L)
            clock.addAndGet(15L)
            delay(20L)
            clock.addAndGet(20L)
            awaitCondition { channel.sent.count { it.type == RrrMessageType.STATE } >= 3 }

            // Simuler une UI figée > 120 ms -> neutre envoyé immédiatement.
            clock.addAndGet(150L)
            delay(40L)
            val decoded = channel.sent
                .filter { it.type == RrrMessageType.STATE }
                .mapNotNull { pcCipher.openIfFresh(it) }
                .map { RrrStateCodec.decode(Device.XBOX, it) as GamepadState }
            assertTrue(decoded.any { it.buttons == 1 })
            assertEquals(0, decoded.last().buttons)
        } finally {
            pcCipher.close()
            transport.close()
        }
    }

    @Test
    fun error0x0008_duringOpen_mapsToPcBusyWithClearFrenchMessage() = runBlocking {
        val prk = ByteArray(32) { (it + 9).toByte() }
        val sessionId = 99L
        val phoneCipher = RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PHONE)
        val pcCipher = RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PC)
        val channel = RecordingChannel(supportsDatagramRetransmission = true)
        val transport = RrrSessionTransport(
            device = Device.XBOX,
            sessionFactory = { _, _ -> EstablishedRrrSession(channel, phoneCipher) },
            policy = RrrSessionPolicy(openRetryDelaysMillis = emptyList()),
        )
        try {
            channel.inbound.add(pcCipher.seal(RrrMessageType.ERROR, byteArrayOf(0x00, 0x08)))
            runCatching { transport.connect(Target("PC", "127.0.0.1")) }
            val err = transport.state.value as ConnectionState.Error
            assertEquals(RrrErrorCode.PC_BUSY, err.error.code)
            assertFalse(err.error.retryable)
            assertEquals("PC déjà utilisé par un autre téléphone.", rrrErrorMessage(err.error.code, Mode.WIFI))
        } finally {
            pcCipher.close()
            transport.close()
        }
    }

    private suspend fun awaitCondition(condition: () -> Boolean) {
        repeat(150) {
            if (condition()) return
            delay(10L)
        }
        assertTrue("Condition non atteinte", condition())
    }

    private class RecordingChannel(
        override val supportsDatagramRetransmission: Boolean,
    ) : RrrFrameChannel {
        val sent = CopyOnWriteArrayList<RrrFrame>()
        val inbound = LinkedBlockingQueue<RrrFrame>()

        fun queueReady(pcCipher: RrrSessionCipher) {
            inbound.add(pcCipher.seal(RrrMessageType.READY, ByteArray(0)))
        }

        override suspend fun send(frame: RrrFrame) {
            sent.add(frame)
        }

        override suspend fun receive(timeoutMillis: Int?): RrrFrame = withContext(Dispatchers.IO) {
            val pollTimeout = if (timeoutMillis != null && timeoutMillis > 0) timeoutMillis.toLong() else 250L
            inbound.poll(pollTimeout, TimeUnit.MILLISECONDS)
                ?: throw SocketTimeoutException()
        }

        override fun close() = Unit
    }
}
