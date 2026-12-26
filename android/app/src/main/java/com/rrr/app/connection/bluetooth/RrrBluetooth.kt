package com.rrr.app.connection.bluetooth

import com.rrr.app.compatibility.Mode
import com.rrr.app.connection.Target
import com.rrr.app.connection.protocol.RrrSessionPolicy
import java.util.UUID

/**
 * Constantes du canal RFCOMM RRR, sans aucune dépendance Android : utilisables telles quelles
 * dans les tests unitaires JVM.
 */
object RrrRfcomm {
    /**
     * UUID RFCOMM partagé avec RRR Compagnon (Windows) : l'appairage système n'ouvre que le
     * canal, c'est cet UUID identique des deux côtés qui désigne le service RRR.
     */
    val SERVICE_UUID: UUID = UUID.fromString("29bfd374-9d37-44da-958b-1d2f9bd5b7ea")
}

/** Message affiché quand le Bluetooth est coupé ou qu'aucun PC n'est apparié. */
const val BLUETOOTH_PAIRING_HINT =
    "Activez le Bluetooth et appariez ce PC dans les paramètres du téléphone."

/**
 * Délai d'attente minimal de HELLO et de OPEN en mode Bluetooth (≥ 8 000 ms) : VIIPER +
 * usbip-win2 mettent 300 à 600 ms — parfois plus au premier montage HID — pour exposer
 * DualShock 4, DualSense ou Xbox 360 sur le bus, le temps duquel le compagnon Windows ne
 * répond pas encore à la trame OPEN.
 */
const val BLUETOOTH_SESSION_TIMEOUT_MILLIS = 8_000

/** Délai d'attente HELLO/PAIR/OPEN des transports UDP locaux (Wi-Fi/USB), inchangé. */
const val LOCAL_SESSION_TIMEOUT_MILLIS = 2_000

/** Délai d'attente des réponses finales HELLO/PAIR/OPEN selon le connecteur actif. */
fun sessionTimeoutForMode(mode: Mode): Int =
    if (mode == Mode.BLUETOOTH) BLUETOOTH_SESSION_TIMEOUT_MILLIS else LOCAL_SESSION_TIMEOUT_MILLIS

/** Politique de session RRR selon le connecteur actif (timeout d'OPEN inclus). */
fun sessionPolicyForMode(mode: Mode): RrrSessionPolicy =
    RrrSessionPolicy(openFinalTimeoutMillis = sessionTimeoutForMode(mode))

/**
 * Description d'un appareil apparié au niveau système (BluetoothAdapter.bondedDevices),
 * ramenée en types purs pour pouvoir être testée sans émulateur.
 */
data class BondedDeviceDescriptor(
    val name: String,
    val address: String,
    val exposesRrrService: Boolean = false,
    val isComputer: Boolean = false,
)

private val macPattern = Regex("(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}")
private val computerNamePattern = Regex("""\b(pc|windows|desktop|rrr)\b""", RegexOption.IGNORE_CASE)

/**
 * Transforme les appareils appariés en cibles RRR Bluetooth.
 *
 * On garde d'abord les appareils qui se présentent comme des ordinateurs ou qui exposent
 * l'UUID RFCOMM de RRR Compagnon ; si ce filtre ne garde rien (classe Bluetooth non renseignée,
 * SDP non interrogeable), on retombe sur tous les appareils appariés pour qu'un PC apparié
 * reste toujours sélectionnable.
 */
fun bondedDeviceTargets(devices: List<BondedDeviceDescriptor>): List<Target> {
    val usable = devices.filter { macPattern.matches(it.address.trim()) }
    if (usable.isEmpty()) return emptyList()
    val preferred = usable.filter { device ->
        device.isComputer || device.exposesRrrService ||
            computerNamePattern.containsMatchIn(device.name)
    }
    return preferred.ifEmpty { usable }.map { device ->
        Target(
            name = device.name.trim().ifEmpty { "PC Bluetooth" },
            address = device.address.trim(),
            bluetoothAddress = device.address.trim(),
        )
    }
}

/**
 * Reprend l'identité du compagnon ([Target.companionId]) d'un PC déjà enregistré lorsque la
 * cible Bluetooth n'en a pas (les appareils appariés ne sont connus que par leur MAC).
 * L'appairage mémorisé en Wi-Fi/USB est alors réutilisé en Bluetooth : même handshake RRR,
 * plus besoin de ressaisir le code à 6 chiffres.
 */
fun enrichBondedTargets(found: List<Target>, saved: List<Target>): List<Target> = found.map { target ->
    if (!target.companionId.isNullOrBlank()) {
        return@map target
    }
    val remembered = saved.firstOrNull { candidate ->
        val knownAddress = candidate.bluetoothAddress?.trim().orEmpty()
        knownAddress.isNotEmpty() && knownAddress.equals(
            (target.bluetoothAddress ?: target.address).trim(),
            ignoreCase = true,
        )
    }
    val companionId = remembered?.companionId?.trim()?.takeIf(String::isNotEmpty) ?: return@map target
    target.copy(companionId = companionId)
}
