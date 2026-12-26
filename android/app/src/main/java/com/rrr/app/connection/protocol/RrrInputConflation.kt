package com.rrr.app.connection.protocol

import com.rrr.app.connection.GamepadState
import com.rrr.app.connection.InputState
import com.rrr.app.connection.MouseState

/**
 * Règles de fusion (conflation) des états d'entrée en attente d'écriture sur le canal.
 *
 * Sur un canal stream (RFCOMM Bluetooth), les états analogiques en attente sont fusionnés
 * pour n'écrire que le plus récent : les sticks et la souris ne rejouent jamais un retard
 * cumulé accumulé pendant une micro-coupure radio. Les transitions discrètes — appuis et
 * relâchements de boutons, touches clavier — sont toujours conservées dans leur ordre
 * exact : deux états ne fusionnent que s'ils portent les mêmes valeurs discrètes.
 */
internal object RrrInputConflation {
    /**
     * Vrai si [incoming] peut remplacer [pending] en tête de la file sans perte d'information
     * discrète.
     *
     * @param streamChannel canal stream (RFCOMM) : active la fusion des états souris. Le
     * comportement UDP (Wi-Fi/USB) reste strictement inchangé.
     */
    fun coalescible(pending: InputState, incoming: InputState, streamChannel: Boolean): Boolean =
        when {
            // Manette : axes et gâchettes absolus -> le plus récent gagne, à boutons/dpad égaux.
            pending is GamepadState && incoming is GamepadState ->
                pending.buttons == incoming.buttons && pending.dpad == incoming.dpad
            // Souris (RFCOMM uniquement) : mouvement fusionné à boutons égaux ; un changement
            // de boutons n'est jamais fusionné pour préserver l'appui ou le relâchement.
            streamChannel && pending is MouseState && incoming is MouseState ->
                pending.buttons == incoming.buttons
            // Clavier et texte : intégralement discrèts, jamais fusionnés.
            else -> false
        }
}
