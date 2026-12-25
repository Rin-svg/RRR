package com.rrr.app.compatibility

enum class IncompatibilityCode {
    PS3_UNSUPPORTED,
    BT_HID_UNAVAILABLE,
    BLUETOOTH_PERMISSION,
    COMPANION_UNREACHABLE,
    LOCAL_NETWORK_PERMISSION,
    USB_TETHERING_OFF,
    DRIVER_MISSING,
}

object CompatibilityMessages {
    fun messageFor(code: IncompatibilityCode): String = when (code) {
        IncompatibilityCode.PS3_UNSUPPORTED ->
            "La manette PS3 n'est pas prise en charge. Choisissez PS4 ou PS5."
        IncompatibilityCode.BT_HID_UNAVAILABLE ->
            "Ce téléphone ne permet pas le clavier/souris Bluetooth direct. Utilisez le Wi-Fi ou l'USB."
        IncompatibilityCode.BLUETOOTH_PERMISSION ->
            "Autorisez l'accès Bluetooth dans les paramètres de l'application pour connecter le PC."
        IncompatibilityCode.COMPANION_UNREACHABLE ->
            "Compagnon introuvable. Vérifiez qu'il est lancé sur le PC."
        IncompatibilityCode.LOCAL_NETWORK_PERMISSION ->
            "Autorisez l'accès au réseau local dans les paramètres de l'application pour joindre le PC."
        IncompatibilityCode.USB_TETHERING_OFF ->
            "Activez le partage de connexion USB dans les réglages du téléphone."
        IncompatibilityCode.DRIVER_MISSING ->
            "Le pilote de manette virtuelle est absent sur le PC."
    }
}

sealed interface CompatibilityResult {
    data object Compatible : CompatibilityResult
    data class Incompatible(
        val code: IncompatibilityCode,
        val message: String = CompatibilityMessages.messageFor(code),
    ) : CompatibilityResult
}

interface CompatibilityChecker {
    fun check(device: Device, mode: Mode, capabilities: PhoneCapabilities): CompatibilityResult
}
