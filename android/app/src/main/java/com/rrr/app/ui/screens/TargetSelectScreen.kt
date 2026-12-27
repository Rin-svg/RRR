package com.rrr.app.ui.screens

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.rrr.app.compatibility.Device
import com.rrr.app.compatibility.Mode
import com.rrr.app.connection.AndroidLocalNetworks
import com.rrr.app.connection.PcDiscovery
import com.rrr.app.connection.SavedTargetStore
import com.rrr.app.connection.Target
import com.rrr.app.connection.bluetooth.BLUETOOTH_PAIRING_HINT
import com.rrr.app.connection.bluetooth.enrichBondedTargets
import com.rrr.app.ui.components.GlowDot
import com.rrr.app.ui.components.NeonKey
import com.rrr.app.ui.displayName
import com.rrr.app.ui.theme.RrrBorder
import com.rrr.app.ui.theme.RrrCyan
import com.rrr.app.ui.theme.RrrGreen
import com.rrr.app.ui.theme.RrrRed
import com.rrr.app.ui.theme.RrrSurface
import com.rrr.app.ui.theme.RrrText
import com.rrr.app.ui.theme.RrrTextDim
import kotlinx.coroutines.CancellationException

@Composable
fun TargetSelectScreen(
    device: Device,
    mode: Mode,
    discovery: PcDiscovery,
    bluetoothDiscovery: PcDiscovery,
    savedTargetStore: SavedTargetStore,
    onBack: () -> Unit,
    onSelect: (Target) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var foundTargets by remember { mutableStateOf<List<Target>>(emptyList()) }
    var savedTargets by remember { mutableStateOf<List<Target>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var showSaved by remember { mutableStateOf(false) }
    var scanRequests by remember { mutableIntStateOf(0) }
    var manualAddress by remember { mutableStateOf("") }
    var scanError by remember { mutableStateOf<String?>(null) }
    var savedError by remember { mutableStateOf<String?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            scanRequests++
        } else {
            scanError = "Autorise l'accès au réseau local pour rechercher les PC."
        }
    }

    // Permission Bluetooth demandée à la demande (jamais au démarrage) : elle sert uniquement
    // à lire la liste des appareils appariés au niveau système.
    val bluetoothPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            scanRequests++
        } else {
            scanError = "Autorise le Bluetooth pour lister les PC appariés."
        }
    }

    fun requestScan() {
        if (mode == Mode.BLUETOOTH) {
            if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.BLUETOOTH_CONNECT,
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                bluetoothPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                scanRequests++
            }
        } else if (
            Build.VERSION.SDK_INT >= 37 &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_LOCAL_NETWORK,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            permissionLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        } else {
            scanRequests++
        }
    }

    // En mode Bluetooth, la liste des appareils appariés est affichée dès l'arrivée sur l'écran :
    // aucun balayage réseau n'est nécessaire pour proposer le PC déjà apparié.
    LaunchedEffect(mode) {
        if (mode == Mode.BLUETOOTH && scanRequests == 0) {
            requestScan()
        }
    }

    // En USB, une adresse hors du sous-réseau rndis0/usb0 vient d'une ancienne connexion Wi-Fi :
    // on refuse cet endpoint plutôt que de viser une IP injoignable par le câble (« compagnon
    // introuvable »). Le filtre est relevé à chaque scan, le partage pouvant s'activer après.
    val usbSubnets = remember(mode, scanRequests, foundTargets) {
        if (mode == Mode.USB) AndroidLocalNetworks.usbIpv4Subnets() else emptyList()
    }

    LaunchedEffect(Unit) {
        try {
            savedTargets = savedTargetStore.load()
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            savedError = exception.message ?: "Impossible de lire les PC enregistrés."
        }
    }

    LaunchedEffect(scanRequests) {
        if (scanRequests == 0) return@LaunchedEffect
        loading = true
        scanError = null
        // En Bluetooth : appareils appariés uniquement, jamais de découverte IPv4.
        // En Wi-Fi/USB : sous-réseau rndis0/usb0 relevé au moment du balayage, pour ne garder
        // que les réponses du PC vues sur le lien USB et jamais l'adresse Wi-Fi d'une session
        // antérieure.
        val preferredSubnets =
            if (mode == Mode.USB) AndroidLocalNetworks.usbIpv4Subnets() else emptyList()
        try {
            foundTargets = discoveryForMode(mode, discovery, bluetoothDiscovery)
                .findTargets(preferredSubnets)
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: SecurityException) {
            scanError = "Autorise le Bluetooth (paramètres de l'application) pour lister les PC appariés."
            foundTargets = emptyList()
        } catch (exception: Exception) {
            scanError = exception.message ?: "La recherche réseau a échoué."
            foundTargets = emptyList()
        } finally {
            loading = false
        }
    }

    // En Bluetooth, un PC déjà enregistré est reconnu par son adresse MAC : on reprend son
    // identité de compagnon pour réutiliser l'appairage mémorisé (code à 6 chiffres évité).
    val effectiveFoundTargets = remember(foundTargets, savedTargets, mode) {
        if (mode == Mode.BLUETOOTH) {
            enrichBondedTargets(foundTargets, savedTargets)
        } else {
            foundTargets
        }
    }

    val displayedTargets = if (showSaved) {
        savedTargets.map { saved ->
            val current = effectiveFoundTargets.firstOrNull {
                !saved.companionId.isNullOrBlank() && it.companionId == saved.companionId
            }
            if (current == null) saved else saved.copy(
                name = current.name,
                networkAddress = current.networkAddress ?: saved.networkAddress,
                bluetoothAddress = current.bluetoothAddress ?: saved.bluetoothAddress,
            )
        }
    } else {
        effectiveFoundTargets
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BackHeader(title = "PC cible", onBack = onBack)
        StepLabel("3 / 3  •  Choisis le PC à contrôler")
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Tag(device.displayName())
            Tag(mode.displayName())
        }
        if (mode == Mode.USB) {
            InfoBox("Le partage de connexion USB doit être actif sur le téléphone et sur le PC.")
            if (usbSubnets.isEmpty() && !loading) {
                InfoBox(
                    "Aucune interface rndis0/usb0/ncm0 détectée : active le partage de connexion USB " +
                        "dans les réglages du téléphone, puis relance une recherche.",
                )
            }
        }
        if (mode == Mode.BLUETOOTH) {
            InfoBox("Le PC doit être apparié au téléphone dans les paramètres Bluetooth système.")
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NeonKey(
                label = when {
                    loading && mode == Mode.BLUETOOTH -> "Lecture des appareils…"
                    loading -> "Recherche…"
                    mode == Mode.BLUETOOTH -> "Appareils appariés"
                    else -> "Scanner le réseau"
                },
                modifier = Modifier.weight(1f).height(44.dp),
                fontSize = 12.sp,
                active = loading,
                enabled = !loading,
                onPress = ::requestScan,
            )
            NeonKey(
                label = "Enregistrés (${savedTargets.size})",
                modifier = Modifier.weight(1f).height(44.dp),
                fontSize = 12.sp,
                active = showSaved,
                onPress = { showSaved = !showSaved },
            )
        }

        if (showSaved) {
            savedError?.let {
                Text(text = it, color = RrrRed, fontSize = 12.sp)
            }
        } else {
            scanError?.let {
                Text(text = it, color = RrrRed, fontSize = 12.sp)
            }
        }

        when {
            loading -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(vertical = 12.dp),
            ) {
                CircularProgressIndicator(color = RrrCyan, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                Text(
                    text = if (mode == Mode.BLUETOOTH) {
                        "Lecture des appareils appariés…"
                    } else {
                        "Recherche sur les réseaux locaux…"
                    },
                    color = RrrTextDim,
                    fontSize = 13.sp,
                )
            }

            // Bluetooth : aucun PC apparié (ou Bluetooth coupé) -> message simple + raccourci
            // vers les paramètres Bluetooth du téléphone.
            mode == Mode.BLUETOOTH && displayedTargets.isEmpty() -> Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HintText(
                    text = BLUETOOTH_PAIRING_HINT,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
                NeonKey(
                    label = "Ouvrir les paramètres Bluetooth",
                    modifier = Modifier.fillMaxWidth().height(44.dp),
                    fontSize = 13.sp,
                    onPress = {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                        }
                    },
                )
            }

            displayedTargets.isEmpty() && showSaved && savedError != null -> Unit

            displayedTargets.isEmpty() && !showSaved && scanError != null -> Unit

            displayedTargets.isEmpty() && showSaved -> HintText(
                text = "Aucun PC enregistré. Connecte-toi une première fois pour l'ajouter ici.",
                modifier = Modifier.padding(vertical = 8.dp),
            )

            displayedTargets.isEmpty() -> HintText(
                text = "Aucun compagnon détecté. Vérifie que RRR tourne sur le PC, ou saisis son adresse.",
                modifier = Modifier.padding(vertical = 8.dp),
            )

            else -> displayedTargets.forEach { target ->
                val resolved = targetForMode(target, mode)
                // En USB, valable uniquement si l'adresse appartient au sous-réseau rndis0/usb0
                // courant (cible trouvée ou enregistrée) : une IP Wi-Fi héritée est injoignable.
                val endpoint = resolved?.takeIf { candidate ->
                    mode != Mode.USB || usbSubnets.isEmpty() ||
                        usbSubnets.any { it.contains(candidate.address) }
                }
                TargetCard(
                    target = target,
                    endpoint = endpoint?.address,
                    onClick = { endpoint?.let(onSelect) },
                )
            }
        }

        OutlinedTextField(
            value = manualAddress,
            onValueChange = { manualAddress = it.trim() },
            label = {
                Text(
                    if (mode == Mode.BLUETOOTH) "Adresse MAC Bluetooth du PC"
                    else "Adresse IP du PC (ex. 192.168.1.42)",
                    fontSize = 12.sp,
                )
            },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = RrrCyan,
                unfocusedBorderColor = RrrBorder,
                focusedTextColor = RrrText,
                unfocusedTextColor = RrrText,
                focusedContainerColor = RrrSurface,
                unfocusedContainerColor = RrrSurface,
                focusedLabelColor = RrrCyan,
                unfocusedLabelColor = RrrTextDim,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        NeonKey(
            label = "Connecter à l'adresse",
            modifier = Modifier.fillMaxWidth().height(44.dp),
            fontSize = 13.sp,
            enabled = manualAddress.isNotBlank(),
            onPress = {
                targetForMode(Target(name = "PC Windows", address = manualAddress), mode)
                    ?.let(onSelect)
            },
        )
    }
}

internal fun targetForMode(target: Target, mode: Mode): Target? {
    val bluetoothAddressPattern = Regex("(?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}")
    val address = if (mode == Mode.BLUETOOTH) {
        target.bluetoothAddress ?: target.address.takeIf(bluetoothAddressPattern::matches)
    } else {
        target.networkAddress ?: target.address.takeUnless(bluetoothAddressPattern::matches)
    } ?: return null
    return target.copy(address = address)
}

/**
 * Choisit la découverte à appeler pour le connecteur actif.
 *
 * En mode Bluetooth, seule la découverte d'appareils appariés est utilisée : la découverte
 * UDP/IPv4 n'est jamais appelée (et ne peut donc pas échouer sur « aucune interface IPv4 »).
 */
internal fun discoveryForMode(
    mode: Mode,
    network: PcDiscovery,
    bluetooth: PcDiscovery,
): PcDiscovery = if (mode == Mode.BLUETOOTH) bluetooth else network

@Composable
private fun TargetCard(target: Target, endpoint: String?, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(RrrSurface)
            .border(1.dp, RrrBorder, shape)
            .clickable(enabled = endpoint != null) { onClick() }
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        GlowDot(color = if (endpoint == null) RrrRed else RrrGreen, size = 5.dp)
        Column(Modifier.weight(1f)) {
            Text(text = target.name, color = RrrText, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(
                text = endpoint ?: "Adresse ${if (target.bluetoothAddress == null) "Bluetooth" else "réseau"} indisponible",
                color = RrrTextDim,
                fontSize = 12.sp,
            )
        }
        Text(
            text = if (endpoint == null) "Indisponible" else "Se connecter ›",
            color = if (endpoint == null) RrrTextDim else RrrCyan,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
