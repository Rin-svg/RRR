package com.rrr.app.connection.audio

import com.rrr.app.compatibility.Mode

/**
 * Disponibilité de l'audio IP (micro UDP 45801 / jeu UDP 45802) selon le connecteur actif.
 *
 * Ces deux flux ne connaissent que le Wi-Fi et l'USB : en Bluetooth, la cible serait
 * l'adresse MAC du PC, qu'aucune route IP n'atteint — démarrer les sockets reviendrait à
 * les lancer dans le vide. Mieux vaut le dire clairement au clic.
 */
object GamepadAudioPolicy {
    const val BLUETOOTH_UNAVAILABLE_MESSAGE =
        "Audio disponible en Wi-Fi ou USB uniquement"

    /**
     * Message à afficher lors d'un clic sur le micro ou l'audio du jeu, ou null si l'audio
     * peut démarrer. Le bit MUTE de la manette n'est pas concerné : il est envoyé par le
     * canal de commande (RFCOMM compris) et reste actif en Bluetooth.
     */
    fun unavailableMessage(mode: Mode): String? =
        if (mode == Mode.BLUETOOTH) BLUETOOTH_UNAVAILABLE_MESSAGE else null
}
