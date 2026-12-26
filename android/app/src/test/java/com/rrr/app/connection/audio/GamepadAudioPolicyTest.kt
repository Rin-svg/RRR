package com.rrr.app.connection.audio

import com.rrr.app.compatibility.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Audio IP (UDP 45801/45802) : en Bluetooth aucune route n'atteint le PC, le clic doit
 * donc annoncer clairement que l'audio passe par le Wi-Fi ou l'USB — sans cesser d'envoyer
 * le bit MUTE de la manette, qui emprunte le canal de commande.
 */
class GamepadAudioPolicyTest {

    @Test
    fun bluetoothAnnouncesTheExactUnavailableMessage() {
        assertEquals(
            "Audio disponible en Wi-Fi ou USB uniquement",
            GamepadAudioPolicy.unavailableMessage(Mode.BLUETOOTH),
        )
    }

    @Test
    fun wifiAndUsbMayStartAudioNormally() {
        assertNull(GamepadAudioPolicy.unavailableMessage(Mode.WIFI))
        assertNull(GamepadAudioPolicy.unavailableMessage(Mode.USB))
    }

    @Test
    fun messageIsTheSameConstantUsedByTheSurface() {
        assertEquals(
            GamepadAudioPolicy.BLUETOOTH_UNAVAILABLE_MESSAGE,
            GamepadAudioPolicy.unavailableMessage(Mode.BLUETOOTH),
        )
    }
}
