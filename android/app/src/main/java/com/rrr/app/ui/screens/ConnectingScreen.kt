package com.rrr.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rrr.app.compatibility.CompatibilityMessages
import com.rrr.app.compatibility.Device
import com.rrr.app.compatibility.IncompatibilityCode
import com.rrr.app.compatibility.Mode
import com.rrr.app.connection.ConnectionState
import com.rrr.app.connection.RrrErrorCode
import com.rrr.app.connection.Target
import com.rrr.app.connection.Transport
import com.rrr.app.ui.components.NeonKey
import com.rrr.app.ui.displayName
import com.rrr.app.ui.theme.RrrBorder
import com.rrr.app.ui.theme.RrrCyan
import com.rrr.app.ui.theme.RrrRed
import com.rrr.app.ui.theme.RrrSurface
import com.rrr.app.ui.theme.RrrText
import com.rrr.app.ui.theme.RrrTextDim
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** Traduit tous les codes d'erreur réseau/protocole de Rafael en messages clairs en français. */
fun rrrErrorMessage(code: RrrErrorCode, mode: Mode): String = when (code) {
    RrrErrorCode.BT_HID_UNAVAILABLE -> CompatibilityMessages.messageFor(IncompatibilityCode.BT_HID_UNAVAILABLE)
    RrrErrorCode.COMPANION_UNREACHABLE -> CompatibilityMessages.messageFor(IncompatibilityCode.COMPANION_UNREACHABLE)
    RrrErrorCode.USB_TETHERING_OFF -> CompatibilityMessages.messageFor(IncompatibilityCode.USB_TETHERING_OFF)
    RrrErrorCode.DRIVER_MISSING -> CompatibilityMessages.messageFor(IncompatibilityCode.DRIVER_MISSING)
    RrrErrorCode.PC_BUSY -> "PC déjà utilisé par un autre téléphone."
    RrrErrorCode.DEVICE_MODE_UNSUPPORTED -> "Ce périphérique n'est pas compatible avec ce mode de connexion."
    RrrErrorCode.BLUETOOTH_UNAVAILABLE -> "Le Bluetooth est désactivé ou indisponible sur ce téléphone."
    RrrErrorCode.WIFI_UNAVAILABLE -> "Le Wi-Fi est indisponible. Vérifiez votre connexion réseau locale."
    RrrErrorCode.PAIRING_REJECTED -> "Code d'appairage refusé ou expiré. Relancez l'appairage sur le PC."
    RrrErrorCode.AUTHENTICATION_FAILED -> "Authentification échouée. Réappairez ce téléphone avec le PC."
    RrrErrorCode.MALFORMED_MESSAGE -> "Message invalide reçu du compagnon. Vérifiez les versions des deux apps."
    // En Bluetooth, le pare-feu Windows n'a aucun rapport avec le lien : on donne la seule
    // piste utile (compagnon ouvert sur le PC) au lieu de renvoyer vers le réseau local.
    RrrErrorCode.TIMEOUT ->
        if (mode == Mode.BLUETOOTH) {
            "Délai dépassé en Bluetooth : vérifiez que RRR Compagnon est ouvert sur le PC puis réessayez."
        } else {
            "Délai dépassé : aucune réponse du compagnon Windows. Vérifiez que le PC et le téléphone sont sur le même réseau et que le pare-feu Windows autorise RRR Compagnon."
        }
}

@Composable
fun ConnectingScreen(
    device: Device,
    mode: Mode,
    target: Target,
    transport: Transport,
    onBack: () -> Unit,
    onConnected: () -> Unit,
    onSubmitPairingCode: ((String) -> Boolean)? = null,
    onUseXboxFallback: (() -> Unit)? = null,
    pcModeLabel: String? = null,
    modifier: Modifier = Modifier,
) {
    var attempt by remember { mutableIntStateOf(0) }
    var pairingCode by remember { mutableStateOf("") }
    var secondsLeft by remember { mutableIntStateOf(60) }
    val state by transport.state.collectAsState()

    LaunchedEffect(attempt) {
        try {
            transport.connect(target)
        } catch (exception: CancellationException) {
            throw exception
        } catch (exception: Exception) {
            if (transport.state.value !is ConnectionState.Error) {
                throw exception
            }
        }
    }
    LaunchedEffect(state) {
        if (state !is ConnectionState.Pairing) {
            pairingCode = ""
        }
        if (state is ConnectionState.Connected) onConnected()
        if (state is ConnectionState.Pairing) {
            secondsLeft = 60
            while (secondsLeft > 0) {
                delay(1000)
                secondsLeft--
            }
        }
    }

    Column(
        modifier = modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        when (val current = state) {
            is ConnectionState.Error -> {
                Text(text = "Échec de la connexion", color = RrrRed, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Text(
                    text = rrrErrorMessage(current.error.code, mode),
                    color = RrrTextDim,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (current.error.code == RrrErrorCode.DRIVER_MISSING && onUseXboxFallback != null) {
                        NeonKey(
                            label = "Jouer en Xbox",
                            modifier = Modifier.width(145.dp).height(42.dp),
                            fontSize = 13.sp,
                            onPress = onUseXboxFallback,
                        )
                    } else if (current.error.retryable) {
                        NeonKey(
                            label = "Réessayer",
                            modifier = Modifier.width(130.dp).height(42.dp),
                            fontSize = 13.sp,
                            onPress = { attempt++ },
                        )
                    }
                    NeonKey(
                        label = "Retour",
                        modifier = Modifier.width(110.dp).height(42.dp),
                        accent = RrrRed,
                        fontSize = 13.sp,
                        onPress = onBack,
                    )
                }
            }

            ConnectionState.Pairing -> {
                Text(
                    text = "Appairage sécurisé",
                    color = RrrText,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Saisis le code affiché sur le PC (60 s)",
                    color = RrrTextDim,
                    fontSize = 12.5.sp,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(16.dp))
                OutlinedTextField(
                    value = pairingCode,
                    onValueChange = { value ->
                        pairingCode = value.filter { it in '0'..'9' }.take(6)
                    },
                    label = { Text("Code d'appairage (6 chiffres)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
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
                    modifier = Modifier.width(240.dp),
                )
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    NeonKey(
                        label = "Valider",
                        modifier = Modifier.width(130.dp).height(42.dp),
                        fontSize = 13.sp,
                        active = pairingCode.length == 6 && onSubmitPairingCode != null,
                        onPress = {
                            if (pairingCode.length == 6) {
                                if (onSubmitPairingCode?.invoke(pairingCode) == true) {
                                    pairingCode = ""
                                }
                            }
                        },
                    )
                    NeonKey(
                        label = "Annuler",
                        modifier = Modifier.width(110.dp).height(42.dp),
                        accent = RrrRed,
                        fontSize = 13.sp,
                        onPress = onBack,
                    )
                }
            }

            else -> {
                CircularProgressIndicator(color = RrrCyan, strokeWidth = 3.dp, modifier = Modifier.size(34.dp))
                Spacer(Modifier.height(18.dp))
                Text(
                    text = "Connexion à ${target.name}",
                    color = RrrText,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(4.dp))
                val modeSuffix = pcModeLabel?.let { "  •  $it" }.orEmpty()
                Text(
                    text = "${device.displayName()}$modeSuffix  •  ${mode.displayName()}",
                    color = RrrTextDim,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = when (current) {
                        ConnectionState.Reconnecting -> "Reconnexion en cours…"
                        else -> "En attente du compagnon…"
                    },
                    color = RrrTextDim,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.height(20.dp))
                NeonKey(
                    label = "Annuler",
                    modifier = Modifier.width(120.dp).height(38.dp),
                    fontSize = 13.sp,
                    onPress = onBack,
                )
            }
        }
    }
}
