package com.rrr.app.connection.bluetooth

import com.rrr.app.compatibility.Mode
import com.rrr.app.connection.RrrErrorCode
import com.rrr.app.connection.Target
import com.rrr.app.connection.protocol.BcSecureRrrSessionFactory
import com.rrr.app.connection.protocol.RrrFrame
import com.rrr.app.connection.protocol.RrrFrameChannel
import com.rrr.app.connection.protocol.RrrHelloClient
import com.rrr.app.connection.protocol.RrrMessageType
import com.rrr.app.connection.security.PairingSecretStore
import com.rrr.app.ui.screens.rrrErrorMessage
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException

/**
 * Chemin Bluetooth RFCOMM : HELLO/OPEN doivent patienter au moins 8 s le temps que VIIPER
 * expose la manette, l'ancien canal doit être libéré avant une reconnexion, et le message de
 * délai dépassé ne doit plus parler du pare-feu Windows.
 */
class BluetoothRfcommRecoveryTest {

    @Test
    fun bluetoothHandshakeTimeoutsAreAtLeastEightSeconds() {
        // VIIPER + usbip-win2 prennent 300 à 600 ms (parfois plus au premier montage HID).
        assertTrue(
            "HELLO/OPEN Bluetooth doit attendre au moins 8 000 ms",
            BLUETOOTH_SESSION_TIMEOUT_MILLIS >= 8_000,
        )
        assertEquals(BLUETOOTH_SESSION_TIMEOUT_MILLIS, sessionTimeoutForMode(Mode.BLUETOOTH))
        assertTrue(sessionPolicyForMode(Mode.BLUETOOTH).openFinalTimeoutMillis >= 8_000)

        // Wi-Fi/USB : délai court prévu pour l'UDP local, strictement inchangé.
        assertEquals(2_000, sessionTimeoutForMode(Mode.WIFI))
        assertEquals(2_000, sessionTimeoutForMode(Mode.USB))
        assertEquals(2_000, sessionPolicyForMode(Mode.WIFI).openFinalTimeoutMillis)
        assertEquals(2_000, sessionPolicyForMode(Mode.USB).openFinalTimeoutMillis)
    }

    @Test
    fun reconnectGraceAfterClosingThePreviousSocketStaysBrief() {
        // Répit appliqué après fermeture explicite de l'ancien socket avant la reconnexion.
        assertTrue(BluetoothRfcommConnector.RFCOMM_RECONNECT_GRACE_MILLIS in 150L..250L)
    }

    @Test
    fun deadRfcommChannelFailsOnHelloAfterTheConfiguredTimeout() = runBlocking {
        val channel = SilentRfcommChannel()
        val client = RrrHelloClient(channel, finalReplyTimeoutMillis = 150)

        val failure = runCatching { client.begin(ByteArray(16)) }.exceptionOrNull()

        assertTrue("SocketTimeoutException attendu, obtenu : $failure", failure is SocketTimeoutException)
        assertEquals("RRR companion did not answer HELLO", failure?.message)
        // Le délai demandé au canal est bien celui configuré (paramètre appliqué).
        assertEquals(listOf(150), channel.requestedTimeouts)
    }

    @Test
    fun handshakeResumesOnTheNextChannelAfterATimeout() = runBlocking {
        // 1re tentative : ancien canal mort (pas encore libéré) -> HELLO sans réponse.
        val deadChannel = SilentRfcommChannel()
        val factory = BcSecureRrrSessionFactory(
            channelProvider = { deadChannel },
            pairingSecretStore = FakePairingSecretStore(),
            finalReplyTimeoutMillis = 120,
        )
        val firstFailure = runCatching {
            factory.establish(Target("PC-BT", "00:1A:7D:DA:71:13")) {
                throw AssertionError("Le code ne doit pas être demandé avant HELLO")
            }
        }.exceptionOrNull()
        assertTrue(firstFailure is SocketTimeoutException)
        assertEquals(listOf(120), deadChannel.requestedTimeouts)
        assertTrue("Le canal mort doit être refermé", deadChannel.closed)

        // 2e tentative après fermeture du vieux socket : nouveau canal, HELLO abouti avec le
        // délai Bluetooth (8 s) appliqué à l'attente de HELLO_ACK.
        val liveChannel = SilentRfcommChannel(
            scripted = RrrFrame(
                type = RrrMessageType.HELLO_ACK,
                sessionId = 0x1234L,
                sequence = 0uL,
                payload = byteArrayOf(1, 0) + ByteArray(16) { it.toByte() },
            ),
        )
        val ack = RrrHelloClient(
            liveChannel,
            finalReplyTimeoutMillis = BLUETOOTH_SESSION_TIMEOUT_MILLIS,
        ).begin(ByteArray(16))

        assertEquals(0x1234L, ack.sessionId)
        assertFalse(ack.pairingKnown)
        assertEquals(listOf(BLUETOOTH_SESSION_TIMEOUT_MILLIS), liveChannel.requestedTimeouts)
    }

    @Test
    fun timeoutMessageInBluetoothNeverMentionsTheWindowsFirewall() {
        val bluetooth = rrrErrorMessage(RrrErrorCode.TIMEOUT, Mode.BLUETOOTH)
        assertEquals(
            "Délai dépassé en Bluetooth : vérifiez que RRR Compagnon est ouvert sur le PC puis réessayez.",
            bluetooth,
        )
        assertFalse(bluetooth.contains("pare-feu"))
        assertFalse(bluetooth.contains("réseau"))

        // Wi-Fi et USB gardent leur message d'origine.
        assertTrue(rrrErrorMessage(RrrErrorCode.TIMEOUT, Mode.WIFI).contains("pare-feu Windows"))
        assertTrue(rrrErrorMessage(RrrErrorCode.TIMEOUT, Mode.USB).contains("pare-feu Windows"))
    }

    /** Canal RFCOMM silencieux : renvoie la trame scriptée, sinon applique le délai demandé. */
    private class SilentRfcommChannel(
        private val scripted: RrrFrame? = null,
    ) : RrrFrameChannel {
        override val supportsDatagramRetransmission: Boolean = false
        val requestedTimeouts = mutableListOf<Int?>()
        var closed = false
            private set

        override suspend fun send(frame: RrrFrame) = Unit

        override suspend fun receive(timeoutMillis: Int?): RrrFrame {
            requestedTimeouts += timeoutMillis
            scripted?.let { return it }
            if (timeoutMillis != null) {
                delay(timeoutMillis.toLong())
            }
            throw SocketTimeoutException("RFCOMM receive timed out")
        }

        override fun close() {
            closed = true
        }
    }

    private class FakePairingSecretStore : PairingSecretStore {
        override fun pairingIdFor(target: Target): ByteArray? = null
        override fun load(pairingId: ByteArray): ByteArray? = null
        override fun save(pairingId: ByteArray, secret: ByteArray) = Unit
        override fun saveForTarget(target: Target, pairingId: ByteArray, secret: ByteArray) = Unit
        override fun remove(pairingId: ByteArray) = Unit
    }
}
