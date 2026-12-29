package com.rrr.app.ui

import com.rrr.app.compatibility.Device
import com.rrr.app.connection.Device as ConnectionDevice

/**
 * Mode reconnu par le PC pour les écrans PS4 et PS5.
 *
 * L'habillage visuel PS4 / PS5 reste affiché dans les deux cas ; seul le type de manette
 * virtuelle demandé au compagnon Windows lors de `OPEN` change :
 * - [PLAYSTATION] : `0x11` (PS4 DualShock 4) ou `0x12` (PS5 DualSense) ;
 * - [XBOX] : `0x10` (manette Xbox compatible avec la plupart des jeux PC).
 */
enum class PlayStationPcMode(
    val pillLabel: String,
    val noticeMessage: String,
) {
    PLAYSTATION(
        pillLabel = "Mode PC : PlayStation",
        noticeMessage = "Mode PC : PlayStation — manette reconnue comme PlayStation par vos jeux.",
    ),
    XBOX(
        pillLabel = "Mode PC : Xbox",
        noticeMessage = "Mode PC : Xbox — compatible avec la plupart des jeux PC.",
    );

    fun toggled(): PlayStationPcMode = if (this == PLAYSTATION) XBOX else PLAYSTATION

    fun toConnectionDevice(visualDevice: Device): ConnectionDevice = when (this) {
        XBOX -> ConnectionDevice.XBOX
        PLAYSTATION -> if (visualDevice == Device.PS5) ConnectionDevice.PS5 else ConnectionDevice.PS4
    }
}
