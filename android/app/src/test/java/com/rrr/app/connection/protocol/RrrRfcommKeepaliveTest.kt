package com.rrr.app.connection.protocol

import com.rrr.app.connection.ConnectionState
import com.rrr.app.connection.Device
import com.rrr.app.connection.KeyboardState
import com.rrr.app.connection.Target
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

private const val KEEPALIVE_MILLIS = 400L
private const val SESSION_ID = 0x1150L
private val PRK = ByteArray(32) { (it + 11).toByte() }

/** Même horloge monotonique que le transport (System.nanoTime). */
private fun nowMillis() = System.nanoTime() / 1_000_000L

/**
 * Keepalive RFCOMM : au repos, un PING léger ne part qu'après [RrrSessionPolicy.rfcommIdleKeepaliveMillis]
 * sans aucune trame (veille Android/adaptateur), l'état périodique ne tourne plus, et dès
 * qu'une entrée retient l'état le métronome reprend — sans faux PING de trop.
 */
class RrrRfcommKeepaliveTest {

    @Test
    fun idleRfcommSessionPingsOnlyAfterTheConfiguredDelay() = runBlocking {
        val channel = KeepaliveChannel()
        val transport = transport(channel)
        val startedAt = nowMillis()

        try {
            transport.connect(Target("loopback RFCOMM", ""))
            val firstPingAt = withTimeout(2_000) { channel.firstPing.await() }

            // Jamais de PING avant la fenêtre de repos configurée.
            assertTrue(
                "premier PING après ${firstPingAt - startedAt} ms, attendu >= 400 ms",
                firstPingAt - startedAt >= KEEPALIVE_MILLIS,
            )
            // Au repos, aucun état périodique : le canal reste vraiment silencieux entre PINGs.
            assertEquals(0, channel.stateCount.get())

            transport.disconnect()
        } finally {
            transport.close()
        }
    }

    @Test
    fun rfcommReplaysHeldStatesEvery250MsAndStopsOnRelease() = runBlocking {
        val channel = KeepaliveChannel()
        val transport = transport(channel)

        try {
            transport.connect(Target("loopback RFCOMM", ""))
            // §7.2 : tant qu'une entrée est maintenue, RFCOMM renvoie le dernier état toutes les 250 ms.
            transport.send(KeyboardState(0, listOf(0x04)))
            withTimeout(1_000) { channel.firstState.await() }
            delay(600)

            val countWhileHeld = channel.stateCount.get()
            assertTrue(
                "l'état maintenu doit être renvoyé toutes les 250 ms en RFCOMM (reçu=$countWhileHeld)",
                countWhileHeld >= 2,
            )

            // Relâchement : un STATE neutre part, puis plus aucun renvoi périodique au repos.
            transport.send(KeyboardState(0, emptyList()))
            withTimeout(1_000) {
                while (channel.stateCount.get() <= countWhileHeld) delay(10)
            }
            val countAfterRelease = channel.stateCount.get()
            delay(400)
            assertEquals(countAfterRelease, channel.stateCount.get())
            assertEquals(ConnectionState.Connected, transport.state.value)

            transport.disconnect()
        } finally {
            transport.close()
        }
    }

    private fun transport(channel: KeepaliveChannel) = RrrSessionTransport(
        device = Device.KEYBOARD,
        sessionFactory = SecureRrrSessionFactory { _, _ ->
            EstablishedRrrSession(
                channel,
                RrrSessionCipher.fromPrk(PRK, SESSION_ID, SessionRole.PHONE),
            )
        },
        policy = RrrSessionPolicy(
            openRetryDelaysMillis = emptyList(),
            openFinalTimeoutMillis = 100,
            stateIntervalMillis = 25,
            pingIntervalMillis = 50,
            peerTimeoutMillis = 1_500,
            reconnectDelaysMillis = listOf(20),
            releaseTimeoutMillis = 100,
            rfcommIdleKeepaliveMillis = KEEPALIVE_MILLIS,
        ),
    )

    /** Canal RFCOMM de test : répond aux PING, compte les états, ignore tout le reste. */
    private class KeepaliveChannel : RrrFrameChannel {
        override val supportsDatagramRetransmission: Boolean = false
        private val incoming = Channel<RrrFrame>(Channel.UNLIMITED)
        private var pcCipher: RrrSessionCipher? = null
        val pingCount = AtomicInteger()
        val stateCount = AtomicInteger()
        val firstPing = CompletableDeferred<Long>()
        val firstState = CompletableDeferred<Unit>()

        override suspend fun send(frame: RrrFrame) {
            when (frame.type) {
                RrrMessageType.OPEN -> {
                    val cipher = RrrSessionCipher.fromPrk(PRK, frame.sessionId, SessionRole.PC)
                    pcCipher = cipher
                    cipher.open(frame)
                    incoming.send(cipher.seal(RrrMessageType.READY, byteArrayOf()))
                }
                RrrMessageType.PING -> {
                    val cipher = checkNotNull(pcCipher)
                    val token = cipher.openIfFresh(frame) ?: return
                    if (pingCount.incrementAndGet() == 1) {
                        firstPing.complete(nowMillis())
                    }
                    incoming.send(cipher.seal(RrrMessageType.PONG, token))
                }
                RrrMessageType.STATE -> {
                    stateCount.incrementAndGet()
                    firstState.complete(Unit)
                    pcCipher?.openIfFresh(frame)
                }
                else -> pcCipher?.openIfFresh(frame)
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
            pcCipher?.close()
        }
    }
}
