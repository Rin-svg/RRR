package com.rrr.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rrr.app.compatibility.CompatibilityMessages
import com.rrr.app.compatibility.Device
import com.rrr.app.compatibility.IncompatibilityCode
import com.rrr.app.compatibility.Mode
import com.rrr.app.connection.PcDiscovery
import com.rrr.app.connection.Target
import com.rrr.app.ui.components.GlowDot
import com.rrr.app.ui.components.NeonKey
import com.rrr.app.ui.displayName
import com.rrr.app.ui.theme.RrrBorder
import com.rrr.app.ui.theme.RrrCyan
import com.rrr.app.ui.theme.RrrGreen
import com.rrr.app.ui.theme.RrrSurface
import com.rrr.app.ui.theme.RrrText
import com.rrr.app.ui.theme.RrrTextDim

@Composable
fun TargetSelectScreen(
    device: Device,
    mode: Mode,
    discovery: PcDiscovery,
    onBack: () -> Unit,
    onSelect: (Target) -> Unit,
    modifier: Modifier = Modifier,
) {
    var targets by remember { mutableStateOf<List<Target>?>(null) }
    var loading by remember { mutableStateOf(true) }
    var refreshKey by remember { mutableIntStateOf(0) }
    var manualAddress by remember { mutableStateOf("") }

    LaunchedEffect(refreshKey) {
        loading = true
        targets = discovery.findTargets()
        loading = false
    }

    Column(
        modifier = modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BackHeader(title = "PC cible", onBack = onBack)
        StepLabel("3 / 3  •  Choisis le PC à contrôler")
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Tag(device.displayName())
            Tag(mode.displayName())
        }
        if (mode == Mode.USB) {
            InfoBox(CompatibilityMessages.messageFor(IncompatibilityCode.USB_TETHERING_OFF))
        }
        when {
            loading -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(vertical = 12.dp),
            ) {
                CircularProgressIndicator(color = RrrCyan, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                Text("Recherche des PC sur le réseau…", color = RrrTextDim, fontSize = 13.sp)
            }

            targets.isNullOrEmpty() -> HintText(
                text = CompatibilityMessages.messageFor(IncompatibilityCode.COMPANION_UNREACHABLE),
                modifier = Modifier.padding(vertical = 8.dp),
            )

            else -> targets.orEmpty().forEach { target ->
                TargetCard(target = target, onClick = { onSelect(target) })
            }
        }

        // Saisie manuelle requise par docs/protocole.md (la découverte auto n'est pas définie en v1).
        if (mode == Mode.WIFI || mode == Mode.USB || mode == Mode.BLUETOOTH) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = manualAddress,
                    onValueChange = { manualAddress = it.trim() },
                    label = {
                        Text(
                            if (mode == Mode.BLUETOOTH) "Adresse MAC Bluetooth du PC"
                            else "Adresse IP du PC (ex: 192.168.1.42)",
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
                    modifier = Modifier.weight(1f),
                )
                NeonKey(
                    label = "Connecter",
                    modifier = Modifier.width(108.dp).height(52.dp),
                    fontSize = 12.sp,
                    active = manualAddress.isNotEmpty(),
                    onPress = {
                        if (manualAddress.isNotEmpty()) {
                            onSelect(Target(name = "PC Windows", address = manualAddress))
                        }
                    },
                )
            }
        }

        Spacer(Modifier.weight(1f))
        NeonKey(
            label = "Rechercher à nouveau",
            modifier = Modifier.fillMaxWidth().height(44.dp),
            fontSize = 13.sp,
            onPress = { refreshKey++ },
        )
    }
}

@Composable
private fun TargetCard(target: Target, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(RrrSurface)
            .border(1.dp, RrrBorder, shape)
            .clickable { onClick() }
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        GlowDot(color = RrrGreen, size = 5.dp)
        Column(Modifier.weight(1f)) {
            Text(text = target.name, color = RrrText, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(text = target.address, color = RrrTextDim, fontSize = 12.sp)
        }
        Text(text = "Se connecter ›", color = RrrCyan, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}
