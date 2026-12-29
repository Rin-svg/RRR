package com.rrr.app.connection

import kotlinx.coroutines.flow.StateFlow

enum class Device {
    KEYBOARD,
    MOUSE,
    DESKTOP,
    XBOX,
    PS4,
    PS5,
    /** Manette arcade exposée avec le profil Xbox 360 (identifiant propre, pas une Xbox). */
    ARCADE_XBOX,
    /** Manette arcade exposée avec le profil DualShock 4 (identifiant propre, pas une PS4). */
    ARCADE_PS4,
}

enum class ConnectionMode {
    BLUETOOTH_HID,
    BLUETOOTH_RFCOMM,
    WIFI,
    USB,
}

data class Target(
    val name: String,
    val address: String,
    val isDemo: Boolean = false,
    val companionId: String? = null,
    val networkAddress: String? = null,
    val bluetoothAddress: String? = null,
)

sealed interface ConnectionState {
    data object Disconnected : ConnectionState
    data object Connecting : ConnectionState
    data object Pairing : ConnectionState
    data object Connected : ConnectionState
    data object Reconnecting : ConnectionState
    data class Error(val error: RrrError) : ConnectionState
}

enum class RrrErrorCode {
    DEVICE_MODE_UNSUPPORTED,
    PC_BUSY,
    BT_HID_UNAVAILABLE,
    BLUETOOTH_UNAVAILABLE,
    WIFI_UNAVAILABLE,
    COMPANION_UNREACHABLE,
    USB_TETHERING_OFF,
    DRIVER_MISSING,
    PAIRING_REJECTED,
    AUTHENTICATION_FAILED,
    MALFORMED_MESSAGE,
    TIMEOUT,
}

data class RrrError(
    val code: RrrErrorCode,
    val retryable: Boolean,
)

sealed interface InputState

data class KeyboardState(
    val modifiers: Int,
    val usages: List<Int>,
) : InputState

data class UnicodeTextState(
    val text: String,
) : InputState

data class MouseState(
    val buttons: Int,
    val x: Int,
    val y: Int,
    val wheelVertical: Int,
    val wheelHorizontal: Int,
) : InputState

data class GamepadState(
    val buttons: Int,
    val dpad: Int,
    val leftX: Short,
    val leftY: Short,
    val rightX: Short,
    val rightY: Short,
    val leftTrigger: Int,
    val rightTrigger: Int,
) : InputState

interface PcDiscovery {
    /**
     * Recherche les compagnons sur les réseaux IPv4 locaux.
     *
     * [preferredSubnets] contient les sous-réseaux USB actifs (rndis0/usb0) en mode partage de
     * connexion : une réponse du PC vue sur un autre sous-réseau (ancien Wi-Fi) est alors écartée
     * au profit de l'adresse USB, qui est la seule atteignable par le câble.
     */
    suspend fun findTargets(
        preferredSubnets: List<AndroidLocalNetworks.Subnet> = emptyList(),
    ): List<Target>
}

interface SavedTargetStore {
    suspend fun load(): List<Target>
    suspend fun save(target: Target)
}

interface Transport {
    val state: StateFlow<ConnectionState>

    suspend fun connect(target: Target)
    suspend fun send(input: InputState)
    suspend fun disconnect()
}

interface PairingCodeReceiver {
    fun submitPairingCode(code: String): Boolean
}
